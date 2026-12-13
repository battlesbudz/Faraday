package com.battlesbudz.jarvis.v2.voice.smartturn

import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test

class SmartTurnCallOwnerTest {
    private val generation = SmartTurnGeneration("turn", 1, 0)

    @Test fun prepareCallRejectsStaleOwnerWithoutRevokingCurrentCall() {
        val created = mutableListOf<SmartTurnShadow>()
        val owner = SmartTurnCallOwner { SmartTurnShadow({ backend() }, true).also(created::add) }
        val model = File("model")
        assertTrue(owner.prepareCall("current", model) { true })
        assertFalse(owner.prepareCall("stale", model) { false })
        assertEquals(1, created.size)
        assertTrue(created.single().awaitClosed(0).not())
        owner.closeCall("current")
        assertTrue(created.single().awaitClosed(3_000))
    }

    @Test fun prepareCallWaitsForDrainingOwnerBeforeReplacingIt() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val creates = AtomicInteger()
        val shadows = mutableListOf<SmartTurnShadow>()
        val owner = SmartTurnCallOwner { _ ->
            creates.incrementAndGet()
            SmartTurnShadow({
                object : SmartTurnBackend {
                    override fun infer(samples: FloatArray, requestId: Long, cancelled: AtomicBoolean): SmartTurnInference {
                        entered.countDown()
                        check(release.await(3, TimeUnit.SECONDS))
                        return SmartTurnInference(.7f, 1, 1)
                    }
                    override fun cancel(requestId: Long) {}
                    override fun close() {}
                }
            }, true).also(shadows::add)
        }
        val model = File("model")
        try {
            assertTrue(owner.prepareCall("first", model) { true })
            val old = shadows.single()
            old.updateGeneration(generation)
            assertEquals(SmartTurnOffer.ACCEPTED, old.offer(
                SmartTurnAudioSnapshot.fromPcm16(generation, 1, System.nanoTime(), shortArrayOf(1))))
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            assertFalse(owner.prepareCall("second", model) { true })
            assertEquals(1, creates.get())
            release.countDown()
            assertTrue(old.awaitClosed(3_000))
            assertTrue(owner.prepareCall("second", model) { true })
            assertEquals(2, creates.get())
        } finally {
            release.countDown()
            owner.close()
        }
    }

    private fun backend() = object : SmartTurnBackend {
        override fun infer(samples: FloatArray, requestId: Long, cancelled: AtomicBoolean) = SmartTurnInference(.7f, 1, 1)
        override fun cancel(requestId: Long) {}
        override fun close() {}
    }
}
