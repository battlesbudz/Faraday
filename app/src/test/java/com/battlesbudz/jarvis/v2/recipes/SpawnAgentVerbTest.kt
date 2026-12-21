package com.battlesbudz.jarvis.v2.recipes

import com.battlesbudz.jarvis.v2.agents.IntentGate
import com.battlesbudz.jarvis.v2.agents.SpawnRequest
import com.battlesbudz.jarvis.v2.agents.SpawnOutcome
import com.battlesbudz.jarvis.v2.agents.SubAgentRegistry
import com.battlesbudz.jarvis.v2.agents.SubAgentState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpawnAgentVerbTest {
    private val valid = mapOf("title" to "Review code", "task" to "Inspect the module.")

    @Test fun validateAcceptsMinimalAndFullFields() {
        assertTrue(SpawnAgentVerb.validate(valid).isEmpty())
        assertTrue(SpawnAgentVerb.validate(valid + mapOf(
            "max_tool_calls" to "75", "max_wall_minutes" to "25", "tool_groups" to "files, android-ui,files",
        )).isEmpty())
    }

    @Test fun validateRejectsInvalidBoundsAndGroups() {
        val invalid = listOf(
            mapOf("title" to " ", "task" to "task"),
            mapOf("title" to "title", "task" to " "),
            valid + ("title" to "t".repeat(121)),
            valid + ("task" to "t".repeat(4001)),
            valid + ("max_tool_calls" to "0"),
            valid + ("max_tool_calls" to "101"),
            valid + ("max_tool_calls" to "lots"),
            valid + ("max_wall_minutes" to "0"),
            valid + ("max_wall_minutes" to "31"),
            valid + ("tool_groups" to "BadGroup"),
            valid + ("tool_groups" to (1..9).joinToString(",") { "group$it" }),
        )
        invalid.forEach { assertTrue("$it", SpawnAgentVerb.validate(it).isNotEmpty()) }
    }

    @Test fun placeholdersAreDeferredByValidateButRejectedByParse() {
        val fields = mapOf("title" to "{title}", "task" to "{task}", "max_tool_calls" to "{calls}",
            "max_wall_minutes" to "{minutes}", "tool_groups" to "{groups}")
        assertTrue(SpawnAgentVerb.validate(fields).isEmpty())
        assertNull(SpawnAgentVerb.parse(fields))
    }

    @Test fun spawnQueuesAndReadsBackWithoutLeakingTitleOrTask() {
        val registry = SubAgentRegistry(newId = { "agent-1" })
        val title = "Private title"
        val task = "Private task content"
        val fields = mapOf("title" to title, "task" to task, "max_tool_calls" to "7",
            "max_wall_minutes" to "3", "tool_groups" to "files,android-ui,files")
        val result = SpawnAgentVerb.spawn(registry, fields)
        assertTrue(result.ok)
        assertTrue(result.message.contains("agent-1"))
        assertTrue(result.message.contains("queued"))
        assertTrue(result.message.contains("will not start on its own"))
        assertFalse(result.message.contains(title))
        assertFalse(result.message.contains(task))
        val agent = registry.snapshot("agent-1")!!
        assertEquals(SubAgentState.QUEUED, agent.state)
        assertEquals(7, agent.maxToolCalls)
        assertEquals(180_000L, agent.maxWallMs)
        assertEquals(setOf("files", "android-ui"), agent.toolGroups)
    }

    @Test fun spawnRejectsUnavailableFullRegistryAndInvalidInput() {
        assertFalse(SpawnAgentVerb.spawn(null, valid).ok)
        var nextId = 0
        val registry = SubAgentRegistry(newId = { "agent-${nextId++}" })
        val bad = SpawnAgentVerb.spawn(registry, valid + ("max_tool_calls" to "0"))
        assertFalse(bad.ok)
        assertEquals(0, registry.activeCount())
        repeat(4) { index ->
            assertTrue(registry.spawn(SpawnRequest(title = "Agent $index", task = "Task"),
                IntentGate.decide("ACT", true, true)) is SpawnOutcome.Started)
        }
        val refused = SpawnAgentVerb.spawn(registry, valid)
        assertFalse(refused.ok)
        assertTrue(refused.message.contains("Active sub-agent limit reached."))
        assertEquals(4, registry.activeCount())
    }
}
