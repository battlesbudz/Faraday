# Phonon-2.5 English device matrix

Run these checks against one identical release APK/model build on the target
ARM64 phone. Record OS/build, device/SOC, app SHA-256, model archive SHA-256,
runtime selected (`dotprod` or `base-neon`), library-reported kernel/threads,
free storage, room temperature, battery level and test order. Do not infer
physical-device results from emulator or host runs.

## Same-build checks

| Area | Procedure | Record / pass condition |
| --- | --- | --- |
| Install and default | Clean install; inspect recognition selection before changing it. | Whisper NPU remains the default; Phonon is selectable and says English-only/on-phone. |
| Download and extract | Select Phonon and wait through download and extraction. | Progress refers to the 164 MB download; extraction uses pure Java; final state is ready at about 178 MB installed; all pinned hashes pass and the app does not force-close. |
| Cancel | Cancel during download, then select Phonon again. | No installed partial model is exposed; a later selection downloads and installs cleanly. |
| Force-close and resume | Force-close at roughly 156 MB, then during archive verification, extraction and install; reopen Settings and tap Retry. | Selection remains Phonon across force-close. The interrupted stage is named in Settings; the partial download resumes, and a complete verified archive is reused without downloading again. |
| Install recovery | Force-close after staging is marked ready, after the old directory is renamed to backup, and during destination replacement. | A marked staging directory is promoted, a valid backup is restored, and no half-installed destination is exposed. |
| Corruption | On a disposable device, alter one installed file and relaunch/reselect. | Corrupt model is rejected and re-downloaded; a failed install leaves no half-installed model. |
| Selection flows | Exercise normal recognition mode, Whisper mode, dictation and the Android recognition service where enabled. | Phonon is used only when selected. Recognition failure is visible; no transcript is silently borrowed from Whisper. |
| Caption selector | Enable Gemma audio mode and choose each caption engine, including Phonon; toggle captions off. | Selection persists; captions remain display-only; Off avoids recognition model loading. |
| Audio set | Record the fixed phrases below in quiet, quiet speech, moderate room noise, names, and short commands. Compare with Whisper base.en on the same recordings. | Record WER, CER, substitutions/deletions/insertions, punctuation/case and command/name exactness. No claim of superiority without results. |
| Latency | Measure first partial from first captured sample and final from caller seal for 1–5 s, 10–20 s and >30 s utterances. | Record p50/p95 over at least 10 repeats. Distinguish Phonon segment finals from caller turn final. |
| Silence/noise | Capture 10 s silence and 10 s steady non-speech room noise; repeat after speech. | Silence/noise must not create a transcript; record any false words and output. |
| Sound captions | In both transcribed and Gemma-audio caption modes, exercise `(clicking)`, `(muffled speaking)`, `(buzzer buzzing)`, `[background noise]`, and `(door slamming)`, alone and before real words. | Sound-only captions keep listening and create no turn or reply; captions beside speech are removed while the spoken words remain. Captioning Off keeps its existing audio-turn behavior. |
| Long clip | Run an isolated >30 s diagnostic whole-clip decode and live speech with pauses across the 30 s internal segment boundary. | Batch result covers the full clip; live segments join in order; caller endpointing remains in control. |
| Barge-in / endpointing | Speak while assistant audio is active, interrupt at phrase boundary and mid-phrase, then test short pauses and trailing clauses. | Caller barge and Smart Turn outcomes remain correct; partial segment finalization does not prematurely seal the caller turn. |
| Fallback / failures | On a disposable build/device, make the model unavailable or use a deliberately invalid model directory. | Error is surfaced. No partial or guessed transcript is promoted as final. Record that this lane has no automatic Whisper fallback. |
| Delete/reinstall | If model deletion is exposed in the tested UI, delete and select again. | Model is downloaded and validated again. If no delete UI exists, mark N/A. |
| Runtime / 16 KB | Verify device page size and logged runtime selection; exercise load and inference on each supported phone class. | The correct library loads before model load. Record `dotprod` on HWCAP_ASIMDDP and `base-neon` otherwise; no alignment/load errors. |
| APK native packaging | Run the release APK's existing 16 KB ELF audit and inspect Phonon shared objects. | Both Phonon LOAD segments remain 0x4000-aligned and only arm64 JNI ABIs ship; zstd extraction adds no native library. |
| Resources | Run a 15-minute repeated capture set and a 10-minute idle call with Phonon selected. | Record peak/resident memory, battery delta, CPU and thermal state. Header estimate is ~0.7–0.9 GB resident per model; confirm on device. |

## Fixed phrase set and scoring

Speak each phrase naturally at conversational pace, with no coaching during
the capture. Repeat each five times per condition. Store reference text and
raw audio separately; keep audio sample rate/channel metadata. Do not change
the phrase after recording.

1. “Please leave the blue notebook beside the window.”
2. “We will meet at seven fifteen on Thursday morning.”
3. “Turn the hallway light off, then set the volume to four.”
4. “Call Maya Chen after I finish this message.”
5. “Add oat milk, fresh basil, and two red apples to my list.”
6. “The package is for Dr. Nia Patel at 1847 Cedar Avenue.”
7. Quiet: “I think the second door is still open.”
8. No speech: ten seconds of room tone, followed by ten seconds of silence.
9. Long: join phrases 1–7 with natural pauses until the recording exceeds 35 seconds.

Normalize references and hypotheses with one documented scorer version and
the same normalization for Whisper and Phonon. Report WER and CER plus raw
reference/hypothesis, insertions, deletions, substitutions, exact command
success, proper-name exact match, first-partial latency, final latency, peak
memory, battery delta and thermal state. Keep the raw transcript in the local
test report only; application diagnostics must not log transcript contents.

## Known limitation

The shipped libphonon ABI has no hotword-biasing control. Do not interpret
model selection as enabling custom names or vocabulary biasing.

## Standing same-build smoke order

Run these checks after the Phonon checks above, on the same APK, and record
each result in order: voice flashlight on; voice flashlight off; typed bridge
list; typed bridge ping; operated tile action; operated tile Stop; decline a
send confirmation; capture the Settings screen. Keep the existing action and
confirmation behavior unchanged. Phonon remains unproven on a physical phone
until this matrix is completed there; do not describe it as phone-proven.


## Build 2615 download rewrite (2026-12-26)

Build 2611 force-closed on Battles's phone before the full Phonon download completed. Build 2615 copies the Whisper install pattern (plain HTTP 200 download to .part, sync once, archive hash, extract to staging, validate, rename; no Range resume or per-progress state sync; settings progress does no disk reads). Device checks, in build order after 2613: select Phonon and let the full ~164 MB download finish without force-close; extraction/install completes and Phonon shows ready; selection persists across reopen; failure (airplane mode mid-download) shows plain Retry message and leaves no ready claim; then normal-conversation accuracy/latency checks above.
