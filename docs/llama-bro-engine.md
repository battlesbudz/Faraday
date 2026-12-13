# Llama Bro engine

## Phase 1

The persisted `ConversationEngine` setting selects LiteRT-LM or Llama Bro independently from the model choice. Model selection is stored per engine, so switching engines restores that engine's last selected model. LiteRT remains the default. The Llama Bro catalog contains Qwen2.5-3B-Instruct Q4_K_M GGUF (1,929,903,264 bytes), downloaded through the existing resumable foreground model setup path.

The Llama Bro backend lazily loads the selected local GGUF. It requests only the NPU backend and uses context 4096, batch/micro-batch 512, six threads, one parallel slot, no RAM cache, no checkpoints, 128 MiB memory reserve, warning memory checks, and speculative decoding off. KV cache remains at the SDK's F16 default by omission. A missing model or unavailable NPU fails the turn; there is no silent CPU/GPU fallback.

Tool declarations are sourced from Jarvis's `MobileToolCatalog` and filtered with the existing `ToolFolders` turn policy. Typed SDK handlers only acknowledge receipt. Tool-call events become the existing `GenerationResult.toolCalls`; Jarvis still runs strict decoding, voice/tool-intent guards, approval UI, and the existing executor. Tool results are submitted as the next message on that same Llama Bro conversation so generation can continue. No side effect is performed by an SDK handler. The typed adapter currently uses a generic JSON object argument type; Jarvis's strict decoder remains the schema and validation boundary.

Selecting Llama Bro forces voice request selection away from Gemma direct audio and onto the configured Whisper/ASR transcript route. Native audio and image submissions still fail explicitly. The existing voice preparation code still constructs its LiteRT voice engine from the active model selection, however, so end-to-end voice operation with a selected GGUF has not yet been validated or completed. TTS and the surrounding voice flow remain above the backend boundary.

## Phase 2 progress

Added `AlwaysListeningTranscriptStore`, a local text-only journal that drops entries older than 30 days on read/write and has an explicit erase operation. It stores no audio bytes.

The always-listening foreground service, user switch/pause controls, microphone-to-sherpa capture path, and persistence wiring are not implemented yet. The store is currently infrastructure only and receives no transcripts. Automatic day-memory injection from this journal is also not wired. Existing Jarvis memory retrieval remains unchanged; no Llama Bro embedding model is downloaded or loaded by this feature yet. These are outstanding Phase 2 requirements, not working features.

## Verification and limitations

No local Android build or tests were run, as requested. CI must verify the typed SDK calls and dependency coordinates against the spike API. In particular, the generic JSON argument descriptor and event shape need CI compilation and device verification. The existing Jarvis action decoder protects execution if a model emits malformed or unauthorized arguments.
