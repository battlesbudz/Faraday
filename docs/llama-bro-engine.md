# Llama Bro engine

## Phase 1

The persisted `ConversationEngine` setting selects LiteRT-LM or Llama Bro independently from the model choice. Model selection is stored per engine, so switching engines restores that engine's last selected model. LiteRT remains the default. The Llama Bro catalog contains Qwen2.5-3B-Instruct Q4_K_M GGUF (1,929,903,264 bytes), downloaded through the existing resumable foreground model setup path.

The Llama Bro backend lazily loads the selected local GGUF. It requests only the NPU backend and uses context 4096, batch/micro-batch 512, six threads, one parallel slot, no RAM cache, no checkpoints, 128 MiB memory reserve, warning memory checks, and speculative decoding off. KV cache remains at the SDK's F16 default by omission. A missing model or unavailable NPU fails the turn; there is no silent CPU/GPU fallback.

Tool declarations are sourced from Jarvis's `MobileToolCatalog` and filtered with the existing `ToolFolders` turn policy. Typed SDK handlers only acknowledge receipt. Tool-call events become the existing `GenerationResult.toolCalls`; Jarvis still runs strict decoding, voice/tool-intent guards, approval UI, and the existing executor. Tool results are submitted as the next message on that same Llama Bro conversation so generation can continue. No side effect is performed by an SDK handler. The typed adapter currently uses a generic JSON object argument type; Jarvis's strict decoder remains the schema and validation boundary.

Voice request selection routes Llama Bro turns through Whisper transcript text. `VoiceTurnPreparation` now skips resident LiteRT engine creation for those turns; it still prepares the existing Whisper capture and Piper TTS resources. The transcript enters Jarvis's regular conversation backend and the response uses the same TTS pipeline. Direct Gemma audio remains available only when LiteRT is selected. This path is implemented but not device-validated here.

## Always-listening transcript memory

`AlwaysListeningService` is an explicitly enabled microphone foreground service. Its capture loop uses the existing `AndroidAudioInput`, Silero speech detector, `AudioTurnCapture`, selected Whisper engine, and existing ASR model store. It persists finalized nonblank text only; audio remains in memory for recognition and is discarded. The Settings panel has the feature switch and pause control, and the persistent notification also has Pause/Resume and Stop actions. The transcript store prunes entries older than 30 days during reads and writes and supports erase.

Before Llama Bro sends a generation prompt, it retrieves up to four matching transcript segments and prepends a labeled, text-only memory block. A pluggable embedding search callback exists in the pure retrieval helper, but no embedder is currently configured in this app, so current retrieval uses labeled keyword overlap with recency as a tie-breaker. LiteRT prompt behavior is unchanged.

## Verification and limitations

Unit tests cover transcript expiry, blank-entry handling, and keyword retrieval. No local Android build or tests were run, as requested. CI must verify the typed SDK calls and dependency coordinates against the spike API. In particular, the generic JSON argument descriptor, Android foreground-service integration, and always-listening microphone lifecycle still need CI/device validation. The current always-listening capture creates a fresh Whisper recognizer per finalized utterance, which may add startup cost on device.
