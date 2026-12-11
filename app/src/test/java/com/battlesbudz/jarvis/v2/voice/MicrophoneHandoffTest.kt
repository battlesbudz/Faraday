package com.battlesbudz.jarvis.v2.voice

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.After
import org.junit.Test

class MicrophoneHandoffTest {
    @After fun release() { MicrophoneHandoff.finishDictation(); MicrophoneHandoff.installMonitor(null) }
    @Test fun dictationHasExclusivePriorityUntilCleanupFinishes() {
        assertTrue(MicrophoneHandoff.requestDictation())
        assertTrue(MicrophoneHandoff.dictationRequested)
        assertFalse(MicrophoneHandoff.requestDictation())
        MicrophoneHandoff.finishDictation()
        assertFalse(MicrophoneHandoff.dictationRequested)
        assertTrue(MicrophoneHandoff.requestDictation())
    }
    @Test fun cancellationBeforeRecognitionStartsReleasesPriority() = runBlocking {
        assertTrue(MicrophoneHandoff.requestDictation())
        val owner = Job().apply { cancel() }
        val recognition = CoroutineScope(owner).launch { error("Must never run") }
        val cleanupFinished = CompletableDeferred<Unit>()
        recognition.invokeOnCompletion {
            MicrophoneHandoff.finishDictation()
            cleanupFinished.complete(Unit)
        }
        recognition.join()
        // A completed Job can be observed before another thread's completion
        // handler returns. Assert the cleanup contract after that handler, too.
        withTimeout(1000) { cleanupFinished.await() }
        assertFalse(MicrophoneHandoff.dictationRequested)
    }
    @Test fun externalRecordingHoldsUntilMonitorConfirmsRelease() {
        MicrophoneHandoff.interrupted.value = true
        assertTrue(MicrophoneHandoff.shouldYield)
        assertTrue(MicrophoneHandoff.requestDictation())
        MicrophoneHandoff.finishDictation()
        assertTrue(MicrophoneHandoff.shouldYield)
        MicrophoneHandoff.interrupted.value = false
        assertFalse(MicrophoneHandoff.shouldYield)
    }
    @Test fun priorityRequestStopsCaptureBeforeNotifyingRuntime() {
        val recorder = Any()
        var recording = true
        var stops = 0
        try {
            MicrophoneHandoff.registerRecorder(recorder, { recording }, { recording = false; stops++ })
            MicrophoneHandoff.installMonitor {
                assertFalse("Hardware capture must stop before runtime cleanup", recording)
                assertTrue(MicrophoneHandoff.shouldYield)
            }
            MicrophoneHandoff.requestInterruption("keyboard_microphone_button")
            assertEquals(1, stops)
            assertEquals(0, MicrophoneHandoff.recordingCount())
            assertEquals(1, MicrophoneHandoff.backgroundRecorders.get()) // release still pending
            assertTrue(MicrophoneHandoff.consumeRequest())
            assertFalse(MicrophoneHandoff.consumeRequest())
            try {
                MicrophoneHandoff.registerRecorder(Any(), { true }, {})
                fail("Must not reacquire during handoff")
            } catch (_: IllegalStateException) { }
        } finally {
            MicrophoneHandoff.installMonitor(null)
            MicrophoneHandoff.unregisterRecorder(recorder)
        }
    }
    @Test fun stopAndReleaseCannotExposeAnInconsistentOwnershipSnapshot() {
        val recorder = Any()
        val started = java.util.concurrent.CountDownLatch(1)
        val finishStart = java.util.concurrent.CountDownLatch(1)
        val sampled = java.util.concurrent.CountDownLatch(1)
        var result = -1
        val owner = Thread {
            MicrophoneHandoff.withRecorderLock {
                started.countDown()
                check(finishStart.await(2, java.util.concurrent.TimeUnit.SECONDS))
                MicrophoneHandoff.registerRecorder(recorder, { true }, {})
            }
        }
        val observer = Thread {
            result = MicrophoneHandoff.recordingCount()
            sampled.countDown()
        }
        try {
            owner.start()
            assertTrue(started.await(2, java.util.concurrent.TimeUnit.SECONDS))
            observer.start()
            assertFalse(sampled.await(50, java.util.concurrent.TimeUnit.MILLISECONDS))
            finishStart.countDown()
            owner.join(2000)
            assertTrue(sampled.await(2, java.util.concurrent.TimeUnit.SECONDS))
            assertEquals(1, result)
        } finally {
            finishStart.countDown()
            owner.join(2000); observer.join(2000)
            MicrophoneHandoff.unregisterRecorder(recorder)
        }
    }
    @Test fun standaloneCaptureDoesNotLeaveAnUnownedInterruptionLatch() {
        val recorder = Any()
        var stopped = false
        MicrophoneHandoff.installMonitor(null)
        try {
            MicrophoneHandoff.registerRecorder(recorder, { !stopped }, { stopped = true })
            assertTrue(MicrophoneHandoff.requestDictation())
            assertTrue(stopped)
            assertTrue(MicrophoneHandoff.shouldYield)
            MicrophoneHandoff.finishDictation()
            assertFalse(MicrophoneHandoff.shouldYield)
            assertFalse(MicrophoneHandoff.consumeRequest())
        } finally { MicrophoneHandoff.unregisterRecorder(recorder) }
    }
    @Test fun ownSessionRegistryRetainsRecentlyReleasedSessions() {
        MicrophoneHandoff.registerOwnSession(41)
        assertTrue(MicrophoneHandoff.ownSessionIds().contains(41))
        MicrophoneHandoff.unregisterOwnSession(41)
        assertTrue(MicrophoneHandoff.ownSessionIds().contains(41))
        MicrophoneHandoff.pruneRecentOwnSessions(setOf(41))
        assertTrue(MicrophoneHandoff.ownSessionIds().contains(41))
        MicrophoneHandoff.pruneRecentOwnSessions(emptySet())
        assertFalse(MicrophoneHandoff.ownSessionIds().contains(41))
        MicrophoneHandoff.registerOwnSession(0)
        MicrophoneHandoff.registerOwnSession(-3)
        assertFalse(MicrophoneHandoff.ownSessionIds().contains(0))
        assertFalse(MicrophoneHandoff.ownSessionIds().contains(-3))
    }
    @Test fun boundedAwaitTimesOutNamingHolder() = runBlocking {
        MicrophoneHandoff.setHolderDescription("com.example.recorder")
        MicrophoneHandoff.interrupted.value = true
        try {
            val error = try {
                MicrophoneHandoff.awaitAvailable(300)
                fail("Expected microphone wait to time out")
                null
            } catch (error: MicrophoneUnavailableException) { error }
            assertTrue(error!!.message!!.contains("com.example.recorder"))
        } finally {
            MicrophoneHandoff.interrupted.value = false
            MicrophoneHandoff.setHolderDescription(null)
        }
    }
    @Test fun boundedAwaitReturnsWhenClear() = runBlocking {
        MicrophoneHandoff.interrupted.value = false
        MicrophoneHandoff.awaitAvailable(300)
    }

    @Test fun dictationRecorderIsCountedAndOnlyYieldsToExplicitPriority() {
        val recorder = Any()
        var stops = 0
        MicrophoneHandoff.installMonitor {}
        try {
            MicrophoneHandoff.registerRecorder(recorder, { true }, { stops++ }, dictation = true)
            assertEquals(1, MicrophoneHandoff.recordingCount())
            assertEquals(1, MicrophoneHandoff.backgroundRecorders.get())
            MicrophoneHandoff.requestInterruption("jarvis_dictation")
            MicrophoneHandoff.requestInterruption("recording_state")
            assertEquals(0, stops)
            MicrophoneHandoff.requestInterruption("keyboard_microphone_button")
            assertEquals(1, stops)
        } finally {
            MicrophoneHandoff.unregisterRecorder(recorder)
            MicrophoneHandoff.installMonitor(null)
        }
    }

    @Test fun toleratedHolderClearsLatchAndIsRemovedWhenAbsentOrLastRecorderLeaves() {
        val recorder = Any()
        val holder = RecordingConfigSnapshot(82, 1, false)
        MicrophoneHandoff.installMonitor {}
        try {
            MicrophoneHandoff.interrupted.value = true
            MicrophoneHandoff.updateArbitrationState(listOf(holder), false, false)
            MicrophoneHandoff.tolerateForeignSessions(setOf(82))
            assertFalse(MicrophoneHandoff.interrupted.value)
            assertTrue(MicrophoneHandoff.toleratedSessionIds().contains(82))
            MicrophoneHandoff.pruneToleratedForeignSessions(emptySet())
            assertFalse(MicrophoneHandoff.toleratedSessionIds().contains(82))
            MicrophoneHandoff.tolerateForeignSessions(setOf(82))
            MicrophoneHandoff.registerRecorder(recorder, { true }, {})
            MicrophoneHandoff.unregisterRecorder(recorder)
            assertTrue(MicrophoneHandoff.toleratedSessionIds().isEmpty())
        } finally {
            MicrophoneHandoff.installMonitor(null)
        }
    }

    @Test fun callStartAttemptsDespiteUnknownHolderAndOldLatch() = runBlocking {
        val holder = RecordingConfigSnapshot(83, 1, false)
        MicrophoneHandoff.installMonitor {}
        try {
            MicrophoneHandoff.updateArbitrationState(listOf(holder), false, false)
            MicrophoneHandoff.interrupted.value = true
            MicrophoneHandoff.awaitCallStart(100)
        } finally { MicrophoneHandoff.installMonitor(null) }
    }

    @Test fun callStartWaitExplainsCommunicationAndDictation() = runBlocking {
        MicrophoneHandoff.installMonitor {}
        try {
            MicrophoneHandoff.updateArbitrationState(emptyList(), true, false)
            val communication = try { MicrophoneHandoff.awaitCallStart(30); fail("Expected call wait"); null }
                catch (error: MicrophoneUnavailableException) { error }
            assertTrue(communication!!.message!!.contains("communication call"))
            MicrophoneHandoff.updateArbitrationState(emptyList(), false, false)
            MicrophoneHandoff.requestDictation()
            val dictation = try { MicrophoneHandoff.awaitCallStart(30); fail("Expected dictation wait"); null }
                catch (error: MicrophoneUnavailableException) { error }
            assertTrue(dictation!!.message!!.contains("dictation"))
        } finally {
            MicrophoneHandoff.finishDictation()
            MicrophoneHandoff.installMonitor(null)
        }
    }

    @Test fun explicitPriorityHolderBlocksCallStart() = runBlocking {
        val holder = RecordingConfigSnapshot(84, 1, false)
        MicrophoneHandoff.installMonitor {}
        try {
            MicrophoneHandoff.updateArbitrationState(listOf(holder), false, false)
            MicrophoneHandoff.requestInterruption("keyboard_microphone_button")
            assertTrue(MicrophoneHandoff.priorityHoldActive())
            val held = try { MicrophoneHandoff.awaitCallStart(30); fail("Expected priority wait"); null }
                catch (error: MicrophoneUnavailableException) { error }
            assertTrue(held!!.message!!.contains("higher-priority"))
            MicrophoneHandoff.installMonitor(null)
            MicrophoneHandoff.updateArbitrationState(emptyList(), false, false)
            MicrophoneHandoff.awaitCallStart(100)
        } finally { MicrophoneHandoff.installMonitor(null) }
    }
}
