package com.battlesbudz.jarvis.v2.verification

import android.content.Context
import android.content.ContextWrapper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.battlesbudz.jarvis.v2.ai.*
import com.battlesbudz.jarvis.v2.actions.*
import com.battlesbudz.jarvis.v2.chat.ConversationHistory
import com.battlesbudz.jarvis.v2.chat.ChatAttachment
import com.battlesbudz.jarvis.v2.memory.MemoryOs
import com.battlesbudz.jarvis.v2.ui.*
import com.battlesbudz.jarvis.v2.voice.*
import com.battlesbudz.jarvis.v2.voice.ChatDictation
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w480dp-h900dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
class ReleaseJourneyConversationUiTest {
    companion object {
        @BeforeClass @JvmStatic fun initializeWorkManagerForHarness() {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val configuration = androidx.work.Configuration.Builder().build()
            val helper = runCatching {
                Class.forName("androidx.work.testing.WorkManagerTestInitHelper")
            }.getOrNull()
            if (helper != null) {
                runCatching {
                helper.getMethod("initializeTestWorkManager", Context::class.java, androidx.work.Configuration::class.java)
                    .invoke(null, context, configuration)
                }
            } else {
                runCatching { androidx.work.WorkManager.initialize(context, configuration) }
            }
        }
    }

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private fun tag(value: String) = compose.onNodeWithTag(value, useUnmergedTree = true)
    private fun text(value: String, substring: Boolean = false) = compose.onNodeWithText(value, substring = substring, useUnmergedTree = true)
    private fun click(value: String) { tag(value).performClick() }
    private fun type(value: String, content: String) { tag(value).performTextInput(content) }
    private fun mount(content: @androidx.compose.runtime.Composable () -> Unit) = compose.setContent { MaterialTheme { Surface(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }) { content() } } }
    private fun back() { compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }; compose.waitForIdle() }

    @Test fun test27_controlledConversationSurfaceKeepsCallUntilExplicitEnd() {
        val prefs = context.getSharedPreferences("release-conversation-surface", Context.MODE_PRIVATE); prefs.edit().clear().commit()
        val history = ConversationHistory(prefs); val busy = MutableStateFlow(false); val callState = MutableStateFlow(VoiceSessionState.ACTIVELY_LISTENING)
        val ends = AtomicInteger(); val sends = AtomicInteger(); val memoryBacks = AtomicInteger()
        val memoryFile = File(context.cacheDir, "release-memory-overlay.json").apply { delete() }
        val queueFull = AtomicBoolean(true); val forceChat = androidx.compose.runtime.mutableStateOf(false)
        val forceChatConsumed = AtomicInteger(); val forceChatAck = java.util.concurrent.CountDownLatch(1)
        val activeScreen = mutableStateOf<(@androidx.compose.runtime.Composable () -> Unit)?>(null)
        val screenRevision = mutableIntStateOf(0)
        val committedRevision = AtomicInteger(-1)
        compose.setContent { MaterialTheme { Surface(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }) {
            key(screenRevision.intValue) { activeScreen.value?.invoke() }
            androidx.compose.runtime.SideEffect { committedRevision.set(screenRevision.intValue) }
        } } }
        fun show(content: @androidx.compose.runtime.Composable () -> Unit) {
            // Dispose the outgoing screen and its BackHandlers before installing the next fixture.
            val disposalRevision = screenRevision.intValue + 1
            compose.runOnIdle { activeScreen.value = null; screenRevision.intValue = disposalRevision }
            compose.waitUntil(5_000) { committedRevision.get() == disposalRevision }
            compose.runOnIdle { activeScreen.value = content; screenRevision.intValue++ }
            val contentRevision = disposalRevision + 1
            compose.waitUntil(5_000) { committedRevision.get() == contentRevision }
            compose.waitForIdle()
        }
        try {
            show {
                var showingMemory by remember { mutableStateOf(false) }
                WispAppFrame(presence = {
                ChatHeaderBand(
                    memoryEnabled = true, settingsEnabled = true, conversationsEnabled = true,
                    privateEnabled = true, newEnabled = true, metricsVisible = false,
                    onOpenMemory = { showingMemory = true }, onOpenSettings = {}, onOpenHistory = {},
                    onNewPrivateConversation = {}, onNewConversation = {}, onOpenMetrics = {}, presence = {})
                }) {
                androidx.compose.foundation.layout.Box(Modifier.fillMaxSize()) {
                ConversationScreen(history, busy, callState,
                    onSend = { _, attachment -> sends.incrementAndGet(); if (attachment != null) "Attachments are unavailable while a Voice Call is active." else if (queueFull.get()) "Voice Call input queue is full. Wait for the current turn." else null },
                    selectedModel = LocalModelSpec("release-fixture", "release-fixture.bin", recommendedGpu = false), onSelectConversation = { null },
                    onEndVoice = { done -> ends.incrementAndGet(); done("Voice Call ended.") }, onOpenVoiceCalls = {}, resumedVoice = false,
                    onOpenMemory = { showingMemory = true },
                    forceChatDestination = forceChat.value, onForceChatConsumed = { forceChatConsumed.incrementAndGet(); forceChat.value = false; forceChatAck.countDown() },
                    voiceContent = { visible, _, _, _ -> if (visible) VoiceCallOverlay.Bubble(
                        phase = "Listening", status = VoiceSessionUi.status.value.ifBlank { "Voice Call is listening" },
                        level = .2f, active = true, microphonePaused = false, canStart = false,
                        stopReplyAvailable = false, onStart = {}, onStopReply = {}, onToggleMicrophone = {},
                        onEndCall = { ends.incrementAndGet() }, transcriptSpeaker = "", transcript = "") })
                if (showingMemory) MemoryScreen(memoryOs = MemoryOs(memoryFile), onBack = { showingMemory = false }, callActive = true,
                    onOpenChat = { forceChat.value = true; showingMemory = false })
                }
                }
            }
            VoiceSessionUi.status.value = "Voice Call is listening — controlled fixture with a deliberately long status that must not hide End call on a narrow screen."
            VoiceSessionUi.armed.value = true
            tag("voice_call_overlay").assertExists(); back()
            assertEquals("Back must not end the active call", 0, ends.get())
            tag("voice_call_overlay").assertExists(); tag("voice_call_status").assertExists()
            val endBounds = tag("voice_call_end").getUnclippedBoundsInRoot()
            val rootBounds = compose.onRoot().getUnclippedBoundsInRoot()
            assertTrue("End call must remain visible beside a long status", endBounds.right > endBounds.left && endBounds.right <= rootBounds.right)
            tag("voice_tab").assertDoesNotExist(); tag("chat_tab").assertDoesNotExist()
            click("voice_call_open"); tag("voice_call_overlay").assertExists(); back()
            assertEquals("Back leaves the call bubble open without ending the call", 0, ends.get()); tag("voice_call_overlay").assertExists()
            click("memory_open"); compose.onAllNodesWithText("Memory", useUnmergedTree = true).onFirst().assertExists(); click("memory_nav_chat")
            compose.waitUntil(15_000) { forceChatAck.count == 0L }
            assertTrue("Memory return must be consumed before checking the shared call surface", forceChatAck.count == 0L)
            tag("chat_composer").assertExists(); tag("voice_call_overlay").assertExists()
            assertEquals("Returning from Memory preserves the active overlay", 1, forceChatConsumed.get()); assertEquals(0, ends.get())
            tag("voice_call_status").assertExists(); text("Attachments are unavailable during a voice call. End the call to add one.").assertExists()
            type("chat_composer", "Synthetic typed call follow-up"); click("chat_send"); assertEquals(1, sends.get())
            text("Voice Call input queue is full. Wait for the current turn.").assertExists(); tag("chat_composer").assertTextContains("Synthetic typed call follow-up")
            queueFull.set(false); click("chat_send"); assertEquals(2, sends.get()); tag("chat_send").assertIsNotEnabled()
            click("voice_call_end"); assertEquals(1, ends.get()); VoiceSessionUi.armed.value = false

            val fixtureRoot = File(context.cacheDir, "release-jarvis-app-memory-route").apply { deleteRecursively(); mkdirs() }
            val fixtureContext = object : ContextWrapper(context) {
                override fun getApplicationContext(): Context = this
                override fun getFilesDir() = File(fixtureRoot, "files").apply { mkdirs() }
                override fun getCacheDir() = File(fixtureRoot, "cache").apply { mkdirs() }
                override fun getSharedPreferences(name: String, mode: Int) = context.getSharedPreferences("release-jarvis-app-$name", mode)
            }
            val fixtureStore = ModelStore(fixtureContext); val fixtureSpec = ModelCatalog.gemma4E2b
            val fixturePrefs = fixtureContext.getSharedPreferences("model_setup", Context.MODE_PRIVATE); fixturePrefs.edit().clear().commit()
            val fixtureFile = fixtureStore.fileFor(fixtureSpec).apply { parentFile?.mkdirs(); writeText("ready-state fixture") }
            fixturePrefs.edit().putString("selected_model", fixtureSpec.id).putString("sha256_${fixtureSpec.id}", "ready-state-fixture")
                .putLong("sha256_${fixtureSpec.id}_length", fixtureFile.length()).putLong("sha256_${fixtureSpec.id}_modified", fixtureFile.lastModified())
                .putBoolean("sha256_${fixtureSpec.id}_invalid", false).putBoolean("smoke_test_passed_${fixtureSpec.id}", true).commit()
            assertTrue("The isolated fixture must reach JarvisApp's ready branch", fixtureStore.isUsable() && fixtureStore.smokeTestPassed())
            val appHistory = ConversationHistory(fixtureContext.getSharedPreferences("conversation-history", Context.MODE_PRIVATE))
            val combinedTaskFile = File(fixtureRoot, "combined-tasks.json"); val combinedTaskStore = FileToolTaskStore(combinedTaskFile)
            val combinedLedger = ToolTaskLedger(combinedTaskStore); val combinedApprovals = ActionApprovalStore(combinedTaskStore)
            val combinedGroup = combinedLedger.admit(listOf(ActionRequest("set_volume", mapOf("level" to "25"))), appHistory.current.value.id, ToolAuthority.EXACT_APPROVAL)
            val combinedChoice = ActionDispatchGate(combinedApprovals, combinedLedger).prepare(checkNotNull(combinedLedger.get(combinedGroup.attemptIds.single())))
            val combinedJournal = MutableStateFlow<ToolTaskJournal?>(combinedLedger.journal()); val callsBeforeRoute = ends.get()
            show {
                JarvisApp(store = fixtureStore, conversationHistory = appHistory, chatBusy = busy, callState = callState,
                    onSendChat = { _, _ -> null }, onSelectConversation = { null }, onSelectModel = { null }, onDeleteModel = { null },
                    voicePlayback = MutableStateFlow(VoicePlaybackFrame()), voiceModelStore = TtsModelStore(fixtureContext), phoneTasks = combinedJournal,
                    onPhoneTaskAction = { id, generation, command -> val a = combinedLedger.get(id)?.takeIf { it.generation == generation }; if (command == "deny") a?.approvalId?.let { combinedApprovals.deny(it) }; combinedJournal.value = combinedLedger.journal() },
                    initialVoiceCalls = emptyList(), onRunModelSmokeTest = { it("Ready-state fixture") },
                    onRunReliabilityCheck = { _, _, _, done -> done(Result.failure(IllegalStateException("Reliability checks are disabled in this route fixture."))) },
                    onVoiceTurn = { _, _, _, done -> done("Voice is disabled in this route fixture.") }, onEndVoiceCall = { done -> ends.incrementAndGet(); done("") },
                    onResumeVoiceCall = { _, done -> done(null) }, onDeleteVoiceCall = {}, onRefreshVoiceCalls = { emptyList() },
                    onDownloadGemma = { _, _, _, done -> done("Downloads are disabled in this route fixture.") }, onCancelModelDownload = {},
                    onImportModel = { _, _, done -> done("Imports are disabled in this route fixture.") }, onCopyDiagnostics = {})
            }
            tag("jarvis_wisp").assertExists(); VoiceSessionUi.armed.value = true
            tag("voice_call_overlay").assertExists(); tag("voice_call_status").assertExists()
            if (compose.onAllNodesWithText("Dismiss", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()) text("Dismiss").performClick()
            click("memory_open"); tag("jarvis_wisp").assertExists(); compose.onAllNodesWithText("Memory", useUnmergedTree = true).onFirst().assertExists(); click("memory_nav_chat")
            tag("chat_composer").assertExists(); assertEquals("The parent Memory-to-Chat route must preserve an active call", callsBeforeRoute, ends.get())
            tag("inline_approval_${combinedChoice.task.id}").assertExists(); text("Set media volume to 25%").assertExists(); compose.onAllNodesWithText("Waiting for your approval", useUnmergedTree = true).onFirst().assertExists()
            click("task_deny_${combinedChoice.task.id}"); assertEquals(ToolTaskState.CANCELLED, combinedLedger.get(combinedChoice.task.id)?.state)
            tag("voice_call_overlay").assertExists(); assertEquals("Task approval UI must not end the active call", callsBeforeRoute, ends.get()); tag("voice_call_overlay").assertExists()
            click("memory_open"); click("memory_nav_voice"); tag("voice_call_overlay").assertExists(); tag("chat_composer").assertExists()
            assertEquals("Memory-to-Voice must preserve the same call", callsBeforeRoute, ends.get()); VoiceSessionUi.armed.value = false; fixtureRoot.deleteRecursively()

            show { androidx.compose.foundation.layout.Box(Modifier.fillMaxSize()) { androidx.compose.material3.Text("Underlying call surface"); MemoryScreen(memoryOs = MemoryOs(memoryFile), onBack = { memoryBacks.incrementAndGet() }, callActive = true, callStatus = "A deliberately long controlled call status that must keep the End call action visible on a narrow screen.", onEndCall = { done -> ends.incrementAndGet(); done("Voice Call ended.") }) } }
            compose.onAllNodesWithText("Memory", useUnmergedTree = true).onFirst().assertExists(); tag("memory_back").performClick()
            val memoryEnd = tag("voice_call_end").getUnclippedBoundsInRoot()
            val memoryRootBounds = compose.onRoot().getUnclippedBoundsInRoot()
            assertTrue("Memory must keep End call visible beside a long status", memoryEnd.right > memoryEnd.left && memoryEnd.right <= memoryRootBounds.right)
            back(); assertEquals("Memory overlay must consume system Back before its underlying call surface", 1, memoryBacks.get())
        } finally { VoiceSessionUi.armed.value = false; VoiceSessionUi.status.value = ""; memoryFile.delete() }
    }

    @OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
    @Test fun test30_phoneCallOverlaysUnifiedChatAndKeepsVoiceNoteMic() {
        val prefs = context.getSharedPreferences("release-call-overlay", Context.MODE_PRIVATE); prefs.edit().clear().commit()
        val history = ConversationHistory(prefs); repeat(20) { history.updateReply(history.current.value.id, "swipe-$it", "Scrollable message $it", true) }
        val busy = MutableStateFlow(false); val ends = AtomicInteger(); val liveCaption = "Live speech appears without minimizing"
        try {
            VoiceSessionUi.armed.value = false; VoiceSessionUi.status.value = ""; VoiceSessionUi.phase.value = VoicePhase.IDLE; VoiceSessionUi.liveTranscript.value = ""
            compose.setContent {
                val callArmed by VoiceSessionUi.armed.collectAsState()
                MaterialTheme(colorScheme = androidx.compose.material3.darkColorScheme()) { Surface(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }) {
                    ConversationScreen(history, busy, MutableStateFlow(VoiceSessionState.ACTIVELY_LISTENING), onSend = { _, _ -> null },
                        selectedModel = LocalModelSpec("release-fixture", "release-fixture.bin", recommendedGpu = false), onSelectConversation = { null },
                        onEndVoice = { done -> ends.incrementAndGet(); done("") }, onOpenVoiceCalls = {}, resumedVoice = false,
                        voiceContent = { visible, _, _, _ -> if (visible) VoiceCallOverlay.Bubble(
                            phase = "Listening", status = VoiceSessionUi.status.value.ifBlank { "Voice Call is listening" },
                            level = VoiceSessionUi.level.value, active = callArmed,
                            microphonePaused = VoiceSessionUi.paused.value, canStart = !callArmed,
                            stopReplyAvailable = false, onStart = {}, onStopReply = {},
                            onToggleMicrophone = {}, onEndCall = { ends.incrementAndGet() },
                            videoEnabled = false, onToggleVideo = {},
                            transcriptSpeaker = "You", transcript = liveCaption) })
                } }
            }
            type("chat_composer", "Keep my draft"); tag("chat_voice_input").assertExists()
            busy.value = true; compose.waitForIdle(); tag("voice_call_open").assertIsNotEnabled(); busy.value = false; compose.waitForIdle(); tag("voice_call_open").assertIsEnabled()
            click("voice_call_open"); tag("voice_call_overlay").assertExists(); tag("voice_start").assertExists(); tag("chat_voice_input").assertExists()
            VoiceSessionUi.status.value = "Voice Call is listening · live transcript fixture"; VoiceSessionUi.phase.value = VoicePhase.LISTENING; VoiceSessionUi.armed.value = true
            history.updateReply(history.current.value.id, "streaming-voice", "Transcript is updating while I speak", false); VoiceSessionUi.liveTranscript.value = liveCaption; compose.waitForIdle()
            tag("voice_call_live_transcript").assertTextContains(liveCaption); tag("voice_call_status").assertExists(); tag("voice_call_orb").assertDoesNotExist()
            tag("voice_call_end").assertExists(); tag("voice_call_pause").assertExists(); tag("voice_call_minimize").assertDoesNotExist()
            val overlay = tag("voice_call_overlay").getUnclippedBoundsInRoot(); val transcript = tag("conversation_transcript").getUnclippedBoundsInRoot()
            val overlayWidth = overlay.right - overlay.left; val overlayHeight = overlay.bottom - overlay.top
            val transcriptWidth = transcript.right - transcript.left; val transcriptHeight = transcript.bottom - transcript.top
            assertTrue("Call controls must be visible in the chat window", overlayWidth > 0.dp && overlayHeight > 0.dp)
            assertTrue("The call controls must leave most chat width clear", overlayWidth < transcriptWidth / 2)
            val liveBounds = tag("voice_call_live_transcript").getUnclippedBoundsInRoot()
            assertFalse("Live text must remain outside the floating controls", overlay.left < liveBounds.right && overlay.right > liveBounds.left && overlay.top < liveBounds.bottom && overlay.bottom > liveBounds.top)
            assertTrue("The conversation viewport remains on screen under the bubble", transcriptWidth > 0.dp && transcriptHeight > 0.dp)
            val liveTextBounds = text("Transcript is updating while I speak").getUnclippedBoundsInRoot()
            assertTrue("The live chat transcript remains visible with the bubble", liveTextBounds.right > liveTextBounds.left)
            tag("chat_composer").assertTextContains("Keep my draft", substring = true)
            assertEquals("Keeping the bubble open must not end the call", 0, ends.get()); click("voice_call_open"); tag("voice_call_overlay").assertExists(); assertEquals(0, ends.get())
        } finally { VoiceSessionUi.armed.value = false; VoiceSessionUi.status.value = ""; VoiceSessionUi.phase.value = VoicePhase.IDLE; VoiceSessionUi.liveTranscript.value = "" }
    }

    @Test fun test31_voiceInputReviewsTextAndCancelPreservesDraft() {
        org.robolectric.Shadows.shadowOf(context.applicationContext as android.app.Application)
            .grantPermissions(android.Manifest.permission.RECORD_AUDIO)
        val prefs = context.getSharedPreferences("release-chat-dictation", Context.MODE_PRIVATE); prefs.edit().clear().commit()
        val history = ConversationHistory(prefs); val sends = AtomicInteger(); val sessions = AtomicInteger(); val transcribes = AtomicInteger()
        val textOnlyModel = LocalModelSpec("text-only-fixture", "fixture.bin", recommendedGpu = false)
        val audioSent = AtomicReference<ChatAttachment?>(); val rawPcm = ByteArray(3200) { (it % 127).toByte() }; val cancellations = AtomicInteger()
        VoiceSessionUi.armed.value = false
        val selectedModel = mutableStateOf(textOnlyModel)
        compose.setContent {
            MaterialTheme { Surface(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }) {
            ConversationScreen(history, MutableStateFlow(false), MutableStateFlow(VoiceSessionState.PASSIVE_LISTENING),
                onSend = { text, attachment -> history.appendUser(text, attachment); audioSent.set(attachment); sends.incrementAndGet(); null }, selectedModel = selectedModel.value,
                onSelectConversation = { null }, onEndVoice = {}, onOpenVoiceCalls = {}, resumedVoice = false,
                dictationFactory = { val number = sessions.incrementAndGet(); object : ChatDictation {
                    val result = CompletableDeferred<ByteArray>()
                    override suspend fun record(onStatus: (String) -> Unit): ByteArray { onStatus("Recording controlled speech"); try { return result.await() } catch (e: kotlinx.coroutines.CancellationException) { cancellations.incrementAndGet(); throw e } }
                    override fun finish() { result.complete(rawPcm) }
                    override suspend fun transcribe(pcm: ByteArray, onStatus: (String) -> Unit): String { transcribes.incrementAndGet(); if (number == 3 || number == 5) error("No speech detected. Try recording again."); return "dictated words" }
                } }, voiceContent = { _, _, _, _ -> })
            } }
        }
        fun renderModel(model: LocalModelSpec) { compose.runOnIdle { selectedModel.value = model }; compose.waitForIdle() }
        tag("chat_attach_audio").assertDoesNotExist()
        type("chat_composer", "Existing draft"); click("chat_voice_input"); compose.waitForIdle(); tag("dictation_status").assertExists()
        tag("voice_call_open").assertDoesNotExist(); tag("dictation_send").assertIsNotEnabled(); tag("chat_send").assertDoesNotExist()
        click("dictation_stop"); tag("chat_composer").assertTextContains("Existing draft dictated words"); assertEquals("Dictation must not send a message", 0, sends.get())
        click("chat_voice_input"); tag("dictation_status").assertExists(); click("dictation_cancel"); assertEquals(1, cancellations.get())
        tag("chat_composer").assertTextContains("Existing draft dictated words"); click("chat_voice_input"); click("dictation_stop")
        text("No speech detected. Try recording again.").assertExists(); tag("chat_composer").assertTextContains("Existing draft dictated words"); assertEquals(0, sends.get())
        tag("chat_composer").performTextClearance(); type("chat_composer", "Reviewed and edited"); click("chat_send"); assertEquals(1, sends.get()); assertNull(audioSent.get())
        renderModel(textOnlyModel.copy(supportsAudio = true)); click("chat_voice_input"); tag("dictation_send").assertExists()
        val beforeAudioSend = transcribes.get(); click("dictation_send"); compose.waitUntil(15_000) { sends.get() == 2 }; assertEquals(2, sends.get()); assertEquals("Send must include a transcript", beforeAudioSend + 1, transcribes.get())
        val saved = history.current.value.messages.last(); assertEquals("dictated words", saved.text); assertTrue(saved.spoken); assertNotNull(saved.attachment)
        val reloaded = ConversationHistory(prefs).current.value.messages.last(); assertEquals(saved.text, reloaded.text); assertEquals(saved.attachment, reloaded.attachment)
        tag("chat_voice_input").assertExists(); compose.onNodeWithContentDescription("Play voice message").assertExists()
        val attachment = requireNotNull(audioSent.get()); assertEquals(com.battlesbudz.jarvis.v2.chat.AttachmentKind.AUDIO, attachment.kind)
        val wav = File(requireNotNull(android.net.Uri.parse(attachment.uri).path)).readBytes(); com.battlesbudz.jarvis.v2.chat.AttachmentPolicy.validateAudio(wav)
        assertArrayEquals("Audio payload must preserve the recording", rawPcm, wav.copyOfRange(44, wav.size))
        type("chat_composer", "Keep my draft"); click("chat_voice_input"); click("dictation_send")
        text("No speech detected. Try recording again.").assertExists(); tag("chat_voice_input").assertExists()
        tag("chat_composer").assertTextContains("Keep my draft")
        assertEquals("Failed Send transcription must not send", 2, sends.get()); com.battlesbudz.jarvis.v2.chat.ChatMediaStore.discard(context, attachment)
    }
}
