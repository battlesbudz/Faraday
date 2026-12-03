package com.battlesbudz.jarvis.v2.verification

import android.content.Context
import android.content.ContextWrapper
import android.content.ClipboardManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.battlesbudz.jarvis.v2.chat.ConversationHistory
import com.battlesbudz.jarvis.v2.diagnostics.*
import com.battlesbudz.jarvis.v2.diagnostics.PipelineBenchmarkOutcome
import com.battlesbudz.jarvis.v2.diagnostics.PipelineBenchmarkTurn
import com.battlesbudz.jarvis.v2.memory.*
import com.battlesbudz.jarvis.v2.ui.ConversationScreen
import com.battlesbudz.jarvis.v2.ui.ChatHeaderBand
import com.battlesbudz.jarvis.v2.ui.MemoryScreen
import com.battlesbudz.jarvis.v2.ai.LocalModelSpec
import com.battlesbudz.jarvis.v2.voice.VoiceSessionState
import com.battlesbudz.jarvis.v2.voice.VoiceCallRecord
import com.battlesbudz.jarvis.v2.voice.TranscriptEntry
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w480dp-h900dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
class ReleaseJourneyMemoryUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private fun mount(content: @androidx.compose.runtime.Composable () -> Unit) = compose.setContent { MaterialTheme { Surface(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }) { content() } } }
    private fun tag(name: String) = compose.onNodeWithTag(name, useUnmergedTree = true)
    private fun txt(value: String, substring: Boolean = false) = if (substring) {
        compose.onNodeWithText(value, substring = true, useUnmergedTree = true)
    } else {
        compose.onNodeWithText(value, useUnmergedTree = true)
    }
    private fun scrollIfPossible(action: () -> Unit) {
        try { action() } catch (error: AssertionError) {
            if (!error.message.orEmpty().contains("no parent layout with a Scroll SemanticsAction")) throw error
        }
    }
    private fun clickTag(name: String) { val node = tag(name); scrollIfPossible { node.performScrollTo() }; node.performClick() }
    private fun clickText(value: String) { val node = txt(value); scrollIfPossible { node.performScrollTo() }; node.performClick() }
    private fun input(name: String, value: String) { val node = tag(name); scrollIfPossible { node.performScrollTo() }; node.performTextInput(value) }
    private fun searchMemory(query: String, expected: String) {
        val search = tag("memory_search_input")
        scrollIfPossible { search.performScrollTo() }
        search.performTextClearance()
        tag("memory_search_input").performTextInput(query)
        val result = txt(expected, substring = true)
        scrollIfPossible { result.performScrollTo() }
        result.assertExists()
    }
    private fun clearSearch() { val search = tag("memory_search_input"); scrollIfPossible { search.performScrollTo() }; search.performTextClearance() }

    @Test fun test24_memoryManagerReviewsCorrectsSearchesAndErases() {
        val file = File(context.cacheDir, "release-memory-wiki-journey.db").apply { delete() }
        val store = SQLiteMemoryStore(file)
        val memoryOs = MemoryOs(store)
        val bridge = ConversationMemory(memoryOs)
        val sapphire = "I prefer sapphire notebooks for verification"
        val cobalt = "My favorite color is cobalt"
        val atlas = "Project Atlas uses [[Cobalt]]."
        val cobaltNotes = "Cobalt reference notes for verification."
        val indigo = "I prefer indigo notebooks for verification"
        val persistent = "I prefer persistent amber tea for verification"
        val memoryLifecycleOwner = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry(this).apply { currentState = Lifecycle.State.CREATED }
        }
        fun mountMemoryScreen(loadedMarker: String? = null) {
            mount {
                CompositionLocalProvider(LocalLifecycleOwner provides memoryLifecycleOwner) {
                    MemoryScreen(memoryOs = memoryOs, onBack = {})
                }
            }
            compose.waitUntil(15_000) {
                if (loadedMarker == null) {
                    compose.onAllNodesWithText("Loading saved memories…", useUnmergedTree = true)
                        .fetchSemanticsNodes().isEmpty()
                } else {
                    compose.onAllNodesWithText(loadedMarker, substring = true, useUnmergedTree = true)
                        .fetchSemanticsNodes().isNotEmpty()
                }
            }
        }
        fun addManual(content: String, category: String, topic: String) {
            // The harness composes this dialog trigger in the viewport; its
            // parent is not a scroll container in this route.
            tag("memory_new").performClick(); txt("Add a memory").assertExists()
            input("memory_new_content", content)
            tag("memory_category_$category").performScrollTo().performClick()
            input("memory_topic_input", topic)
            clickTag("memory_propose")
            tag("memory_new_content").assertDoesNotExist()
        }
        try {
            mountMemoryScreen()
            compose.onAllNodesWithText("Memory", useUnmergedTree = true).onFirst().assertExists()
            clickTag("memory_new"); txt("Add a memory").assertExists()
            input("memory_new_content", "Bank account number 1234 5678 9012 3456")
            clickTag("memory_propose"); tag("memory_error").assertExists(); clickText("Cancel")
            val now = System.currentTimeMillis()
            assertEquals(ConversationMemoryOutcome.PROPOSED, bridge.capture(FinalMemoryInput("release-wiki-text", "release-wiki-thread", null, ConversationMemorySource.TEXT, "Remember $sapphire.", now)).outcome)
            assertEquals(ConversationMemoryOutcome.PROPOSED, bridge.capture(FinalMemoryInput("release-wiki-voice", "release-wiki-thread", "release-wiki-call", ConversationMemorySource.VOICE, "$cobalt.", now + 1)).outcome)
            tag("memory_review_tab").assertDoesNotExist()
            searchMemory("sapphire notebooks", sapphire); clearSearch()
            clickTag("memory_wiki_tab"); searchMemory("sapphire notebooks", sapphire); clickText(sapphire)
            txt("Preferences").assertExists(); clickTag("memory_sources_tab")
            txt("Captured from Text conversation", true).performScrollTo().assertExists()
            clickTag("memory_article_back")
            addManual(atlas, "projects", "Atlas"); addManual(cobaltNotes, "knowledge", "Cobalt")
            clickTag("memory_wiki_tab"); searchMemory("atlas", atlas); clickText(atlas)
            tag("memory_article_tab").assertExists(); txt("Atlas").assertExists(); clickText(atlas)
            txt("Memory detail").assertExists(); clickTag("memory_organize")
            txt("Organize memory").assertExists(); tag("memory_organize_category_knowledge").performScrollTo().performClick()
            input("memory_organize_topic", "Verified links"); clickTag("memory_assign")
            tag("memory_organize_topic").assertDoesNotExist()
            clickTag("memory_detail_back"); searchMemory("atlas", atlas); txt("Verified links").assertExists()
            clickText(atlas); txt("Verified links").assertExists(); txt("Linked pages").performScrollTo().assertExists()
            clickText("Cobalt"); txt("Cobalt").assertExists(); txt("Backlinks").performScrollTo().assertExists()
            txt("Verified links").performScrollTo().assertExists(); clickTag("memory_article_back")
            searchMemory("sapphire notebooks", sapphire); clickText(sapphire); tag("memory_article_tab").assertExists()
            clickText(sapphire); clickTag("memory_correct"); txt("Correct memory").assertExists()
            input("memory_new_content", indigo); clickTag("memory_propose"); tag("memory_new_content").assertDoesNotExist()
            clickTag("memory_article_back"); clickTag("memory_wiki_tab")
            searchMemory("sapphire notebooks", "No approved memories match that search.")
            searchMemory("indigo notebooks", indigo); clickText(indigo); tag("memory_article_tab").assertExists()
            clickText(indigo); txt("This is a correction of an earlier saved fact.").assertExists()
            val indigoId = checkNotNull(memoryOs.read().snapshot).memories.first { it.content == indigo }.id
            clickTag("memory_delete"); txt("Erase this memory?").assertExists(); clickTag("memory_delete_cancel")
            txt(indigo).assertExists(); clickTag("memory_delete"); tag("memory_delete_confirm").assertExists()
            clickTag("memory_delete_confirm"); tag("memory_detail_$indigoId").assertDoesNotExist()
            txt("Erase this memory?").assertDoesNotExist()
            tag("memory_search_input").assertExists(); searchMemory("indigo notebooks", "No approved memories match that search.")
            searchMemory("sapphire notebooks", "No approved memories match that search."); clearSearch()
            val rejectedNote = checkNotNull(memoryOs.propose(MemoryProposal("Rejected private note for verification.", MemorySource("release-rejected-note", "manual", now + 2), wikiAssignment = MemoryWikiAssignment(WikiCategory.KNOWLEDGE, "Rejected"))).memory)
            assertEquals(MemoryOutcome.REJECTED, memoryOs.reject(rejectedNote.id, rejectedNote.revision).outcome)
            clickTag("memory_wiki_tab"); searchMemory("rejected private note", "No approved memories match that search."); clearSearch()
            clickTag("memory_history_tab"); txt("Rejected private note for verification.").performScrollTo().assertExists()
            txt("Rejected ·", true).performScrollTo().assertExists()
            addManual(persistent, "preferences", "Tea")
            val reloaded = SQLiteMemoryStore(file).use { checkNotNull(it.read().snapshot) }
            assertTrue("A separately opened store must retain the approved record after recreation", reloaded.memories.any { it.content == persistent && it.reviewStatus == MemoryReviewStatus.APPROVED })
            assertTrue("Manual category/topic organization must also survive a separate store reopen", reloaded.memories.any { it.content == atlas && it.wikiAssignment == MemoryWikiAssignment(WikiCategory.KNOWLEDGE, "Verified links") })
            mountMemoryScreen(persistent)
            clickTag("memory_wiki_tab"); searchMemory("persistent amber tea", persistent); clearSearch()
            clickTag("memory_erase_all"); txt("Erase all memories?").assertExists(); clickText("Cancel"); txt("Erase all memories?").assertDoesNotExist()
            searchMemory("persistent amber tea", persistent); clearSearch(); clickTag("memory_erase_all")
            txt("Erase all memories?").assertExists(); clickTag("memory_delete_all_confirm")
            txt("No memory history yet.").assertExists(); clickTag("memory_wiki_tab")
            searchMemory("persistent amber tea", "No approved memories match that search."); clearSearch()
            val pendingOnly = checkNotNull(memoryOs.propose(MemoryProposal("Pending ledger-only note", MemorySource("release-pending-only", "manual", System.currentTimeMillis()))).memory)
            val rejectedOnly = checkNotNull(memoryOs.propose(MemoryProposal("Rejected ledger-only note", MemorySource("release-rejected-only", "manual", System.currentTimeMillis() + 1))).memory)
            assertEquals(MemoryOutcome.REJECTED, memoryOs.reject(rejectedOnly.id, rejectedOnly.revision).outcome)
            mountMemoryScreen(pendingOnly.content); clickTag("memory_history_tab")
            txt(pendingOnly.content).performScrollTo().assertExists(); txt(rejectedOnly.content).performScrollTo().assertExists()
            clickTag("memory_erase_all"); txt("Erase all memories?").assertExists(); clickTag("memory_delete_all_confirm")
            txt("No memory history yet.").assertExists()
        } finally { store.close(); file.delete() }
    }

    @Test fun test29_eachAssistantReplyKeepsPersistedMetricsAcrossReload() {
        val prefs = context.getSharedPreferences("release-live-metrics", Context.MODE_PRIVATE); prefs.edit().clear().commit()
        val history = ConversationHistory(prefs); val threadId = history.current.value.id
        history.updateReply(threadId, "one", "First response", true)
        history.updateReplyMetrics(threadId, "one") { it.submitted(100).firstRawToken(220).copy(estimatedTokensPerSecond = 12.5) }
        history.updateReply(threadId, "two", "Second response", true)
        history.updateReplyMetrics(threadId, "two") { it.submitted(400).firstRawToken(760).copy(estimatedTokensPerSecond = 5.0) }
        mount { ConversationScreen(history, MutableStateFlow(false), MutableStateFlow(VoiceSessionState.PASSIVE_LISTENING), onSend = { _, _ -> null }, selectedModel = LocalModelSpec("release-fixture", "release-fixture.bin", recommendedGpu = false), onSelectConversation = { null }, onEndVoice = {}, onOpenVoiceCalls = {}, resumedVoice = false, voiceContent = { _, _, _, _ -> }) }
        tag("reply_metrics_one").assertTextContains("TTFT 0.12s", substring = true)
        tag("reply_metrics_two").assertTextContains("TTFT 0.36s", substring = true)
        val reloaded = ConversationHistory(prefs)
        assertEquals(12.5, checkNotNull(reloaded.current.value.messages.first { it.id == "one" }.metrics?.estimatedTokensPerSecond), 0.0)
        assertEquals(5.0, checkNotNull(reloaded.current.value.messages.first { it.id == "two" }.metrics?.estimatedTokensPerSecond), 0.0)
    }
    @Test fun test46_replyMetricsExportOnlyTheirConversationAcrossReload() {
        val directory = File(context.cacheDir, "release-conversation-benchmarks").apply { deleteRecursively(); mkdirs() }
        val fixtureContext = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun getNoBackupFilesDir(): File = directory
        }
        val prefs = context.getSharedPreferences("release-benchmark-conversation", Context.MODE_PRIVATE); prefs.edit().clear().commit()
        val history = ConversationHistory(prefs); val thread = history.current.value.id; val reply = "conversation-benchmark-reply"
        history.syncCall(VoiceCallRecord("benchmark-call", System.currentTimeMillis(), conversationId = thread,
            transcript = listOf(TranscriptEntry("Jarvis", "Measured reply", replyId = reply, metrics = ReplyMetrics().submitted(100).firstRawToken(200)))))
        val row = history.current.value.messages.single()
        assertEquals(reply, ConversationHistory(prefs).current.value.messages.single().sourceReplyId)
        val store = AndroidPipelineBenchmarkStore(fixtureContext)
        try {
            val provenance = store.captureProvenance(configuration = mapOf("reply_id" to reply, "evidence" to "controlled_fixture"))
            for (conversation in listOf(thread, "other-conversation")) store.append(PipelineBenchmarkTurn(
                turnId = "attempt-$conversation", channel = "text", capturedAtEpochMs = System.currentTimeMillis(), provenance = provenance,
                outcome = PipelineBenchmarkOutcome.COMPLETE, clock = "controlled_fixture", stageOffsetsMs = mapOf("turn_started" to 0, "turn_finished" to 200), conversationId = conversation))
            runBlocking { store.flush() }; val restored = AndroidPipelineBenchmarkStore(fixtureContext)
            assertEquals(1, restored.report(conversationId = thread).turns.size)
            compose.setContent {
                MaterialTheme { Surface(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }) {
                    Column(Modifier.fillMaxSize()) {
                        val settingsState = remember { mutableStateOf(false) }; val historyState = remember { mutableStateOf(false) }
                        val headerErrorState = remember { mutableStateOf<String?>(null) }; val inputBusyState = remember { mutableStateOf(false) }
                        val benchmarksState = remember { mutableStateOf(false) }; val benchmarkReplyState = remember { mutableStateOf<String?>(null) }
                        ChatHeaderBand(memoryEnabled = true, settingsEnabled = true, conversationsEnabled = true, privateEnabled = true, newEnabled = true,
                            metricsVisible = true, onOpenMemory = {}, onOpenSettings = { settingsState.value = true }, onOpenHistory = { historyState.value = true },
                            onNewPrivateConversation = { headerErrorState.value = "Private chat is unavailable right now." }, onNewConversation = { headerErrorState.value = null },
                            onOpenMetrics = { benchmarkReplyState.value = null; benchmarksState.value = true }, presence = {})
                        ConversationScreen(history, MutableStateFlow(false), MutableStateFlow(VoiceSessionState.PASSIVE_LISTENING),
                            onSend = { _, _ -> null }, selectedModel = LocalModelSpec("release-fixture", "fixture.bin", recommendedGpu = false),
                            onSelectConversation = { null }, onEndVoice = {}, onOpenVoiceCalls = {}, resumedVoice = false,
                            pipelineBenchmarkStore = restored, settingsOpenState = settingsState, historyOpenState = historyState,
                            headerErrorState = headerErrorState, inputBusyState = inputBusyState,
                            benchmarksOpenState = benchmarksState, benchmarkReplyState = benchmarkReplyState, voiceContent = { _, _, _, _ -> })
                    }
                } }
            }
            tag("conversation_metrics_open").performClick(); tag("pipeline_benchmark_screen").assertExists()
            tag("pipeline_benchmark_close").performClick(); tag("reply_metrics_${row.id}").performClick(); tag("pipeline_benchmark_screen").assertExists()
            tag("pipeline_benchmark_copy_json").performClick(); compose.waitForIdle(); tag("pipeline_benchmark_status").assertExists()
            compose.waitUntil(15_000) {
                context.getSystemService(ClipboardManager::class.java).primaryClip
                    ?.getItemAt(0)?.coerceToText(context)?.isNotBlank() == true
            }
            val clipboard = context.getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
            val report = JSONObject(clipboard)
            assertEquals(1, report.getJSONArray("turns").length())
            assertEquals(thread, report.getJSONArray("turns").getJSONObject(0).getString("conversationId"))
            assertFalse(clipboard.contains("other-conversation")); assertFalse(clipboard.contains("Measured reply"))
            tag("pipeline_benchmark_close").performClick(); tag("chat_composer").assertExists()
        } finally { runBlocking { store.clear() }; directory.deleteRecursively(); prefs.edit().clear().commit() }
    }
}
