package com.battlesbudz.jarvis.v2.verification

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertDoesNotExist
import androidx.compose.ui.test.assertExists
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodes
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.battlesbudz.jarvis.v2.ai.ModelStore
import com.battlesbudz.jarvis.v2.ai.PhoneProfile
import com.battlesbudz.jarvis.v2.diagnostics.AndroidPipelineBenchmarkStore
import com.battlesbudz.jarvis.v2.voice.AsrEngine
import com.battlesbudz.jarvis.v2.voice.VoiceInputMode
import com.battlesbudz.jarvis.v2.ui.ModelBrowser
import com.battlesbudz.jarvis.v2.ui.ModelSelectionSection
import com.battlesbudz.jarvis.v2.ui.ModelSetupActions
import com.battlesbudz.jarvis.v2.ui.ModelSetupState
import com.battlesbudz.jarvis.v2.ui.VoiceInputSettings
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w480dp-h900dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReleaseJourneyModelUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val modelPrefs get() = context.getSharedPreferences("model_setup", Context.MODE_PRIVATE)
    private val voicePrefs get() = context.getSharedPreferences("voice_input", Context.MODE_PRIVATE)
    private val phone = PhoneProfile("Release fixture", "Fixture", "Fixture",
        12_000_000_000L, 8_000_000_000L, 20_000_000_000L, true)

    @Before fun clearPrefs() {
        modelPrefs.edit().clear().commit()
        voicePrefs.edit().clear().commit()
    }

    @After fun clearTestPrefs() {
        modelPrefs.edit().clear().commit()
        voicePrefs.edit().clear().commit()
    }

    private fun modelStore() = ModelStore(context)

    private fun setupState(store: ModelStore = modelStore()): ModelSetupState {
        val actions = ModelSetupActions(
            select = { spec ->
                if (!store.tryBeginModelOperation()) "Model operation is busy."
                else try { store.selectModel(spec); null }
                catch (error: Throwable) { error.message ?: "Could not select model." }
                finally { store.endModelOperation() }
            },
            delete = { "" }, test = {}, download = { _, _, _, _ -> },
            pauseDownload = {}, discardDownload = { _, _ -> }, importModel = { _, _, _ -> },
            runReliabilityCheck = { _, _, _, _ -> }
        )
        return ModelSetupState(store, mutableStateOf(false), mutableStateOf("")) { actions }
    }

    private fun setupSurface(state: ModelSetupState) {
        compose.setContent {
            MaterialTheme {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    ModelSelectionSection(
                        state = state, enabled = true,
                        benchmarkStore = AndroidPipelineBenchmarkStore(context), onOpenMemory = {},
                        simplified = true
                    )
                }
            }
        }
    }

    @Test fun test02_searchHasAnHonestEmptyState() {
        setupSurface(setupState())
        compose.onNodeWithTag("model_browse").performClick()
        compose.onNodeWithTag("model_search").performTextInput("no-such-jarvis-model-8429")
        compose.onNodeWithText("No matching models.", substring = true).assertExists()
        compose.onNodeWithText("Done").performClick()
    }

    @Test fun test03_browsingDoesNotChangeTheSelectedModel() {
        modelPrefs.edit().putString("selected_model", "Gemma-4-E2B-it").commit()
        val state = setupState()
        setupSurface(state)
        compose.onNodeWithText("Gemma-4-E2B-it").assertExists()
        compose.onNodeWithTag("model_browse").performClick()
        compose.onNodeWithTag("model_search").performTextInput("Gemma-4-E4B-it")
        compose.onNodeWithTag("model_family_Gemma").performClick()
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithText("Gemma-4-E2B-it").assertExists()
    }

    @Test fun test10_modelIssueWarningPrecedesSelectionAndCancelPreservesModel() {
        modelPrefs.edit().putString("selected_model", "Gemma-4-E2B-it").commit()
        setupSurface(setupState())
        compose.onNodeWithTag("model_browse").performClick()
        compose.onNodeWithTag("model_search").performTextInput("Zamba2-2.7B")
        compose.onNodeWithTag("model_family_Zamba").performClick()
        compose.onNodeWithText("Warning: GPU startup reportedly rebooted", substring = true)
            .performScrollTo().assertExists()
        compose.onNodeWithTag("model_choose_Zamba2-2.7B-instruct").performScrollTo().performClick()
        compose.onNodeWithText("Known issue — read before choosing").assertExists()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithText("Gemma-4-E2B-it").assertExists()
    }

    @Test fun test11_modelDetailsAreOptionalAndDoNotChangeSelection() {
        modelPrefs.edit().putString("selected_model", "Gemma-4-E2B-it").commit()
        val state = setupState()
        setupSurface(state)
        val selectedBefore = modelStore().selectedModel().id
        assertEquals("Gemma-4-E2B-it", selectedBefore)
        compose.onAllNodes(androidx.compose.ui.test.hasText("bundle /", substring = true)).assertCountEquals(0)
        compose.onNodeWithTag("selected_model_details").performClick()
        compose.onNodeWithText("About this model").assertExists()
        compose.onNodeWithText("Close details").performClick()
        compose.onNodeWithText("Gemma-4-E2B-it").assertExists()
        compose.onNodeWithTag("model_browse").performClick()
        compose.onNodeWithTag("model_search").performTextInput("Gemma")
        compose.onNodeWithTag("model_family_Gemma").performClick()
        compose.onNodeWithTag("model_list").assertExists()
        compose.onNodeWithText("Not yet verified for this Jarvis setup.").assertExists()
        compose.onAllNodes(androidx.compose.ui.test.hasText("bundle /", substring = true)).assertCountEquals(0)
        compose.onNodeWithTag("model_details_Gemma3-1B-IT").performScrollTo().performClick()
        compose.onNodeWithText("About this model").assertExists()
        compose.onNodeWithText("Close details").performClick()
        compose.onNodeWithTag("model_choose_Gemma3-1B-IT").assertExists()
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithTag("model_search").assertDoesNotExist()
        compose.onNodeWithTag("selected_model_details").assertExists()
        compose.onNodeWithText(selectedBefore).assertExists()
        assertEquals("Details must not change the durable model selection", selectedBefore,
            modelStore().selectedModel().id)
    }

    @Test fun test33_downloadDoesNotSelectOrDismissCurrentModel() {
        val store = modelStore()
        val selectedId = store.selectedModel().id
        val requested = AtomicReference<String?>()
        val chosen = AtomicReference<String?>()
        val choices = AtomicInteger(0)
        val dismissals = AtomicInteger(0)
        val downloadDelivered = java.util.concurrent.CountDownLatch(1)
        val selectionDismissed = java.util.concurrent.CountDownLatch(1)
        compose.setContent {
            MaterialTheme {
                ModelBrowser(phone, selectedId, { it.id == selectedId }, AndroidPipelineBenchmarkStore(context),
                    onSelect = { chosen.set(it.id); choices.incrementAndGet(); null },
                    onDismiss = { dismissals.incrementAndGet(); selectionDismissed.countDown() },
                    onDownload = { requested.set(it.id); downloadDelivered.countDown() })
            }
        }
        compose.onNodeWithTag("model_search").performTextInput("LFM2.5-230M")
        compose.onNodeWithTag("model_family_Liquid · LFM").performClick()
        compose.onNodeWithTag("model_download_LFM2.5-230M").performScrollTo().performClick()
        assertTrue("Download callback must arrive within the UI deadline",
            downloadDelivered.await(15, java.util.concurrent.TimeUnit.SECONDS))
        assertEquals("LFM2.5-230M", requested.get())
        assertEquals("Download must not choose the requested model", 0, choices.get())
        assertEquals("Download must keep the browser available", 0, dismissals.get())
        assertEquals(selectedId, store.selectedModel().id)
        compose.onNodeWithTag("model_choose_LFM2.5-230M").performScrollTo().performClick()
        assertTrue("Choose dismissal callback must arrive within the UI deadline",
            selectionDismissed.await(15, java.util.concurrent.TimeUnit.SECONDS))
        assertEquals("Choosing remains a separate explicit action", 1, choices.get())
        assertEquals("LFM2.5-230M", chosen.get())
        assertEquals(1, dismissals.get())
    }

    @Test fun test47_audioInputChoiceAndDisplayCaptionTogglePersistWithoutLoadingModels() {
        VoiceInputMode.select(context, VoiceInputMode.TRANSCRIBED_TEXT)
        VoiceInputMode.captionEngine(context, null)
        val renderRevision = mutableIntStateOf(0)
        compose.setContent {
            MaterialTheme {
                Surface(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }) {
                    key(renderRevision.intValue) {
                        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
                            VoiceInputSettings(enabled = true, onBusy = {})
                        }
                    }
                }
            }
        }
        compose.onNodeWithText("Use Gemma audio understanding").performClick()
        assertEquals(VoiceInputMode.GEMMA_AUDIO, VoiceInputMode.selected(context))
        compose.onNodeWithText("Captions are display-only", substring = true).assertExists()
        compose.onNodeWithText("Off").assertExists()
        for ((label, engine, tag) in listOf(
            Triple("Whisper base · Snapdragon NPU", AsrEngine.WHISPER_NPU, "whisper_npu"),
            Triple("Whisper base.en", AsrEngine.WHISPER, "whisper"),
            Triple("Off", null, "off")
        )) {
            compose.onNodeWithTag("gemma_caption_engine").performClick()
            compose.onNodeWithTag("gemma_caption_$tag").performClick()
            assertEquals(engine, VoiceInputMode.captionEngine(context))
            compose.runOnIdle { renderRevision.intValue++ }
            compose.waitForIdle()
            compose.onNodeWithText(label).assertExists()
        }
        assertFalse(VoiceInputMode.captions(context))
        compose.onNodeWithText("Use Speech recognition").performClick()
        assertEquals(VoiceInputMode.TRANSCRIBED_TEXT, VoiceInputMode.selected(context))
        assertNull(VoiceInputMode.captionEngine(context))
    }

    @Test fun test90_modelSelectionPersistsAcrossRecreation() {
        val store = modelStore()
        val state = setupState(store)
        compose.setContent { MaterialTheme { setupUiForRecreation(state) } }
        compose.onNodeWithTag("model_browse").performClick()
        compose.onNodeWithTag("model_search").performTextInput("Gemma-4-E4B-it")
        compose.onNodeWithTag("model_family_Gemma").performClick()
        compose.onNodeWithTag("model_list").assertExists()
        compose.onNodeWithTag("model_choose_Gemma-4-E4B-it").performScrollTo().performClick()
        compose.onNodeWithText("Gemma-4-E4B-it").assertExists()
        compose.activityRule.scenario.recreate()
        val restored = modelStore()
        compose.activityRule.scenario.onActivity { host ->
            host.setContent { MaterialTheme { setupUiForRecreation(setupState(restored)) } }
        }
        compose.onNodeWithText("Gemma-4-E4B-it").assertExists()
    }

    @Composable private fun setupUiForRecreation(state: ModelSetupState) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            ModelSelectionSection(state, true, AndroidPipelineBenchmarkStore(context), {}, simplified = true)
        }
    }
}
