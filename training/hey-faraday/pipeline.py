#!/usr/bin/env python3
"""Hey Faraday microWakeWord training pipeline.

Replicates the upstream microWakeWord basic training notebook
(ohf-voice/micro-wake-word @ 4665173) as scripted stages so it can run
unattended on GitHub Actions:

  pronunciation  Pick the piper-sample-generator spelling whose samples
                 transcribe back as "hey faraday" most reliably (Whisper).
  generate       Bulk positive samples + phonetically confusable hard
                 negatives, plus held-out and cross-voice eval positives.
  backgrounds    MIT RIRs + capped AudioSet / FMA background pools (16 kHz).
  features       Augmented spectrogram feature sets (notebook recipe) and
                 the pre-generated negative spectrogram sets.
  train          MixedNet training via microwakeword.model_train_eval.
  evaluate       Streaming quantized-model evaluation: threshold sweep for
                 recall (held-out, noisy, cross-voice) and false accepts
                 per hour on long-form negative audio.

All data lives under $WW_WORK (default ~/ww-work); only final artifacts
are copied into ./out for upload. Every stage prints the counts it
produced; a stage that cannot do its job exits non-zero rather than
silently degrading the dataset.
"""
import argparse
import json
import os
import shutil
import subprocess
import sys
from pathlib import Path

WORK = Path(os.environ.get("WW_WORK", str(Path.home() / "ww-work")))
PSG = WORK / "piper-sample-generator"  # rhasspy/piper-sample-generator clone
SAMPLES_DIR = WORK / "generated_samples"
NEG_CLIPS_DIR = WORK / "generated_negatives"
EVAL_POS_DIR = WORK / "eval_pos_raw"
EVAL_VOICE_DIR = WORK / "eval_pos_voices"
OUT_DIR = Path(__file__).resolve().parent / "out"

REAL_SRC = Path(os.environ.get(
    "WW_REAL_VOICES",
    str(Path(__file__).resolve().parent / "real-voices")))
REAL_TRAIN_DIR = WORK / "real_train_raw"
REAL_EVAL_DIR = WORK / "real_eval_raw"

# Round 8 (Kokoro axis): pre-generated Kokoro-82M synthetic positives,
# committed to the branch as FLAC-in-tar.gz shards + manifest.json under
# kokoro-positives/ next to this file (see PIPELINE-NOTES.md for the
# size math; raw WAVs would be ~170 MB / ~4,480 blob POSTs). They are
# folded into SAMPLES_DIR -- the synthetic feature set at sampling
# weight pos_weight (3.0) -- never into REAL_TRAIN_DIR (weight 10).
KOKORO_SRC = Path(os.environ.get(
    "WW_KOKORO_POSITIVES",
    str(Path(__file__).resolve().parent / "kokoro-positives")))
# Exact dataset counts for the measured run. If the final accepted
# Kokoro count differs from 4480, update EXPECTED_KOKORO_CLIPS (and the
# notes) in the same commit -- do not relax these to ranges.
EXPECTED_SYNTHETIC_BASE = 31796   # Round 4 synthetic total, pre-Kokoro
EXPECTED_KOKORO_CLIPS = 4480
EXPECTED_REAL_TRAIN = 392         # 56 sources + 336 identity variants
EXPECTED_EVAL = {"clean": 200, "cross_voice": 108, "real": 17}

TARGET_TEXT = "hey faraday"
SPELLING_CANDIDATES = ["hey faraday", "hey fairaday", "hey farraday", "hey faruhday"]
# Accepted-risk ruling (Battles 2026-12-09): phrases containing the ACTUAL
# word "Faraday" ("faraday", "michael faraday", "faraday cage",
# "okay faraday" -- all used in rounds <=3c) are NOT hard negatives and
# detections on them are not false accepts. Only sound-alikes WITHOUT the
# word stay in the negative set.
HARD_NEGATIVE_PHRASES = [
    "hey jarvis",
    "hey faraway",
    "hey fair day",
    "hey friday",
    "hey farad",
    "hey sarah day",
    "a fair day",
    "friday",
    "hey fair today",
    "hey holiday",
    "hey saturday",
]


def log(msg):
    print(f"[pipeline] {msg}", flush=True)


def run(cmd, cwd=None):
    log("$ " + " ".join(str(c) for c in cmd) + (f"  (cwd={cwd})" if cwd else ""))
    subprocess.run([str(c) for c in cmd], cwd=cwd, check=True)


def run_capture(cmd, cwd=None, log_path=None):
    """Like run(), but tees merged stdout/stderr to log_path and returns it."""
    log("$ " + " ".join(str(c) for c in cmd) + (f"  (cwd={cwd})" if cwd else ""))
    proc = subprocess.Popen(
        [str(c) for c in cmd], cwd=cwd,
        stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True,
        errors="replace")
    chunks = []
    fh = open(log_path, "w") if log_path else None
    for line in proc.stdout:
        chunks.append(line)
        if fh:
            fh.write(line)
            fh.flush()
        sys.stdout.write(line)
        sys.stdout.flush()
    if fh:
        fh.close()
    rc = proc.wait()
    if rc != 0:
        raise subprocess.CalledProcessError(rc, cmd)
    return "".join(chunks)


# ------------------------------------------------------- round 3c selection
import re as _re_mod

_TRAJ_RE = _re_mod.compile(
    r"Step (\d+) \(nonstreaming\): Validation: .*?"
    r"estimated false positives per hour = ([0-9.eE+-]+), .*?"
    r"average viable recall = ([0-9.eE+-]+)")


def _parse_trajectory(text):
    """[(step, ambient_faph, average_viable_recall)] in eval order."""
    out = []
    for m in _TRAJ_RE.finditer(text):
        out.append((int(m.group(1)), float(m.group(2)), float(m.group(3))))
    return out


def _upstream_best_step(traj, target=1.0):
    """Replay upstream train.py's two-step best-weights selection."""
    best_min, best_max, best_step = 10000.0, 0.0, None
    for step, faph, viable in traj:
        if (
            (faph <= target and (viable > best_max or best_min > target))
            or (faph > target and faph < best_min)
            or (faph == best_min and viable > best_max)
        ):
            best_min, best_max, best_step = faph, viable, step
    return best_step


def _select_candidates(traj):
    """Deterministic candidate checkpoints from one training trajectory.

    primary        = max average viable recall (the Round 3c export rule)
    quiet_viable   = lowest ambient FAPH among steps within 90% of peak
    low_faph       = max viable recall among steps at/below the 1.0 FAPH
                     target (the gate-region candidate), if any
    upstream_best  = the step upstream best_weights would have exported
    last           = final step (the Round 3b export rule)
    """
    if not traj:
        return [], None
    peak_step, _, peak_viable = max(traj, key=lambda r: r[2])
    picks = [("primary_max_viable_recall", peak_step)]
    quiet = min((r for r in traj if r[2] >= 0.9 * peak_viable),
                key=lambda r: r[1], default=None)
    if quiet:
        picks.append(("quiet_viable", quiet[0]))
    low = max((r for r in traj if r[1] <= 1.0), key=lambda r: r[2],
              default=None)
    if low:
        picks.append(("low_faph_max_viable", low[0]))
    ub = _upstream_best_step(traj)
    if ub is not None:
        picks.append(("upstream_best_weights", ub))
    picks.append(("last_weights", traj[-1][0]))
    seen, out = set(), []
    for role, step in picks:
        if step not in seen:
            seen.add(step)
            out.append((role, step))
    return out, peak_step


def _fetch(url, dest):
    """Stream a URL to disk with a per-read socket timeout and progress logs.

    Plain urlretrieve has no timeout: a trickling or stalled connection can
    hold a pipeline stage for an hour with no output (backgrounds runs 5-6).
    """
    import time
    import urllib.request

    dest = Path(dest)
    started = time.time()
    written = 0
    next_report = 50 * 1024 * 1024
    with urllib.request.urlopen(url, timeout=60) as response, open(dest, "wb") as out:
        while True:
            chunk = response.read(1024 * 1024)
            if not chunk:
                break
            out.write(chunk)
            written += len(chunk)
            if written >= next_report:
                log(f"fetch {dest.name}: {written // (1024 * 1024)} MiB "
                    f"in {time.time() - started:.0f}s")
                next_report += 50 * 1024 * 1024
    log(f"fetch {dest.name}: done, {written // (1024 * 1024)} MiB "
        f"in {time.time() - started:.0f}s")
    return dest


def generate_samples(phrase, count, batch, output_dir):
    output_dir = Path(output_dir)
    output_dir.mkdir(parents=True, exist_ok=True)
    existing = sorted(output_dir.glob("*.wav"))
    if len(existing) >= count * 0.9:
        log(f"reusing {len(existing)} existing clips for {phrase!r} in {output_dir}")
        return existing
    run(
        [
            sys.executable,
            PSG / "generate_samples.py",
            phrase,
            "--max-samples",
            count,
            "--batch-size",
            batch,
            "--output-dir",
            output_dir,
        ],
        cwd=WORK,
    )
    wavs = sorted(output_dir.glob("*.wav"))
    log(f"generated {len(wavs)} clips for {phrase!r} in {output_dir}")
    if len(wavs) < count * 0.9:
        raise SystemExit(f"sample generation shortfall for {phrase!r}: {len(wavs)}/{count}")
    return wavs


def normalize_text(text):
    import re

    text = text.lower()
    text = re.sub(r"[^a-z ]", " ", text)
    return re.sub(r"\s+", " ", text).strip()


# ---------------------------------------------------------------- pronunciation
def stage_pronunciation(args):
    from faster_whisper import WhisperModel

    model = WhisperModel("base.en", device="cpu", compute_type="int8")
    report = {}
    best = None
    for spelling in SPELLING_CANDIDATES:
        out = WORK / "gen_check" / spelling.replace(" ", "_")
        wavs = generate_samples(spelling, 24, 24, out)
        exact = contains = 0
        transcripts = []
        for wav in wavs:
            segments, _ = model.transcribe(str(wav), language="en", beam_size=1)
            text = normalize_text(" ".join(s.text for s in segments))
            transcripts.append(text)
            if text == TARGET_TEXT:
                exact += 1
            if "faraday" in text and text.startswith("hey"):
                contains += 1
        rate = exact / len(wavs)
        report[spelling] = {
            "clips": len(wavs),
            "exact_match_rate": rate,
            "hey_faraday_contains_rate": contains / len(wavs),
            "sample_transcripts": transcripts[:6],
        }
        log(f"spelling {spelling!r}: exact={rate:.2f} contains={contains/len(wavs):.2f}")
        if best is None or rate > report[best]["exact_match_rate"]:
            best = spelling
    (WORK / "pronunciation_report.json").write_text(json.dumps(report, indent=2))
    if report[best]["exact_match_rate"] < 0.5:
        raise SystemExit(
            f"no spelling transcribes reliably as {TARGET_TEXT!r}; best {best!r} "
            f"at {report[best]['exact_match_rate']:.2f} - refusing to train on a "
            "mispronounced phrase"
        )
    (WORK / "spelling.txt").write_text(best)
    log(f"chosen spelling: {best!r}")


# ---------------------------------------------------------------- generate
def stage_generate(args):
    spelling = args.spelling
    if not spelling and (WORK / "spelling.txt").exists():
        spelling = (WORK / "spelling.txt").read_text().strip()
    if not spelling:
        raise SystemExit("no spelling chosen; run pronunciation first or pass --spelling")
    log(f"bulk positives with spelling {spelling!r}: {args.samples} clips")
    wavs = generate_samples(spelling, args.samples, 100, SAMPLES_DIR)
    # Deterministic held-out eval set: every 10th clip, capped at 200.
    EVAL_POS_DIR.mkdir(parents=True, exist_ok=True)
    if len(list(EVAL_POS_DIR.glob("*.wav"))) >= 200:
        log("held-out eval set already populated; skipping the move")
    else:
        held_out = wavs[9::10][:200]
        for wav in held_out:
            shutil.move(str(wav), EVAL_POS_DIR / wav.name)
        log(f"held out {len(held_out)} eval positives; {len(wavs) - len(held_out)} remain for training")

    if os.environ.get("WW_VARIANTS") == "1":
        variant_count = max(250, args.samples // 8)
        for variant in SPELLING_CANDIDATES:
            if variant == spelling:
                continue
            variant_dir = WORK / "variant_samples" / variant.replace(" ", "_")
            variant_wavs = generate_samples(variant, variant_count, 50, variant_dir)
            for wav in variant_wavs:
                shutil.move(
                    str(wav),
                    SAMPLES_DIR / f"variant_{variant.replace(' ', '_')}_{wav.name}",
                )
            log(f"alternate spelling {variant!r}: {len(variant_wavs)} training clips")
        log(f"generated {variant_count} clips for each alternate spelling")
    else:
        log("variant-spelling positives skipped (WW_VARIANTS not set)")

    total_neg = 0
    per_phrase = min(250, max(50, args.samples // 8))
    for phrase in HARD_NEGATIVE_PHRASES:
        generate_samples(phrase, per_phrase, 50, NEG_CLIPS_DIR / phrase.replace(" ", "_"))
        total_neg += per_phrase
    log(f"generated ~{total_neg} hard-negative clips across {len(HARD_NEGATIVE_PHRASES)} phrases")

    _generate_cross_voice_eval()
    _generate_piper_training_positives()
    _add_rate_perturbed_positives()
    real_split_counts = _add_real_voices()
    # Round 4 (data scale, Battles 2026-12-10): speaker-identity
    # augmentation. Sources are TRAINING-side clips only -- held-out eval
    # clips (EVAL_POS_DIR, EVAL_VOICE_DIR, REAL_EVAL_DIR) are never read
    # here, so no augmentation of an eval clip can enter training.
    pseudo_counts = _add_pseudo_speaker_positives()
    real_aug_counts = _add_real_voice_augmentation()
    # Round 8 axis, added LAST on purpose: rate-perturbed and
    # pseudo-speaker selection/RNG above must see exactly the Round 4
    # clip set, so Kokoro clips get no clip-level variants and cannot
    # shift any seeded Round 4 count. They still receive the notebook
    # augmenter (background/RIR/EQ/gain) at feature time, like every
    # other synthetic positive.
    synthetic_base = len(list(SAMPLES_DIR.glob("*.wav")))
    if synthetic_base != EXPECTED_SYNTHETIC_BASE:
        raise SystemExit(
            f"synthetic base {synthetic_base} != Round 4 "
            f"{EXPECTED_SYNTHETIC_BASE}; refusing to train a dataset "
            "that is not Round 4 + Kokoro")
    kokoro_counts = _add_kokoro_positives()
    report = {
        "round": 8,
        "axis": "Kokoro synthetic positives only (Round 4 base exactly; "
                "no Round 5 speed variants, no Round 6 Battles "
                "varied-delivery takes, no Round 7 Nathaniel clips)",
        "hard_negative_phrases": HARD_NEGATIVE_PHRASES,
        "pseudo_speaker_variants": pseudo_counts,
        "real_voice_augmented_variants": real_aug_counts,
        "real_voice_split": real_split_counts,
        "synthetic_base_clips": synthetic_base,
        "kokoro_positives": kokoro_counts,
        "training_positive_clips_total": len(list(SAMPLES_DIR.glob("*.wav"))),
        "real_training_clips_total": len(list(REAL_TRAIN_DIR.glob("*.wav")))
        if REAL_TRAIN_DIR.exists() else 0,
        "eval_counts": {
            "clean": len(list(EVAL_POS_DIR.glob("*.wav"))),
            "cross_voice": len(list(EVAL_VOICE_DIR.glob("*.wav"))),
            "real": len(list(REAL_EVAL_DIR.rglob("*.wav"))),
        },
    }
    expected_total = EXPECTED_SYNTHETIC_BASE + EXPECTED_KOKORO_CLIPS
    if report["training_positive_clips_total"] != expected_total:
        raise SystemExit(
            f"training positives {report['training_positive_clips_total']} "
            f"!= {EXPECTED_SYNTHETIC_BASE} + {EXPECTED_KOKORO_CLIPS}")
    if report["real_training_clips_total"] != EXPECTED_REAL_TRAIN:
        raise SystemExit(
            f"real training clips {report['real_training_clips_total']} "
            f"!= Round 4 {EXPECTED_REAL_TRAIN}")
    if report["eval_counts"] != EXPECTED_EVAL:
        raise SystemExit(
            f"eval counts {report['eval_counts']} != {EXPECTED_EVAL}")
    OUT_DIR.mkdir(parents=True, exist_ok=True)
    (OUT_DIR / "round8_data_report.json").write_text(json.dumps(report, indent=2))
    log(f"round8 data report: {json.dumps(report)}")


def _add_real_voices():
    """Mix in real recorded 'hey faraday' clips (Battles + Andrea only).

    Deterministic per-speaker split, identical to Round 4: clips sorted
    by take number, every 4th clip (index % 4 == 3) is held out for
    evaluation and never trained on; the rest are copied flat into
    REAL_TRAIN_DIR with a speaker prefix. Held-out clips land in
    REAL_EVAL_DIR/<speaker>/ -- the legacy real17 set.

    Round 8 exclusions (the branch now carries later rounds' clips):
    Nathaniel's clips (Round 7 axis, a measured regression) are
    excluded entirely -- neither trained on nor evaluated -- and so
    are Battles take>=41 (Round 6 varied-delivery axis, already
    removed from the branch in the Round 7 commit; guarded anyway).
    Any other unexpected speaker directory fails loudly rather than
    silently entering training. Returns per-group split counts.
    """
    import re

    if not REAL_SRC.exists():
        raise SystemExit(f"real voices: {REAL_SRC} not found "
                         "(Round 8 requires the Round 4 real clips)")
    REAL_TRAIN_DIR.mkdir(parents=True, exist_ok=True)
    total_train = total_eval = 0
    split_counts = {}
    for speaker_dir in sorted(REAL_SRC.iterdir()):
        if not speaker_dir.is_dir():
            continue
        speaker = speaker_dir.name

        def take_key(p):
            m = re.search(r"take(\d+)", p.name)
            return int(m.group(1)) if m else 0

        wavs = sorted(speaker_dir.glob("*.wav"), key=take_key)
        if speaker == "nathaniel":
            log(f"real voices[nathaniel]: EXCLUDING all {len(wavs)} "
                "Round 7 clips from training and eval")
            split_counts["nathaniel_excluded_round7"] = len(wavs)
            continue
        if speaker not in ("andrea", "battles"):
            raise SystemExit(
                f"real voices: unexpected speaker dir {speaker!r} under "
                f"{REAL_SRC}; Round 8 dataset is Round 4 + Kokoro only")
        if speaker == "battles":
            excluded = [w for w in wavs if take_key(w) >= 41]
            if excluded:
                log(f"real voices[battles]: EXCLUDING {len(excluded)} "
                    "Round 6 varied-delivery takes (take>=41) from "
                    "training and eval")
                split_counts["battles_excluded_round6"] = len(excluded)
                wavs = [w for w in wavs if take_key(w) < 41]
        eval_dir = REAL_EVAL_DIR / speaker
        eval_dir.mkdir(parents=True, exist_ok=True)
        n_train = n_eval = 0
        for i, wav in enumerate(wavs):
            if i % 4 == 3:
                shutil.copy(str(wav), eval_dir / wav.name)
                n_eval += 1
            else:
                shutil.copy(str(wav), REAL_TRAIN_DIR / f"{speaker}_{wav.name}")
                n_train += 1
        log(f"real voices[{speaker}]: {n_train} train, {n_eval} held out "
            f"(of {len(wavs)})")
        split_counts[speaker] = {"train": n_train, "held_out": n_eval,
                                 "total": len(wavs)}
        total_train += n_train
        total_eval += n_eval
    log(f"real voices: {total_train} training clips, {total_eval} held out")
    if total_train == 0:
        raise SystemExit("real voices: no training clips found")
    if (total_train, total_eval) != (56, 17):
        raise SystemExit(
            f"real voices: split {total_train} train / {total_eval} held "
            "out != Round 4 56 / 17")
    return split_counts


def _manifest_clip_names(manifest):
    """Best-effort clip filename set from a generation manifest.

    Accepts a list of entries or a dict with a clips/accepted/files
    list; entries may be strings or dicts with a file/filename/path/
    name field. Entries carrying a ``selected`` flag (Round 8 Kokoro
    manifest: 5,856 generated, 4,480 selected, non-selected have
    file=None) count only when selected is true. Returns None when
    the shape is unrecognized (the pack step verifies the manifest
    before commit; here the exact clip count assertion is the hard
    gate).
    """
    entries = manifest
    if isinstance(manifest, dict):
        for key in ("clips", "accepted", "files", "positives"):
            if isinstance(manifest.get(key), list):
                entries = manifest[key]
                break
        else:
            return None
    if not isinstance(entries, list):
        return None
    names = set()
    for entry in entries:
        if isinstance(entry, str):
            names.add(Path(entry).name)
        elif isinstance(entry, dict):
            if "selected" in entry and not entry["selected"]:
                continue
            for key in ("file", "filename", "path", "name", "wav"):
                if isinstance(entry.get(key), str):
                    names.add(Path(entry[key]).name)
                    break
            else:
                return None
        else:
            return None
    return names or None


def _add_kokoro_positives():
    """Round 8 axis: fold pre-generated Kokoro positives into SAMPLES_DIR.

    Source is KOKORO_SRC: FLAC-in-tar.gz shards
    (kokoro-positives-*.tar.gz, lossless -- decoded PCM is bit-exact
    vs the generated WAVs) plus manifest.json, as committed to the
    branch. Loose .wav/.flac files in the same directory are also
    accepted (local fixture testing). Every clip must be 16 kHz mono;
    clips land in SAMPLES_DIR as kokoro_<stem>.wav, i.e. in the
    synthetic feature set at sampling weight pos_weight (3.0), never
    in the real set (weight 10). No clip is copied to any eval
    directory. Fails loudly on any count/format/manifest mismatch.
    """
    import hashlib
    import io
    import tarfile

    import numpy as np
    import scipy.io.wavfile
    import soundfile as sf

    if not KOKORO_SRC.exists():
        raise SystemExit(f"kokoro positives: {KOKORO_SRC} not found "
                         "(Round 8 axis missing)")
    # Collect (name, bytes) for every clip, from shards or loose files.
    clips = {}
    shards = sorted(KOKORO_SRC.glob("kokoro-positives-*.tar.gz"))
    for shard in shards:
        with tarfile.open(shard, "r:gz") as tar:
            for member in tar.getmembers():
                if not member.isfile():
                    continue
                name = Path(member.name).name
                if Path(name).suffix.lower() not in (".flac", ".wav"):
                    raise SystemExit(
                        f"kokoro positives: unexpected file {member.name} "
                        f"in {shard.name}")
                if name in clips:
                    raise SystemExit(
                        f"kokoro positives: duplicate clip {name}")
                clips[name] = tar.extractfile(member).read()
    for loose in sorted(KOKORO_SRC.glob("*.wav")) + sorted(
            KOKORO_SRC.glob("*.flac")):
        if loose.name in clips:
            raise SystemExit(f"kokoro positives: duplicate clip {loose.name}")
        clips[loose.name] = loose.read_bytes()
    if len(clips) != EXPECTED_KOKORO_CLIPS:
        raise SystemExit(
            f"kokoro positives: {len(clips)} clips in {KOKORO_SRC} != "
            f"expected {EXPECTED_KOKORO_CLIPS}")
    manifest_path = KOKORO_SRC / "manifest.json"
    manifest_sha = None
    if manifest_path.exists():
        raw = manifest_path.read_bytes()
        manifest_sha = hashlib.sha256(raw).hexdigest()
        names = _manifest_clip_names(json.loads(raw))
        # Manifest names the generated .wav files; shards carry .flac.
        expected_names = {Path(n).stem for n in clips}
        if names is None:
            log("kokoro positives: manifest shape unrecognized; "
                "count assertion only (pack step must verify manifest)")
        elif {Path(n).stem for n in names} != expected_names:
            raise SystemExit(
                "kokoro positives: manifest clip set != shard clip set "
                f"({len(names)} manifest vs {len(clips)} clips)")
    else:
        log("kokoro positives: WARNING no manifest.json in source dir")
    SAMPLES_DIR.mkdir(parents=True, exist_ok=True)
    durations = []
    for name in sorted(clips):
        data, rate = sf.read(io.BytesIO(clips[name]), dtype="int16",
                             always_2d=True)
        if rate != 16000 or data.shape[1] != 1:
            raise SystemExit(
                f"kokoro positives: {name} is {rate} Hz / "
                f"{data.shape[1]}ch, expected 16000 Hz mono")
        durations.append(len(data) / rate)
        if not 0.25 <= durations[-1] <= 3.2:
            raise SystemExit(
                f"kokoro positives: {name} duration "
                f"{durations[-1]:.2f}s outside 0.25-3.2s")
        dest = SAMPLES_DIR / f"kokoro_{Path(name).stem}.wav"
        if dest.exists():
            raise SystemExit(f"kokoro positives: {dest.name} already in "
                             "SAMPLES_DIR (stale work dir?)")
        scipy.io.wavfile.write(str(dest), rate, data[:, 0])
    # Honest-split guard: no Kokoro clip in any eval directory.
    for eval_dir in (EVAL_POS_DIR, EVAL_VOICE_DIR, REAL_EVAL_DIR):
        leaked = [p.name for p in eval_dir.rglob("kokoro_*.wav")] \
            if eval_dir.exists() else []
        if leaked:
            raise SystemExit(
                f"kokoro positives: {len(leaked)} Kokoro clips leaked "
                f"into eval dir {eval_dir}")
    counts = {
        "clips": len(clips),
        "shards": [s.name for s in shards],
        "manifest_sha256": manifest_sha,
        "duration_s_mean": float(np.mean(durations)),
        "duration_s_min": float(np.min(durations)),
        "duration_s_max": float(np.max(durations)),
    }
    log(f"kokoro positives: {counts}")
    return counts


def _add_rate_perturbed_positives():
    """Add deterministic speed/pitch variants of a subset of training clips."""
    import numpy as np
    import scipy.io.wavfile
    import soundfile as sf
    from scipy.signal import resample_poly

    rng = np.random.default_rng(20261203)
    factors = {"0.65": (13, 20), "0.75": (3, 4), "0.85": (17, 20), "1.2": (6, 5)}
    counts = {factor: 0 for factor in factors}
    # Snapshot before writing so generated rate_ files are never perturbed again.
    sources = sorted(SAMPLES_DIR.glob("*.wav"))
    added = 0
    for source in sources:
        if source.name.startswith("rate_"):
            continue
        draw = rng.random()
        if draw < 0.30:
            factor = str(rng.choice(("0.65", "0.75", "0.85")))
        elif draw < 0.42:
            factor = "1.2"
        else:
            continue

        try:
            data, sample_rate = sf.read(str(source), dtype="float32", always_2d=False)
            if data.ndim > 1:
                data = data.mean(axis=1)
            up, down = factors[factor]
            changed = resample_poly(data, up, down)
            changed = np.clip(changed, -1.0, 1.0)
            output = (changed * 32767).astype(np.int16)
            destination = SAMPLES_DIR / f"rate_{factor}_{source.name}"
            scipy.io.wavfile.write(str(destination), sample_rate, output)
            counts[factor] += 1
            added += 1
        except Exception as exc:
            log(f"rate perturbation failed for {source.name}: {exc!r}; skipped")

    per_factor = ", ".join(f"{factor}x={counts[factor]}" for factor in factors)
    log(f"rate-perturbed positives: added {added} ({per_factor})")


# ------------------------------------------------- round 4: identity augmentation
# Battles suggested altering voices ~1%; that is far below one semitone
# (~6% pitch) and would be invisible to mel features. Meaningful speaker
# identity change needs semitone-scale pitch/formant movement, so the
# transforms below use +/-2..5 semitones. Condition robustness (background
# noise at -5..10 dB SNR, RIR reverb, EQ, gain) is already applied by the
# notebook augmenter at feature-generation time (_notebook_augmenter), so
# clip-level augmentation here targets IDENTITY only: pitch shift
# (phase vocoder, duration preserved), resample shift (pitch + formants +
# tempo together, vocal-tract-length style), and spectral-tilt EQ.

def _pv_pitch_shift(data, semitones):
    """Phase-vocoder pitch shift, duration preserved (numpy only)."""
    import numpy as np

    n_fft, hop = 1024, 256
    win = np.hanning(n_fft)
    x = np.pad(data.astype(np.float64), n_fft // 2, mode="reflect")
    frames = [np.fft.rfft(x[s:s + n_fft] * win)
              for s in range(0, len(x) - n_fft + 1, hop)]
    D = np.array(frames).T  # freq x time
    r = 2.0 ** (semitones / 12.0)
    # Time-stretch by r (pitch preserved), then resample back: pitch x r.
    n_freq, n_time = D.shape
    steps = np.arange(0, n_time, 1.0 / r)
    out = np.zeros((n_freq, len(steps)), dtype=complex)
    expected = 2 * np.pi * hop * np.arange(n_freq) / n_fft
    phase_acc = np.angle(D[:, 0])
    prev_phase = np.angle(D[:, 0])
    for i, step in enumerate(steps):
        idx = int(np.floor(step))
        frac = step - idx
        idx2 = min(idx + 1, n_time - 1)
        mag = (1 - frac) * np.abs(D[:, idx]) + frac * np.abs(D[:, idx2])
        delta = np.angle(D[:, idx]) - prev_phase - expected
        delta -= 2 * np.pi * np.round(delta / (2 * np.pi))
        if i > 0:
            phase_acc = phase_acc + (expected + delta) * (steps[i] - steps[i - 1])
        prev_phase = np.angle(D[:, idx])
        out[:, i] = mag * np.exp(1j * phase_acc)
    frames_y = np.fft.irfft(out, axis=0).T
    y = np.zeros(n_fft + hop * (frames_y.shape[0] - 1))
    norm = np.zeros_like(y)
    for i, frame in enumerate(frames_y):
        s = i * hop
        y[s:s + n_fft] += frame * win
        norm[s:s + n_fft] += win ** 2
    nz = norm > 1e-8
    y[nz] /= norm[nz]
    y = y[n_fft // 2:]
    idx = np.clip(np.arange(len(data)) * r, 0, len(y) - 1)
    lo = np.floor(idx).astype(int)
    hi = np.minimum(lo + 1, len(y) - 1)
    frac = idx - lo
    return ((1 - frac) * y[lo] + frac * y[hi]).astype(np.float32)


def _eq_tilt(data, sample_rate, tilt_db):
    """Spectral tilt: +/- tilt_db from low to high frequencies (FFT)."""
    import numpy as np

    spec = np.fft.rfft(data)
    freqs = np.fft.rfftfreq(len(data), 1.0 / sample_rate)
    # Log-frequency ramp anchored at 1 kHz, clamped to +/- tilt_db.
    ramp = np.clip(np.log2(np.maximum(freqs, 20.0) / 1000.0), -1.0, 1.0)
    gain = 10 ** ((tilt_db * ramp) / 20.0)
    return np.fft.irfft(spec * gain, n=len(data)).astype(np.float32)


def _identity_variant(data, sample_rate, kind, rng):
    """One pseudo-speaker transform; RMS renormalized to the source."""
    import numpy as np
    from scipy.signal import resample_poly
    from fractions import Fraction

    src_rms = float(np.sqrt((data ** 2).mean())) or 1.0
    if kind == "pitch":
        st = float(rng.choice([-5, -4, -3, -2, 2, 3, 4, 5]))
        out = _pv_pitch_shift(data, st)
        tag = f"pitch{st:+.0f}"
    elif kind == "formant":
        factor = float(rng.choice([0.84, 0.89, 1.12, 1.19]))
        frac = Fraction(factor).limit_denominator(50)
        out = resample_poly(data, frac.denominator, frac.numerator).astype(np.float32)
        tag = f"formant{factor}"
    elif kind == "pitch_eq":
        st = float(rng.choice([-4, -3, 3, 4]))
        tilt = float(rng.choice([-6.0, 6.0]))
        out = _eq_tilt(_pv_pitch_shift(data, st), sample_rate, tilt)
        tag = f"pitch{st:+.0f}eq{tilt:+.0f}"
    else:
        raise ValueError(kind)
    out_rms = float(np.sqrt((out ** 2).mean())) or 1.0
    out = out * (src_rms / out_rms)
    peak = float(np.abs(out).max())
    if peak > 0.99:
        out = out * (0.99 / peak)
    return np.clip(out, -1.0, 1.0), tag


def _add_pseudo_speaker_positives(target_variants=7000):
    """Pseudo-speaker variants of training-side synthetic positives.

    Every Piper training clip gets one variant (identity diversity where
    speaker count is smallest); the rest of the budget is drawn
    deterministically from piper-sample-generator clips. rate_/variant_/
    pseudo_ clips are never sources. Held-out eval clips live in other
    directories and are never touched.
    """
    import numpy as np
    import scipy.io.wavfile
    import soundfile as sf

    rng = np.random.default_rng(20261210)
    sources = [p for p in sorted(SAMPLES_DIR.glob("*.wav"))
               if not p.name.startswith(("rate_", "variant_", "pseudo_"))]
    piper_src = [p for p in sources if p.name.startswith("piper_")]
    psg_src = [p for p in sources if not p.name.startswith("piper_")]
    rng.shuffle(psg_src)
    chosen = piper_src + psg_src[:max(0, target_variants - len(piper_src))]
    counts = {"pitch": 0, "formant": 0, "pitch_eq": 0,
              "from_piper": 0, "from_psg": 0, "failed": 0}
    for source in chosen:
        draw = rng.random()
        kind = "pitch" if draw < 0.5 else ("formant" if draw < 0.8 else "pitch_eq")
        try:
            data, sample_rate = sf.read(str(source), dtype="float32",
                                        always_2d=False)
            if data.ndim > 1:
                data = data.mean(axis=1)
            out, tag = _identity_variant(data, sample_rate, kind, rng)
            dest = SAMPLES_DIR / f"pseudo_{tag}_{source.name}"
            scipy.io.wavfile.write(
                str(dest), sample_rate,
                (out * 32767).astype(np.int16))
            counts[kind] += 1
            counts["from_piper" if source.name.startswith("piper_")
                   else "from_psg"] += 1
        except Exception as exc:
            counts["failed"] += 1
            log(f"pseudo-speaker variant failed for {source.name}: {exc!r}")
    log(f"pseudo-speaker positives: {counts}")
    if counts["pitch"] + counts["formant"] + counts["pitch_eq"] < 1000:
        raise SystemExit("pseudo-speaker augmentation produced too few clips")
    return counts


def _add_real_voice_augmentation():
    """Identity variants of the real TRAINING clips only (never held-out).

    Six variants per clip: pitch -3/-1.5/+1.5/+3 semitones and formant
    resample x0.90/x1.10. With only 2 real speakers, this widens each
    voice into a small family; cross-voice eval remains the honest
    generalization metric (real held-out is same-speaker).
    """
    import numpy as np
    import scipy.io.wavfile
    import soundfile as sf

    if not REAL_TRAIN_DIR.exists():
        return {"skipped": "no real training dir"}
    rng = np.random.default_rng(20261211)
    sources = [p for p in sorted(REAL_TRAIN_DIR.glob("*.wav"))
               if not p.name.startswith("realaug_")]
    counts = {"pitch": 0, "formant": 0, "failed": 0, "sources": len(sources)}
    for source in sources:
        try:
            data, sample_rate = sf.read(str(source), dtype="float32",
                                        always_2d=False)
            if data.ndim > 1:
                data = data.mean(axis=1)
        except Exception as exc:
            counts["failed"] += 1
            log(f"real augmentation read failed for {source.name}: {exc!r}")
            continue
        variants = []
        for st in (-3.0, -1.5, 1.5, 3.0):
            variants.append(("pitch", _pv_pitch_shift(data, st),
                             f"pitch{st:+.1f}"))
        from fractions import Fraction
        from scipy.signal import resample_poly
        for factor in (0.90, 1.10):
            frac = Fraction(factor).limit_denominator(50)
            variants.append(("formant",
                             resample_poly(data, frac.denominator,
                                           frac.numerator).astype(np.float32),
                             f"formant{factor}"))
        src_rms = float(np.sqrt((data ** 2).mean())) or 1.0
        for kind, out, tag in variants:
            out_rms = float(np.sqrt((out ** 2).mean())) or 1.0
            out = out * (src_rms / out_rms)
            peak = float(np.abs(out).max())
            if peak > 0.99:
                out = out * (0.99 / peak)
            dest = REAL_TRAIN_DIR / f"realaug_{tag}_{source.name}"
            scipy.io.wavfile.write(
                str(dest), sample_rate,
                (np.clip(out, -1, 1) * 32767).astype(np.int16))
            counts[kind] += 1
    log(f"real-voice augmented positives: {counts}")
    return counts


def _generate_piper_training_positives():
    """Add diverse piper-tts positives from voices excluded from evaluation."""
    import urllib.request

    single_speaker_voices = [
        "en_US-arctic-medium",
        "en_US-bryce-medium",
        "en_US-danny-low",
        "en_US-hfc_female-medium",
        "en_US-hfc_male-medium",
        "en_US-joe-medium",
        "en_US-john-medium",
        "en_US-kathleen-low",
        "en_US-kristin-medium",
        "en_US-kusal-medium",
        "en_US-l2arctic-medium",
        "en_US-lessac-high",
        "en_US-lessac-medium",
        "en_US-ljspeech-high",
        "en_US-ljspeech-medium",
        "en_US-norman-medium",
        "en_US-patrick-medium",
        "en_US-reza_ibrahim-medium",
        "en_US-sam-medium",
        "en_GB-alba-medium",
        "en_GB-aru-medium",
        "en_GB-cori-high",
        "en_GB-cori-medium",
        "en_GB-jenny_dioco-medium",
        "en_GB-northern_english_male-medium",
        "en_GB-southern_english_female-low",
        "en_GB-southern_english_male-medium",
    ]
    # Round 4 (data scale): expand REAL speaker identities from the
    # multi-speaker Piper voices. en_US-libritts-high has 904 speakers and
    # en_GB-vctk-medium 109 (verified from their .onnx.json num_speakers);
    # rounds <=3c used only ids 0-15 of each. en_US-vctk-medium does not
    # exist upstream (404 -- it silently failed every prior round) and is
    # replaced by en_GB-semaine-medium (4 speakers). Eval voices
    # (amy/ryan/alan) remain excluded from training.
    multi_speaker_voices = [
        "en_US-libritts-high",
        "en_GB-vctk-medium",
        "en_GB-semaine-medium",
    ]
    multi_speaker_ids = {
        "en_US-libritts-high": [i * 14 for i in range(64)],   # 64 of 904
        "en_GB-vctk-medium": [i * 2 for i in range(48)],      # 48 of 109
        "en_GB-semaine-medium": [0, 1, 2, 3],
    }
    voice_dir = WORK / "piper_voices"
    voice_dir.mkdir(parents=True, exist_ok=True)
    SAMPLES_DIR.mkdir(parents=True, exist_ok=True)
    succeeded = 0
    total_clips = 0

    for name in single_speaker_voices + multi_speaker_voices:
        expected = (len(multi_speaker_ids[name]) * 4
                    if name in multi_speaker_voices else 48)
        if len(list(SAMPLES_DIR.glob(f"piper_{name}_*.wav"))) >= expected:
            succeeded += 1
            total_clips += expected
            log(f"piper training voice {name}: reusing existing clips")
            continue
        locale, speaker_quality = name.split("-", 1)
        speaker, quality = speaker_quality.rsplit("-", 1)
        base = (
            "https://huggingface.co/rhasspy/piper-voices/resolve/main/en/"
            f"{locale}/{speaker}/{quality}/{name}"
        )
        onnx = voice_dir / f"{name}.onnx"
        json_path = Path(str(onnx) + ".json")
        outputs = []
        try:
            if not onnx.exists():
                urllib.request.urlretrieve(base + ".onnx", onnx)
            if not json_path.exists():
                urllib.request.urlretrieve(base + ".onnx.json", json_path)

            if name in multi_speaker_voices:
                render_jobs = (
                    (speaker_id, scale, i)
                    for speaker_id in multi_speaker_ids[name]
                    for scale in ("0.95", "1.05")
                    for i in range(2)
                )
            else:
                render_jobs = (
                    (None, scale, i)
                    for scale in ("0.9", "1.0", "1.1")
                    for i in range(16)
                )

            for speaker_id, scale, i in render_jobs:
                suffix = f"_{speaker_id}" if speaker_id is not None else ""
                out = SAMPLES_DIR / f"piper_{name}{suffix}_{scale}_{i}.wav"
                command = [
                    sys.executable, "-m", "piper", "--model", str(onnx),
                    "--length-scale", scale,
                ]
                if speaker_id is not None:
                    command.extend(["--speaker", str(speaker_id)])
                command.extend(["--output_file", str(out)])
                outputs.append(out)
                subprocess.run(
                    command, input="Hey Faraday.", text=True, cwd=WORK, check=True
                )
            succeeded += 1
            total_clips += len(outputs)
            log(f"piper training voice {name}: {len(outputs)} clips")
        except Exception as exc:
            for out in outputs:
                out.unlink(missing_ok=True)
            log(f"piper training voice {name} failed and was skipped: {exc!r}")

    log(f"piper training positives: {succeeded} voices, {total_clips} clips")
    if succeeded < 15:
        raise SystemExit(f"only {succeeded} Piper training voices succeeded; need at least 15")


def _generate_cross_voice_eval():
    """Eval-only positives from piper-tts voices never used in training."""
    import urllib.request

    voices = {
        "en_US-amy-medium": "https://huggingface.co/rhasspy/piper-voices/resolve/main/en/en_US/amy/medium/en_US-amy-medium",
        "en_US-ryan-high": "https://huggingface.co/rhasspy/piper-voices/resolve/main/en/en_US/ryan/high/en_US-ryan-high",
        "en_GB-alan-medium": "https://huggingface.co/rhasspy/piper-voices/resolve/main/en/en_GB/alan/medium/en_GB-alan-medium",
    }
    EVAL_VOICE_DIR.mkdir(parents=True, exist_ok=True)
    voice_dir = WORK / "piper_voices"
    voice_dir.mkdir(parents=True, exist_ok=True)
    count = 0
    for name, base in voices.items():
        onnx = voice_dir / f"{name}.onnx"
        if not onnx.exists():
            urllib.request.urlretrieve(base + ".onnx", onnx)
            urllib.request.urlretrieve(base + ".onnx.json", str(onnx) + ".json")
        for scale in ("0.9", "1.0", "1.1"):
            for i in range(12):
                out = EVAL_VOICE_DIR / f"{name}_{scale}_{i}.wav"
                # piper reads text from stdin
                subprocess.run(
                    [sys.executable, "-m", "piper", "--model", str(onnx),
                     "--length-scale", scale, "--output_file", str(out)],
                    input="Hey Faraday.", text=True, cwd=WORK, check=True,
                )
                count += 1
    log(f"generated {count} cross-voice eval positives")


# ---------------------------------------------------------------- backgrounds
def stage_backgrounds(args):
    import numpy as np
    import scipy.io.wavfile

    WORK.mkdir(parents=True, exist_ok=True)

    def write_wav(path, rate, array):
        scipy.io.wavfile.write(str(path), rate, (np.clip(array, -1, 1) * 32767).astype(np.int16))

    # MIT environmental impulse responses (streamed, capped).
    rir_dir = WORK / "mit_rirs"
    if not rir_dir.exists():
        import datasets

        rir_dir.mkdir(parents=True)
        ds = datasets.load_dataset(
            "davidscripka/MIT_environmental_impulse_responses", split="train", streaming=True
        )
        n = 0
        for row in ds:
            if n >= 600:
                break
            name = row["audio"]["path"].split("/")[-1]
            write_wav(rir_dir / name, 16000, row["audio"]["array"])
            n += 1
        log(f"MIT RIRs saved: {n}")

    # AudioSet balanced train, from the parquet-converted HF repo (the
    # notebook-era bal_train09.tar no longer exists upstream). The datasets
    # streaming reader over this repo is pathologically slow (run 5 sat in
    # this stage over an hour) and single sequential shard downloads were
    # no better (run 6), so fetch the auto-parquet shards with three
    # parallel workers and decode each shard's clips as it lands. One pass
    # fills the training background pool (first 3000 clips claimed) and a
    # disjoint held-out pool for the false-accept stream (next 1500).
    audioset_dir = WORK / "audioset_16k"
    audioset_eval_dir = WORK / "audioset_eval_16k"
    if not audioset_dir.exists():
        import io
        import json as _json
        import threading
        import urllib.request
        from concurrent.futures import ThreadPoolExecutor

        import pyarrow.parquet as pq
        import soundfile as sf

        audioset_dir.mkdir(parents=True)
        audioset_eval_dir.mkdir(parents=True)
        with urllib.request.urlopen(
            "https://huggingface.co/api/datasets/agkphysics/AudioSet/parquet",
            timeout=120,
        ) as response:
            shard_urls = _json.loads(response.read())["balanced"]["train"]
        counters = {"train": 0, "eval": 0}
        lock = threading.Lock()

        def claim_slot():
            with lock:
                if counters["train"] < 3000:
                    counters["train"] += 1
                    return audioset_dir, counters["train"] - 1
                if counters["eval"] < 1500:
                    counters["eval"] += 1
                    return audioset_eval_dir, counters["eval"] - 1
                return None, None

        def process_shard(index_url):
            index, shard_url = index_url
            if counters["train"] >= 3000 and counters["eval"] >= 1500:
                return
            shard = WORK / f"audioset_shard_{index}.parquet"
            if shard.exists():
                try:
                    import pyarrow.parquet as _pq

                    _pq.read_metadata(shard)
                    log(f"AudioSet shard {index}: reusing validated download")
                except Exception:
                    shard.unlink()
                    _fetch(shard_url, shard)
            else:
                _fetch(shard_url, shard)
            table = pq.read_table(shard, columns=["audio"])
            shard.unlink()
            saved = 0
            for audio in table.column("audio").to_pylist():
                raw = audio.get("bytes") if isinstance(audio, dict) else None
                if not raw:
                    continue
                try:
                    data, rate = sf.read(io.BytesIO(raw), dtype="float32", always_2d=False)
                except Exception:
                    continue
                if data.ndim > 1:
                    data = data.mean(axis=1)
                data = _resample(data, rate, 16000)
                data = data[: 30 * 16000]
                dest_dir, slot = claim_slot()
                if dest_dir is None:
                    break
                write_wav(dest_dir / f"as_{slot:05d}.wav", 16000, data)
                saved += 1
            log(f"AudioSet shard {index}: {saved} clips "
                f"(pools: {counters['train']} train, {counters['eval']} eval)")

        for index_url in enumerate(shard_urls):
            if counters["train"] >= 3000 and counters["eval"] >= 1500:
                break
            process_shard(index_url)
        log(f"AudioSet 16k clips saved: {counters['train']} train pool, "
            f"{counters['eval']} eval pool")

    # Free Music Archive xsmall, capped conversion, 15 s per track.
    fma_dir = WORK / "fma_16k"
    if not fma_dir.exists():
        import urllib.request
        import zipfile
        import soundfile as sf

        raw = WORK / "fma"
        raw.mkdir(exist_ok=True)
        zip_path = raw / "fma_xs.zip"
        if not zip_path.exists():
            _fetch(
                "https://huggingface.co/datasets/mchl914/fma_xsmall/resolve/main/fma_xs.zip",
                zip_path,
            )
        with zipfile.ZipFile(zip_path) as zf:
            zf.extractall(raw)
        fma_dir.mkdir()
        mp3s = sorted(raw.glob("fma_small/**/*.mp3"))
        n = 0
        for mp3 in mp3s:
            if n >= 2500:
                break
            try:
                data, rate = sf.read(str(mp3), dtype="float32", always_2d=False)
            except Exception:
                continue
            if data.ndim > 1:
                data = data.mean(axis=1)
            data = _resample(data, rate, 16000)[: 15 * 16000]
            write_wav(fma_dir / (mp3.stem + ".wav"), 16000, data)
            n += 1
        log(f"FMA 16k clips saved: {n} (of {len(mp3s)} tracks)")

    # LibriSpeech test-clean: evaluation-only negative speech (never trained on).
    libri_dir = WORK / "neg_eval"
    if not (libri_dir / "LibriSpeech" / "test-clean").exists():
        import tarfile
        import urllib.request

        libri_dir.mkdir(parents=True, exist_ok=True)
        tar_path = libri_dir / "test-clean.tar.gz"
        if not tar_path.exists():
            _fetch("https://www.openslr.org/resources/12/test-clean.tar.gz", tar_path)
        with tarfile.open(tar_path) as tar:
            tar.extractall(libri_dir)
        log("LibriSpeech test-clean extracted for the negative eval stream")
    _disk_report()


def _resample(data, src_rate, dst_rate):
    if src_rate == dst_rate:
        return data
    from scipy.signal import resample_poly
    from math import gcd

    g = gcd(src_rate, dst_rate)
    return resample_poly(data, dst_rate // g, src_rate // g).astype("float32")


def _disk_report():
    total, used, free = shutil.disk_usage(WORK)
    log(f"disk: {free / 2**30:.1f} GiB free of {total / 2**30:.1f} GiB")


# ---------------------------------------------------------------- features
def _notebook_augmenter():
    from microwakeword.audio.augmentation import Augmentation

    return Augmentation(
        augmentation_duration_s=3.2,
        augmentation_probabilities={
            "SevenBandParametricEQ": 0.1,
            "TanhDistortion": 0.1,
            "PitchShift": 0.1,
            "BandStopFilter": 0.1,
            "AddColorNoise": 0.1,
            "AddBackgroundNoise": 0.75,
            "Gain": 1.0,
            "RIR": 0.5,
        },
        impulse_paths=[str(WORK / "mit_rirs")],
        background_paths=[str(WORK / "fma_16k"), str(WORK / "audioset_16k")],
        background_min_snr_db=-5,
        background_max_snr_db=10,
        min_jitter_s=0.195,
        max_jitter_s=0.205,
    )


def _make_feature_set(clips_dir, out_dir, augmenter):
    import os

    from mmap_ninja.ragged import RaggedMmap
    from microwakeword.audio.clips import Clips
    from microwakeword.audio.spectrograms import SpectrogramGeneration

    clips = Clips(
        input_directory=str(clips_dir),
        file_pattern="*.wav",
        max_clip_duration_s=None,
        remove_silence=False,
        random_split_seed=10,
        split_count=0.1,
    )
    out_dir = Path(out_dir)
    for split, split_name, repetition, slide in (
        ("training", "train", 2, 10),
        ("validation", "validation", 1, 10),
        ("testing", "test", 1, 1),
    ):
        split_dir = out_dir / split
        split_dir.mkdir(parents=True, exist_ok=True)
        spectrograms = SpectrogramGeneration(
            clips=clips, augmenter=augmenter, slide_frames=slide, step_ms=10
        )
        RaggedMmap.from_generator(
            out_dir=os.path.join(split_dir, "wakeword_mmap"),
            sample_generator=spectrograms.spectrogram_generator(
                split=split_name, repeat=repetition
            ),
            batch_size=100,
            verbose=True,
        )
        log(f"feature set {out_dir.name}/{split} written")


def stage_features(args):
    import urllib.request
    import zipfile

    augmenter = _notebook_augmenter()
    _make_feature_set(SAMPLES_DIR, WORK / "generated_augmented_features", augmenter)

    # Hard negatives: one Clips over all confusable-phrase clips.
    flat_neg = WORK / "generated_negatives_flat"
    if not flat_neg.exists():
        flat_neg.mkdir(parents=True)
        for wav in sorted(NEG_CLIPS_DIR.rglob("*.wav")):
            shutil.copy(str(wav), flat_neg / f"{wav.parent.name}_{wav.name}")
    _make_feature_set(flat_neg, WORK / "generated_negative_features", augmenter)

    # Committed false-accept clips mined from eval-disjoint held-out speech.
    mined_negatives = Path(__file__).resolve().parent / "mined-negatives"
    if mined_negatives.exists() and any(mined_negatives.glob("*.wav")):
        _make_feature_set(mined_negatives, WORK / "mined_negative_features", augmenter)
        (WORK / "mined_negatives_included.txt").write_text("yes")
        log("mined negative set included")
    else:
        (WORK / "mined_negatives_included.txt").write_text("no")
        log("mined negative set SKIPPED: no committed WAV clips found")

    # Round 3: real recorded positives as their own feature set (same
    # notebook augmenter), so stage_train can weight them like the
    # mined-negative set is weighted.
    if REAL_TRAIN_DIR.exists() and any(REAL_TRAIN_DIR.glob("*.wav")):
        _make_feature_set(REAL_TRAIN_DIR, WORK / "real_positive_features", augmenter)
        (WORK / "real_positives_included.txt").write_text("yes")
        log("real positive set included")
    else:
        (WORK / "real_positives_included.txt").write_text("no")
        log("real positive set SKIPPED: no real training clips found")

    # Pre-generated negative spectrogram sets (upstream HF dataset).
    neg_root = WORK / "negative_datasets"
    if not neg_root.exists():
        neg_root.mkdir(parents=True)
        base = "https://huggingface.co/datasets/kahrendt/microwakeword/resolve/main/"
        always = ["dinner_party.zip", "dinner_party_eval.zip", "no_speech.zip"]
        for fname in always:
            _fetch_zip(base + fname, neg_root, fname)
        # The speech set is large; include it only with comfortable disk headroom.
        free_gib = shutil.disk_usage(WORK).free / 2**30
        if free_gib > 12:
            _fetch_zip(base + "speech.zip", neg_root, "speech.zip")
            (WORK / "speech_negatives_included.txt").write_text("yes")
            log("speech negative set included")
        else:
            (WORK / "speech_negatives_included.txt").write_text("no")
            log(f"speech negative set SKIPPED: only {free_gib:.1f} GiB free (decision logged)")
    _disk_report()


def _fetch_zip(url, dest_dir, fname):
    import zipfile

    zip_path = dest_dir / fname
    if not zip_path.exists():
        log(f"downloading {fname}")
        _fetch(url, zip_path)
    with zipfile.ZipFile(zip_path) as zf:
        zf.extractall(dest_dir)
    zip_path.unlink()


# ---------------------------------------------------------------- train
def _training_override(name, default, convert):
    value = os.environ.get(name)
    return default if value is None or not value.strip() else convert(value)


def _export_candidate_checkpoints(config_path, train_text):
    """Round 3c: export the max-average-viable-recall checkpoint.

    Upstream train.py saves a weights snapshot at every eval step under
    trained_models/wakeword/train/*_weights_<step>.weights.h5, and logs
    each eval's ambient FAPH + average viable recall. Parse that
    trajectory, pick the candidate checkpoints (see _select_candidates),
    convert each via model_train_eval --train 0, stash the .tflite per
    candidate under candidate_models/, and convert the PRIMARY
    (max viable recall) LAST so the canonical model on disk — the one
    stage_evaluate measures and ships in the artifact — is the primary.
    """
    import glob as glob_mod

    train_dir = WORK / "trained_models/wakeword"
    traj = _parse_trajectory(train_text)
    if not traj:
        log("ROUND 3C: no trajectory lines parsed from training log; "
            "keeping the last_weights export")
        (WORK / "checkpoint_selection.json").write_text(json.dumps(
            {"selection": "fallback_last_weights_no_trajectory"}, indent=2))
        return
    by_step = {s: (f, v) for s, f, v in traj}
    picks, peak_step = _select_candidates(traj)
    log("ROUND 3C trajectory: " + " ".join(
        f"{s}:faph={f:.3f},viable={v:.4f}" for s, f, v in traj[-5:]))
    log(f"ROUND 3C candidates: {picks} (peak viable "
        f"{by_step[peak_step][1]:.4f} at step {peak_step})")
    cand_dir = WORK / "candidate_models"
    cand_dir.mkdir(parents=True, exist_ok=True)
    converted = {}
    # Convert non-primary candidates first; primary last.
    ordered = [p for p in picks if p[1] != peak_step] + \
              [p for p in picks if p[1] == peak_step]
    for role, step in ordered:
        snaps = sorted(glob_mod.glob(
            str(train_dir / "train" / f"*_weights_{step}.weights.h5")))
        if not snaps:
            log(f"ROUND 3C: no snapshot found for step {step}; skipping")
            continue
        tag = f"cand_{step}_weights"
        shutil.copy(snaps[0], train_dir / f"{tag}.weights.h5")
        run(
            [
                sys.executable, "-m", "microwakeword.model_train_eval",
                "--training_config", config_path,
                "--train", "0",
                "--test_tf_nonstreaming", "0",
                "--test_tflite_nonstreaming", "0",
                "--test_tflite_nonstreaming_quantized", "0",
                "--test_tflite_streaming", "0",
                "--test_tflite_streaming_quantized", "1",
                "--use_weights", tag,
                "mixednet",
                "--pointwise_filters", "64,64,64,64",
                "--repeat_in_block", "1, 1, 1, 1",
                "--mixconv_kernel_sizes", "[5], [7,11], [9,15], [23]",
                "--residual_connection", "0,0,0,0",
                "--first_conv_filters", "32",
                "--first_conv_kernel_size", "5",
                "--stride", "3",
            ],
            cwd=WORK,
        )
        model = train_dir / ("tflite_stream_state_internal_quant/"
                             "stream_state_internal_quant.tflite")
        dest = cand_dir / f"step{step}.tflite"
        shutil.copy(str(model), dest)
        converted[str(step)] = {
            "role": role,
            "snapshot": Path(snaps[0]).name,
            "ambient_faph_nonstreaming": by_step[step][0],
            "average_viable_recall": by_step[step][1],
            "model_bytes": dest.stat().st_size,
            "model_sha256": __import__("hashlib").sha256(
                dest.read_bytes()).hexdigest(),
        }
        log(f"ROUND 3C converted step {step} ({role}): "
            f"viable={by_step[step][1]:.4f} faph={by_step[step][0]:.3f}")
    selection = {
        "selection_rule": "max_average_viable_recall",
        "primary_step": peak_step,
        "primary_average_viable_recall": by_step[peak_step][1],
        "primary_ambient_faph_nonstreaming": by_step[peak_step][0],
        "candidates": converted,
        "trajectory": [
            {"step": s, "ambient_faph": f, "average_viable_recall": v}
            for s, f, v in traj],
    }
    (WORK / "checkpoint_selection.json").write_text(
        json.dumps(selection, indent=2))
    log(f"ROUND 3C exported primary checkpoint: step {peak_step}, "
        f"average viable recall {by_step[peak_step][1]:.4f}")


def stage_train(args):
    import yaml

    positive_sampling_weight = _training_override("WW_POS_SAMPLING_WEIGHT", 2.0, float)
    generated_negative_penalty = _training_override("WW_GEN_NEG_PENALTY", 1.0, float)
    negative_class_weight = _training_override("WW_NEG_CLASS_WEIGHT", 20, int)
    features = [
        {
            "features_dir": "generated_augmented_features",
            "sampling_weight": positive_sampling_weight,
            "penalty_weight": 1.0,
            "truth": True,
            "truncation_strategy": "truncate_start",
            "type": "mmap",
        },
        {
            "features_dir": "generated_negative_features",
            "sampling_weight": 5.0,
            "penalty_weight": generated_negative_penalty,
            "truth": False,
            "truncation_strategy": "truncate_start",
            "type": "mmap",
        },
        {
            "features_dir": "negative_datasets/dinner_party",
            "sampling_weight": 10.0,
            "penalty_weight": 1.0,
            "truth": False,
            "truncation_strategy": "random",
            "type": "mmap",
        },
        {
            "features_dir": "negative_datasets/no_speech",
            "sampling_weight": 5.0,
            "penalty_weight": 1.0,
            "truth": False,
            "truncation_strategy": "random",
            "type": "mmap",
        },
        {
            "features_dir": "negative_datasets/dinner_party_eval",
            "sampling_weight": 0.0,
            "penalty_weight": 1.0,
            "truth": False,
            "truncation_strategy": "split",
            "type": "mmap",
        },
    ]
    if (WORK / "speech_negatives_included.txt").exists() and (
        WORK / "speech_negatives_included.txt"
    ).read_text().strip() == "yes":
        features.insert(
            3,
            {
                "features_dir": "negative_datasets/speech",
                "sampling_weight": 10.0,
                "penalty_weight": 1.0,
                "truth": False,
                "truncation_strategy": "random",
                "type": "mmap",
            },
        )
    if (WORK / "mined_negatives_included.txt").exists() and (
        WORK / "mined_negatives_included.txt"
    ).read_text().strip() == "yes":
        features.append(
            {
                "features_dir": "mined_negative_features",
                "sampling_weight": 10.0,
                "penalty_weight": 1.0,
                "truth": False,
                "truncation_strategy": "truncate_start",
                "type": "mmap",
            }
        )
    if (WORK / "real_positives_included.txt").exists() and (
        WORK / "real_positives_included.txt"
    ).read_text().strip() == "yes":
        features.append(
            {
                "features_dir": "real_positive_features",
                "sampling_weight": 10.0,
                "penalty_weight": 1.0,
                "truth": True,
                "truncation_strategy": "truncate_start",
                "type": "mmap",
            }
        )
    config = {
        "window_step_ms": 10,
        "train_dir": "trained_models/wakeword",
        "features": features,
        "training_steps": [args.steps],
        "positive_class_weight": [1],
        "negative_class_weight": [negative_class_weight],
        "learning_rates": [0.001],
        "batch_size": 128,
        "time_mask_max_size": [0],
        "time_mask_count": [0],
        "freq_mask_max_size": [0],
        "freq_mask_count": [0],
        "eval_step_interval": 100,
        "clip_duration_ms": 1500,
        # Battles's priority: false accepts are the worse failure. First
        # minimize ambient false accepts per hour toward the target, then
        # maximize viable recall (upstream two-step weight selection).
        "target_minimization": 1.0,
        "minimization_metric": "ambient_false_positives_per_hour",
        "maximization_metric": "average_viable_recall",
    }
    config_path = WORK / "training_parameters.yaml"
    with open(config_path, "w") as fh:
        yaml.dump(config, fh)
    log(f"training config written: steps={args.steps}, feature sets={len(features)}")
    train_text = run_capture(
        [
            sys.executable, "-m", "microwakeword.model_train_eval",
            "--training_config", config_path,
            "--train", "1",
            "--restore_checkpoint", "1",
            "--test_tf_nonstreaming", "0",
            "--test_tflite_nonstreaming", "0",
            "--test_tflite_nonstreaming_quantized", "0",
            "--test_tflite_streaming", "0",
            "--test_tflite_streaming_quantized", "1",
            "--use_weights", "last_weights",
            "mixednet",
            "--pointwise_filters", "64,64,64,64",
            "--repeat_in_block", "1, 1, 1, 1",
            "--mixconv_kernel_sizes", "[5], [7,11], [9,15], [23]",
            "--residual_connection", "0,0,0,0",
            "--first_conv_filters", "32",
            "--first_conv_kernel_size", "5",
            "--stride", "3",
        ],
        cwd=WORK, log_path=WORK / "train_log.txt",
    )
    model = WORK / "trained_models/wakeword/tflite_stream_state_internal_quant/stream_state_internal_quant.tflite"
    if not model.exists():
        raise SystemExit(f"trained model not found at {model}")
    log(f"trained model: {model} ({model.stat().st_size} bytes)")
    _export_candidate_checkpoints(config_path, train_text)

    # Phase 2 (attempt 3): harden against real-speech false accepts. Scan
    # LibriSpeech train-clean-100 — a split never used for evaluation —
    # with the phase-1 model, mine the segments it fires on, and fine-tune
    # with those segments as high-penalty negatives. Any failure here is
    # logged loudly and the phase-1 model is kept (the eval stage reports
    # whichever model is on disk; ANALYSIS records which one shipped).
    if os.environ.get("WW_PHASE2") == "1":
        try:
            mined_dir = _mine_false_accepts(model)
            if mined_dir is not None:
                _make_feature_set(mined_dir, WORK / "mined_negative_features",
                                  _notebook_augmenter())
                features.append({
                    "features_dir": "mined_negative_features",
                    "sampling_weight": 5.0,
                    "penalty_weight": 2.0,
                    "truth": False,
                    "truncation_strategy": "truncate_start",
                    "type": "mmap",
                })
                config["features"] = features
                # Upstream treats training_steps as the cumulative target when
                # restoring a checkpoint: phase 1 ended at args.steps, so this
                # asks for 8,000 additional steps with the mined set in the pool.
                config["training_steps"] = [args.steps + 8000]
                with open(config_path, "w") as fh:
                    yaml.dump(config, fh)
                log("phase 2: fine-tuning with mined false-accept negatives")
                run(
                    [
                        sys.executable, "-m", "microwakeword.model_train_eval",
                        "--training_config", config_path,
                        "--train", "1",
                        "--restore_checkpoint", "1",
                        "--test_tf_nonstreaming", "0",
                        "--test_tflite_nonstreaming", "0",
                        "--test_tflite_nonstreaming_quantized", "0",
                        "--test_tflite_streaming", "0",
                        "--test_tflite_streaming_quantized", "1",
                        "--use_weights", "last_weights",
                        "mixednet",
                        "--pointwise_filters", "64,64,64,64",
                        "--repeat_in_block", "1, 1, 1, 1",
                        "--mixconv_kernel_sizes", "[5], [7,11], [9,15], [23]",
                        "--residual_connection", "0,0,0,0",
                        "--first_conv_filters", "32",
                        "--first_conv_kernel_size", "5",
                        "--stride", "3",
                    ],
                    cwd=WORK,
                )
                if not model.exists():
                    raise SystemExit(f"phase-2 model not found at {model}")
                log(f"phase 2 model: {model} ({model.stat().st_size} bytes)")
                (WORK / "phase2_completed.txt").write_text("yes")
        except Exception as exc:
            log(f"PHASE 2 FAILED ({exc!r}); keeping the phase-1 model")
            (WORK / "phase2_completed.txt").write_text("no")

    else:
        (WORK / "phase2_completed.txt").write_text("no")
        log("phase 2 skipped (WW_PHASE2 not set)")

def _mine_false_accepts(model_path, hours_cap=4.0, max_clips=300):
    """Segments of LibriSpeech train-clean-100 the model fires on at 0.5."""
    import io
    import json as _json
    import urllib.request

    import numpy as np
    import pyarrow.parquet as pq
    import scipy.io.wavfile as wavfile
    import soundfile as sf

    with urllib.request.urlopen(
        "https://huggingface.co/api/datasets/openslr/librispeech_asr/parquet",
        timeout=120,
    ) as response:
        index = _json.loads(response.read())
    shard_urls = None
    for splits in index.values():
        for split, urls in splits.items():
            if "train.100" in split:
                shard_urls = urls
                break
        if shard_urls:
            break
    if not shard_urls:
        log("mining: no train.100 parquet shards listed; skipping phase 2")
        return None
    out_dir = WORK / "mined_negatives"
    out_dir.mkdir(exist_ok=True)
    total = 0.0
    saved = 0
    for index_i, shard_url in enumerate(shard_urls):
        if total >= hours_cap * 3600 or saved >= max_clips:
            break
        shard = WORK / f"ls_shard_{index_i}.parquet"
        _fetch(shard_url, shard)
        table = pq.read_table(shard, columns=["audio"])
        shard.unlink()
        for audio in table.column("audio").to_pylist():
            if total >= hours_cap * 3600 or saved >= max_clips:
                break
            raw = audio.get("bytes") if isinstance(audio, dict) else None
            if not raw:
                continue
            try:
                data, rate = sf.read(io.BytesIO(raw), dtype="float32", always_2d=False)
            except Exception:
                continue
            if data.ndim > 1:
                data = data.mean(axis=1)
            if rate != 16000:
                data = _resample(data, rate, 16000)
            total += len(data) / 16000
            clip = np.clip(data * 32767, -32768, 32767).astype(np.int16)
            probs = StreamingRunner(model_path).probabilities(clip)
            for hit in StreamingRunner.detections(probs, 0.5):
                if saved >= max_clips:
                    break
                center = hit * 480 + 720
                segment = clip[max(0, center - 19200): center + 12800]
                if len(segment) < 16000:
                    continue
                wavfile.write(str(out_dir / f"mined_{saved:04d}.wav"), 16000, segment)
                saved += 1
    log(f"mining: scanned {total / 3600:.2f} h of train-clean-100, "
        f"mined {saved} false-accept clips")
    return out_dir if saved >= 20 else None


# ---------------------------------------------------------------- evaluate
THRESHOLDS = [0.5, 0.7, 0.8, 0.85, 0.9, 0.95, 0.97, 0.99]
WINDOW = 5  # sliding_window_size, matches the app loader contract
REFRACTORY_STEPS = 67  # ~2 s of 30 ms model steps after a detection


class StreamingRunner:
    """Runs the quantized streaming model exactly as the device does:
    10 ms features from the C micro-frontend, 3 features per inference,
    sliding-window average of the last 5 probabilities vs the cutoff."""

    def __init__(self, model_path):
        import tensorflow as tf

        self.interp = tf.lite.Interpreter(model_path=str(model_path))
        self.interp.allocate_tensors()
        self.inp = self.interp.get_input_details()[0]
        self.out = self.interp.get_output_details()[0]
        assert list(self.inp["shape"]) == [1, 3, 40], self.inp["shape"]
        self.scale, self.zp = self.inp["quantization"]
        self.window = []

    def _infer(self, feats3):
        import numpy as np

        q = np.clip(np.round(feats3 / self.scale) + self.zp, -128, 127).astype(np.int8)
        self.interp.set_tensor(self.inp["index"], q.reshape(1, 3, 40))
        self.interp.invoke()
        out = self.interp.get_tensor(self.out["index"])
        return float(out.reshape(-1)[0]) / 255.0

    def probabilities(self, audio_int16):
        """Full probability stream for a mono 16 kHz int16 clip."""
        from microwakeword.audio.audio_utils import generate_features_for_clip

        feats = generate_features_for_clip(audio_int16, step_ms=10)
        probs = []
        for i in range(0, len(feats) - 2, 3):
            probs.append(self._infer(feats[i : i + 3]))
        return probs

    @staticmethod
    def detections(probs, cutoff):
        """Detection step indices under the device rule."""
        hits = []
        window = []
        refractory_until = -1
        for i, p in enumerate(probs):
            window.append(p)
            if len(window) > WINDOW:
                window.pop(0)
            if i <= refractory_until or len(window) < WINDOW:
                continue
            if sum(window) / WINDOW >= cutoff:
                hits.append(i)
                refractory_until = i + REFRACTORY_STEPS
                window = []
        return hits


def _load_wav_16k(path):
    import numpy as np
    import soundfile as sf

    data, rate = sf.read(str(path), dtype="int16", always_2d=False)
    if data.ndim > 1:
        data = data[:, 0]
    if rate != 16000:
        raise ValueError(f"{path}: sample rate {rate}, expected 16000")
    return data.astype(np.int16)


def _recall(model_path, clips, label):
    """Per-clip recall at every threshold; fresh interpreter per clip."""
    results = {t: 0 for t in THRESHOLDS}
    n = 0
    for clip in clips:
        runner = StreamingRunner(model_path)
        probs = runner.probabilities(clip)
        for t in THRESHOLDS:
            if StreamingRunner.detections(probs, t):
                results[t] += 1
        n += 1
    log(f"recall[{label}]: n={n} " + " ".join(f"{t}:{results[t]/max(n,1):.3f}" for t in THRESHOLDS))
    return {str(t): (results[t] / n if n else 0.0) for t in THRESHOLDS}, n


def stage_evaluate(args):
    import numpy as np

    # Honest-split guard: eval sets must be exactly the legacy sets
    # (clean 200 / cross-voice 108 / real 17), with no Kokoro clip and
    # no Nathaniel clip in any of them.
    eval_counts = {
        "clean": len(list(EVAL_POS_DIR.glob("*.wav"))),
        "cross_voice": len(list(EVAL_VOICE_DIR.glob("*.wav"))),
        "real": len(list(REAL_EVAL_DIR.rglob("*.wav")))
        if REAL_EVAL_DIR.exists() else 0,
    }
    if eval_counts != EXPECTED_EVAL:
        raise SystemExit(f"eval counts {eval_counts} != {EXPECTED_EVAL}")
    for eval_dir in (EVAL_POS_DIR, EVAL_VOICE_DIR, REAL_EVAL_DIR):
        bad = [p.name for p in eval_dir.rglob("*.wav")
               if p.name.startswith("kokoro_")
               or "nathaniel" in str(p.relative_to(eval_dir))] \
            if eval_dir.exists() else []
        if bad:
            raise SystemExit(f"eval dir {eval_dir} contains excluded "
                             f"clips: {bad[:5]}")

    model = WORK / "trained_models/wakeword/tflite_stream_state_internal_quant/stream_state_internal_quant.tflite"
    if not model.exists():
        raise SystemExit("no trained model to evaluate")

    # --- positives: held-out libritts clips (clean + augmented) -------------
    from microwakeword.audio.augmentation import Augmentation

    clean_clips = [_load_wav_16k(p) for p in sorted(EVAL_POS_DIR.glob("*.wav"))]
    augmenter = _notebook_augmenter()
    noisy_clips = []
    rng = np.random.default_rng(7)
    for clip in clean_clips[:100]:
        audio = (clip.astype(np.float32) / 32768.0)
        noisy_clips.append(
            np.clip(augmenter.augment_clip(audio) * 32768, -32768, 32767).astype(np.int16)
        )
    recall_clean, n_clean = _recall(model, clean_clips, "heldout-clean")
    recall_noisy, _ = _recall(model, noisy_clips, "heldout-augmented")

    # --- positives: cross-voice (piper-tts voices, resampled to 16 kHz) -----
    voice_clips = []
    for wav in sorted(EVAL_VOICE_DIR.glob("*.wav")):
        import soundfile as sf

        data, rate = sf.read(str(wav), dtype="float32", always_2d=False)
        if data.ndim > 1:
            data = data.mean(axis=1)
        data = _resample(data, rate, 16000)
        voice_clips.append(np.clip(data * 32767, -32768, 32767).astype(np.int16))
    recall_voice, n_voice = _recall(model, voice_clips, "cross-voice")
    # Per-voice breakdown: a flat aggregate can hide one voice never firing.
    recall_voice_by_voice = {}
    for voice in ("en_US-amy-medium", "en_US-ryan-high", "en_GB-alan-medium"):
        clips = []
        for wav in sorted(EVAL_VOICE_DIR.glob(f"{voice}_*.wav")):
            import soundfile as sf

            data, rate = sf.read(str(wav), dtype="float32", always_2d=False)
            if data.ndim > 1:
                data = data.mean(axis=1)
            data = _resample(data, rate, 16000)
            clips.append(np.clip(data * 32767, -32768, 32767).astype(np.int16))
        if clips:
            recall_voice_by_voice[voice], _ = _recall(model, clips, f"cross-voice-{voice}")

    # --- harness sanity: training-distribution positives must score high ---
    train_clips = [_load_wav_16k(p) for p in sorted(SAMPLES_DIR.glob("*.wav"))[:60]]
    sanity, _ = _recall(model, train_clips, "sanity-train-split")

    # --- harness control: the shipped Hey Jarvis model on PSG clips of ---
    # "hey jarvis" (generated as hard negatives). A known-good production
    # model must score high under this harness; if it does not, the harness
    # (not the Faraday model) is broken and the recalls above are void.
    jarvis_model = (Path(__file__).resolve().parents[2]
                    / "app/src/main/assets/microwakeword/hey_jarvis.tflite")
    jarvis_clips = [
        _load_wav_16k(p)
        for p in sorted(NEG_CLIPS_DIR.rglob("*.wav"))
        if "jarvis" in p.parent.name
    ][:60]
    control, n_control = _recall(jarvis_model, jarvis_clips, "control-hey-jarvis")
    log(f"control: hey_jarvis model on {n_control} PSG 'hey jarvis' clips")

    # --- positives: held-out REAL voices (round 3; dry, as recorded) --------
    recall_real, n_real = {}, 0
    recall_real_by_speaker = {}
    if REAL_EVAL_DIR.exists():
        all_real = [_load_wav_16k(p) for p in sorted(REAL_EVAL_DIR.rglob("*.wav"))]
        if all_real:
            recall_real, n_real = _recall(model, all_real, "real-heldout")
        for speaker_dir in sorted(REAL_EVAL_DIR.iterdir()):
            if not speaker_dir.is_dir():
                continue
            clips = [_load_wav_16k(p) for p in sorted(speaker_dir.glob("*.wav"))]
            if clips:
                recall_real_by_speaker[speaker_dir.name], _ = _recall(
                    model, clips, f"real-heldout-{speaker_dir.name}")

    # --- long-form negatives -------------------------------------------------
    streams = _build_negative_stream()
    neg_audio = streams["combined"]
    runner = StreamingRunner(model)
    probs = runner.probabilities(neg_audio)
    hours = len(neg_audio) / 16000 / 3600
    fa = {}
    for t in THRESHOLDS:
        hits = StreamingRunner.detections(probs, t)
        fa[str(t)] = {"detections": len(hits), "per_hour": len(hits) / hours}
    log(f"negatives: {hours:.2f} h, " + " ".join(f"{t}:{fa[str(t)]['per_hour']:.2f}/h" for t in THRESHOLDS))
    # Per-source breakdown + where in the stream the combined detections sit.
    fa_by_source = {}
    for source, audio in streams.items():
        if source == "combined" or len(audio) == 0:
            continue
        src_probs = StreamingRunner(model).probabilities(audio)
        src_hours = len(audio) / 16000 / 3600
        fa_by_source[source] = {
            str(t): len(StreamingRunner.detections(src_probs, t)) / src_hours
            for t in THRESHOLDS
        }
        log(f"negatives[{source}]: {src_hours:.2f} h, "
            + " ".join(f"{t}:{fa_by_source[source][str(t)]:.2f}/h" for t in THRESHOLDS))
    detection_examples = {
        str(t): [round(h * 0.03, 1) for h in StreamingRunner.detections(probs, t)[:30]]
        for t in (0.5, 0.9)
    }

    # --- threshold choice ----------------------------------------------------
    chosen = None
    for t in THRESHOLDS:
        if (
            fa[str(t)]["per_hour"] <= 0.2
            and recall_clean[str(t)] >= 0.90
            and recall_voice[str(t)] >= 0.90
        ):
            chosen = t
            break
    gate = "pass" if chosen is not None else "fail"
    if chosen is None:
        # Best effort record: quietest threshold still reaching 0.85 recall.
        for t in reversed(THRESHOLDS):
            if recall_clean[str(t)] >= 0.85 and recall_voice[str(t)] >= 0.85:
                chosen = t
                break
    report = {
        "model_bytes": model.stat().st_size,
        "thresholds": THRESHOLDS,
        "recall_heldout_clean": recall_clean,
        "recall_heldout_augmented": recall_noisy,
        "recall_cross_voice": recall_voice,
        "recall_cross_voice_by_voice": recall_voice_by_voice,
        "recall_real_heldout": recall_real,
        "recall_real_heldout_by_speaker": recall_real_by_speaker,
        "n_real_heldout": n_real,
        "recall_sanity_train_split": sanity,
        "control_hey_jarvis_recall": control,
        "n_control": n_control,
        "n_heldout": n_clean,
        "n_cross_voice": n_voice,
        "negative_hours": hours,
        "false_accepts": fa,
        "false_accepts_per_hour_by_source": fa_by_source,
        "detection_examples_seconds": detection_examples,
        "chosen_threshold": chosen,
        "quality_gate": gate,
        "speech_negatives_included": (WORK / "speech_negatives_included.txt").read_text().strip()
        if (WORK / "speech_negatives_included.txt").exists()
        else "unknown",
        "phase2_completed": (WORK / "phase2_completed.txt").read_text().strip()
        if (WORK / "phase2_completed.txt").exists()
        else "unknown",
        "spelling": (WORK / "spelling.txt").read_text().strip()
        if (WORK / "spelling.txt").exists()
        else args.spelling,
    }
    # --- round 3c: evaluate every candidate checkpoint the same way -----
    cand_dir = WORK / "candidate_models"
    if cand_dir.exists():
        import re as _re

        candidates = {}
        for cand in sorted(cand_dir.glob("step*.tflite")):
            step = int(_re.search(r"step(\d+)", cand.name).group(1))
            c_clean, _ = _recall(cand, clean_clips, f"cand{step}-clean")
            c_noisy, _ = _recall(cand, noisy_clips, f"cand{step}-aug")
            c_voice, _ = _recall(cand, voice_clips, f"cand{step}-voice")
            cands_entry = {
                "recall_heldout_clean": c_clean,
                "recall_heldout_augmented": c_noisy,
                "recall_cross_voice": c_voice,
            }
            # Round 4: per-voice candidate breakdown (extra reporting
            # only; same clips/thresholds as prior rounds).
            c_by_voice = {}
            for voice in ("en_US-amy-medium", "en_US-ryan-high",
                          "en_GB-alan-medium"):
                clips = []
                for wav in sorted(EVAL_VOICE_DIR.glob(f"{voice}_*.wav")):
                    import soundfile as sf
                    data, rate = sf.read(str(wav), dtype="float32",
                                         always_2d=False)
                    if data.ndim > 1:
                        data = data.mean(axis=1)
                    data = _resample(data, rate, 16000)
                    clips.append(np.clip(data * 32767, -32768,
                                         32767).astype(np.int16))
                if clips:
                    c_by_voice[voice], _ = _recall(
                        cand, clips, f"cand{step}-voice-{voice}")
            cands_entry["recall_cross_voice_by_voice"] = c_by_voice
            if n_real:
                c_real, _ = _recall(
                    cand, [_load_wav_16k(p) for p in
                           sorted(REAL_EVAL_DIR.rglob("*.wav"))],
                    f"cand{step}-real")
                cands_entry["recall_real_heldout"] = c_real
            c_probs = StreamingRunner(cand).probabilities(neg_audio)
            cands_entry["false_accepts"] = {
                str(t): {"detections": len(StreamingRunner.detections(c_probs, t)),
                         "per_hour": len(StreamingRunner.detections(c_probs, t)) / hours}
                for t in THRESHOLDS}
            candidates[str(step)] = cands_entry
            log(f"cand[{step}]: clean@0.5={c_clean['0.5']:.3f} "
                f"voice@0.5={c_voice['0.5']:.3f} "
                f"FA/h@0.99={cands_entry['false_accepts']['0.99']['per_hour']:.2f}")
        report["checkpoint_candidates"] = candidates
        shutil.copytree(cand_dir, OUT_DIR / "candidate_models",
                        dirs_exist_ok=True)
    if (WORK / "checkpoint_selection.json").exists():
        sel = json.loads((WORK / "checkpoint_selection.json").read_text())
        report["exported_checkpoint"] = {
            "selection_rule": sel.get("selection_rule"),
            "primary_step": sel.get("primary_step"),
            "primary_average_viable_recall":
                sel.get("primary_average_viable_recall"),
            "primary_ambient_faph_nonstreaming":
                sel.get("primary_ambient_faph_nonstreaming"),
            "candidates": sel.get("candidates"),
        }
        shutil.copy(str(WORK / "checkpoint_selection.json"),
                    OUT_DIR / "checkpoint_selection.json")

    OUT_DIR.mkdir(parents=True, exist_ok=True)
    (OUT_DIR / "eval_report.json").write_text(json.dumps(report, indent=2))
    shutil.copy(str(model), OUT_DIR / "hey_faraday.tflite")
    if (WORK / "pronunciation_report.json").exists():
        shutil.copy(str(WORK / "pronunciation_report.json"), OUT_DIR / "pronunciation_report.json")
    manifest = {
        "type": "micro",
        "wake_word": "Hey Faraday",
        "author": "Faraday project (microWakeWord training pipeline)",
        "website": "https://github.com/ohf-voice/micro-wake-word",
        "model": "hey_faraday.tflite",
        "trained_languages": ["en"],
        "version": 2,
        "micro": {
            "probability_cutoff": chosen if chosen is not None else 0.97,
            "feature_step_size": 10,
            "sliding_window_size": 5,
            "tensor_arena_size": 22860,
            "minimum_esphome_version": "2024.7.0",
        },
    }
    (OUT_DIR / "hey_faraday.json").write_text(json.dumps(manifest, indent=2))
    log(f"quality gate: {gate}; chosen threshold: {chosen}")
    print(json.dumps(report, indent=2))


def _build_negative_stream():
    """~3.5-4 h of speech/music/noise that contains no wake phrase.

    Returns a dict of int16 streams: the combined stream (the headline
    false-accept measurement) plus each source separately.
    """
    import numpy as np

    streams = {"librispeech": [], "fma": [], "audioset_eval": []}
    sink = {"current": None}

    def add(audio, seconds):
        sink["current"].append(audio[: int(seconds * 16000)])

    # Conversational + read speech: LibriSpeech test-clean (held out from
    # all training data; the pre-generated 'speech' negatives come from a
    # different corpus split pipeline, and this stream is only for FA/h).
    libri = WORK / "neg_eval" / "LibriSpeech" / "test-clean"
    if libri.exists():
        import soundfile as sf

        sink["current"] = streams["librispeech"]
        total = 0.0
        for flac in sorted(libri.rglob("*.flac")):
            if total >= 3 * 3600:
                break
            data, rate = sf.read(str(flac), dtype="float32", always_2d=False)
            if data.ndim > 1:
                data = data.mean(axis=1)
            data = _resample(data, rate, 16000)
            add(np.clip(data * 32767, -32768, 32767).astype(np.int16), len(data) / 16000)
            sink["current"].append(np.zeros(4800, dtype=np.int16))  # 0.3 s gap
            total += len(data) / 16000
        log(f"negative stream: LibriSpeech {total/3600:.2f} h")

    # Music: FMA tracks beyond the training conversion cap.
    fma_raw = WORK / "fma"
    sink["current"] = streams["fma"]
    if fma_raw.exists():
        import soundfile as sf

        mp3s = sorted(fma_raw.glob("fma_small/**/*.mp3"))[2500:4000]
        total = 0.0
        for mp3 in mp3s:
            if total >= 3600:
                break
            try:
                data, rate = sf.read(str(mp3), dtype="float32", always_2d=False)
            except Exception:
                continue
            if data.ndim > 1:
                data = data.mean(axis=1)
            data = _resample(data, rate, 16000)[: 20 * 16000]
            add(np.clip(data * 32767, -32768, 32767).astype(np.int16), len(data) / 16000)
            total += len(data) / 16000
        log(f"negative stream: FMA {total/3600:.2f} h")

    # Mixed real-world noise/speech: the held-out AudioSet eval pool.
    audioset_eval = WORK / "audioset_eval_16k"
    sink["current"] = streams["audioset_eval"]
    if audioset_eval.exists():
        total = 0.0
        for wav in sorted(audioset_eval.glob("*.wav")):
            if total >= 2700:
                break
            data = _load_wav_16k(wav)
            add(data, len(data) / 16000)
            total += len(data) / 16000
        log(f"negative stream: AudioSet {total/3600:.2f} h")

    out = {}
    for name, chunks in streams.items():
        out[name] = np.concatenate(chunks) if chunks else np.zeros(0, dtype=np.int16)
    if len(out["librispeech"]) == 0 and len(out["audioset_eval"]) == 0:
        raise SystemExit("negative stream is empty - cannot measure false accepts")
    out["combined"] = np.concatenate(
        [out["librispeech"], out["fma"], out["audioset_eval"]])
    log(f"negative stream total: {len(out['combined'])/16000/3600:.2f} h")
    return out


STAGES = {
    "pronunciation": stage_pronunciation,
    "generate": stage_generate,
    "backgrounds": stage_backgrounds,
    "features": stage_features,
    "train": stage_train,
    "evaluate": stage_evaluate,
}

if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("stage", choices=list(STAGES))
    parser.add_argument("--samples", type=int, default=1500)
    parser.add_argument("--steps", type=int, default=10000)
    parser.add_argument("--spelling", default=None)
    args = parser.parse_args()
    WORK.mkdir(parents=True, exist_ok=True)
    OUT_DIR.mkdir(parents=True, exist_ok=True)
    STAGES[args.stage](args)
