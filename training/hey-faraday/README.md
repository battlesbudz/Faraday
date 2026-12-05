# Hey Faraday wake-word training

Trains the "Hey Faraday" microWakeWord model with the upstream
microWakeWord recipe (ohf-voice/micro-wake-word @ 4665173, the same
MixedNet architecture and v2 manifest format as the bundled
`hey_jarvis` model), entirely on GitHub Actions via
`.github/workflows/train-hey-faraday.yml`.

Stages (see `pipeline.py`):

1. **pronunciation** — generates a few Piper samples per candidate
   spelling of the phrase and transcribes them with Whisper; the
   spelling whose samples most reliably transcribe back as
   "hey faraday" (FARR-uh-day) is used for bulk generation.
2. **generate** — bulk positives from the multi-speaker LibriTTS-R
   Piper model, phonetically confusable hard negatives ("hey jarvis",
   "hey faraway", ...), a held-out positive set, and cross-voice eval
   positives from piper-tts voices that training never sees.
3. **backgrounds** — MIT room impulse responses, capped AudioSet and
   FMA background pools at 16 kHz, LibriSpeech test-clean for the
   negative evaluation stream.
4. **features** — the notebook augmentation recipe (background noise
   at −5…10 dB SNR, RIR, EQ/distortion/pitch) into spectrogram mmap
   sets, plus the pre-generated negative spectrogram sets
   (dinner_party, dinner_party_eval, no_speech, and speech when disk
   headroom allows — the decision is logged, never silent).
5. **train** — MixedNet, 10k steps, negative class weight 20. Weight
   selection first minimizes ambient false accepts per hour toward
   1.0, then maximizes viable recall: false triggers are the worse
   failure for this app.
6. **evaluate** — the quantized streaming model is run exactly as the
   device runs it (C micro-frontend features, 3 features per
   inference, sliding-window average of 5 probabilities) over the
   held-out positives (clean + augmented), the cross-voice positives,
   and ~4 hours of speech/music/noise. `out/eval_report.json` records
   recall and false-accepts-per-hour across a threshold sweep and the
   chosen operating threshold (lowest threshold with ≤0.2 FA/h and
   ≥90% recall on both synthetic positive sets; otherwise the quality
   gate is recorded as failed with the numbers as measured).

Note: the augmentation and negative datasets carry mixed licenses
(see the upstream notebook); models trained with them are for
non-commercial personal use.

## Round 2 attempt 4

Adds alternate-spelling and diverse Piper voice positives, expands the
hard-negative phrases, and makes mined-negative phase 2 opt-in with
`WW_PHASE2=1`. Training weights can be overridden with
`WW_NEG_CLASS_WEIGHT`, `WW_POS_SAMPLING_WEIGHT`, and `WW_GEN_NEG_PENALTY`.

## Round 2 attempt 5

Alternate-spelling positives are opt-in with `WW_VARIANTS=1`. Hard negatives
are reverted to the 11-phrase set at 250 clips per phrase; Piper training
positives and opt-in phase 2 are retained.

## Round 2 attempt 6

Adds deterministic rate-perturbed positives: 0.65×, 0.75×, 0.85× and 1.2×
duration copies of about 42% of training positives. The workflow exposes
positive sampling weight, negative class weight and generated-negative penalty
as inputs.

## Round 2 attempt 7

Adds 33 false-accept windows mined by the attempt-6 model from eval-disjoint
held-out speech under `mined-negatives/`; they are trained as a sampling-weight-10
negative set in the main mix.

## Round 2 attempt 12

The pipeline is reverted to the exact attempt-7 configuration: attempt 11's
widened MixedNet undertrained and raised false accepts, so capacity is not the
lever. Attempt 12 pushes the axis never maxed on the best configuration:
training steps are dispatched at 80,000 instead of 60,000, since the increase
from 30,000 to 60,000 produced the round's largest recall gain.
