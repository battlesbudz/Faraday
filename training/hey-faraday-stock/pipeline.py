#!/usr/bin/env python3
"""Hey Faraday STOCK-RECIPE CONTROL pipeline (2026-12-09).

Controlled experiment ordered by Battles: train "hey faraday" with the
upstream microWakeWord basic training notebook EXACTLY as published
(ohf-voice/micro-wake-word @ 4665173, notebooks/basic_training_notebook.ipynb),
changing ONLY the target phrase. None of the Faraday project's recipe
drift is present: no real-voice training set, no mined negatives, no
generated hard-negative phrases, no rate-perturbed positives, no piper
multi-voice training positives, no positive sampling-weight override,
no checkpoint-selection substitution.

Stock values taken verbatim from the notebook:
  - piper-sample-generator positives: 1000 clips, batch 100, default
    generator settings, phrase "hey faraday"
  - augmentation: the notebook's Augmentation block (identical to the
    project pipeline's _notebook_augmenter, which was copied from it)
  - feature sets: generated_augmented_features (sampling 2.0) plus the
    four pre-generated negative sets (speech 10.0, dinner_party 10.0,
    no_speech 5.0, dinner_party_eval 0.0 ambient-only), penalty 1.0
  - training: 10000 steps, batch 128, lr 0.001, positive class weight 1,
    negative class weight 20 (the notebook's own value), SpecAugment
    off, eval every 500 steps, clip 1500 ms
  - checkpoint selection: upstream best_weights AS-IS with the
    notebook's config (minimization_metric None, maximization
    average_viable_recall, target_minimization 0.9)
  - model: mixednet pointwise 64,64,64,64; repeat 1,1,1,1; mixconv
    [5],[7,11],[9,15],[23]; residual 0,0,0,0; first conv 32/5; stride 3
  - train/conversion command flags exactly as notebook cell 10

Deliberate non-stock parts (measurement only, identical ruler to every
other Faraday run): the evaluate stage reuses the project's
device-faithful gate harness (StreamingRunner, 3.87 h negative stream,
threshold sweep, cross-voice and real held-out recall reporting), and
the backgrounds stage reuses the project's data sourcing (the
notebook-era AudioSet bal_train09.tar no longer exists upstream; pools
are the same corpora the notebook downloads). Neither touches training.

Stages: generate, backgrounds, features, train, evaluate.
"""
import argparse
import json
import os
import shutil
import subprocess
import sys
from pathlib import Path

WORK = Path(os.environ.get("WW_WORK", str(Path.home() / "ww-work")))
PSG = WORK / "piper-sample-generator"
SAMPLES_DIR = WORK / "generated_samples"
EVAL_POS_DIR = WORK / "eval_pos_raw"
EVAL_VOICE_DIR = WORK / "eval_pos_voices"
CONTROL_DIR = WORK / "control_jarvis_raw"
OUT_DIR = Path(__file__).resolve().parent / "out"

REAL_SRC = Path(os.environ.get(
    "WW_REAL_VOICES",
    str(Path(__file__).resolve().parent.parent / "hey-faraday" / "real-voices")))
REAL_TRAIN_DIR = WORK / "real_train_raw"
REAL_EVAL_DIR = WORK / "real_eval_raw"

TARGET_SPELLING = "hey faraday"
STOCK_SAMPLES = 1000
STOCK_STEPS = 10000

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


def _add_real_voices():
    """Round 3: mix in real recorded 'hey faraday' clips (Battles + Andrea).

    Deterministic per-speaker split: clips sorted by take number, every
    4th clip (index % 4 == 3) is held out for evaluation and never
    trained on; the rest are copied flat into REAL_TRAIN_DIR with a
    speaker prefix. Held-out clips land in REAL_EVAL_DIR/<speaker>/.
    """
    import re

    if not REAL_SRC.exists():
        log(f"real voices SKIPPED: {REAL_SRC} not found")
        return
    REAL_TRAIN_DIR.mkdir(parents=True, exist_ok=True)
    total_train = total_eval = 0
    for speaker_dir in sorted(REAL_SRC.iterdir()):
        if not speaker_dir.is_dir():
            continue
        speaker = speaker_dir.name

        def take_key(p):
            m = re.search(r"take(\d+)", p.name)
            return int(m.group(1)) if m else 0

        wavs = sorted(speaker_dir.glob("*.wav"), key=take_key)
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
        total_train += n_train
        total_eval += n_eval
    log(f"real voices: {total_train} training clips, {total_eval} held out")
    if total_train == 0:
        raise SystemExit("real voices: no training clips found")



# ---------------------------------------------------------------- generate
def stage_generate(args):
    """Stock generate: 1000 PSG positives of the target phrase only.

    Plus measurement-only sets (never trained on): the held-out split,
    cross-voice eval clips, the real held-out split, and 60 PSG
    "hey jarvis" clips for the harness control.
    """
    (WORK / "spelling.txt").write_text(TARGET_SPELLING)
    wavs = generate_samples(TARGET_SPELLING, STOCK_SAMPLES, 100, SAMPLES_DIR)
    EVAL_POS_DIR.mkdir(parents=True, exist_ok=True)
    if len(list(EVAL_POS_DIR.glob("*.wav"))) >= 100:
        log("held-out eval set already populated; skipping the move")
    else:
        held_out = wavs[9::10][:200]
        for wav in held_out:
            shutil.move(str(wav), EVAL_POS_DIR / wav.name)
        log(f"held out {len(held_out)} eval positives; "
            f"{len(wavs) - len(held_out)} remain for training")
    _generate_cross_voice_eval()
    # Populates REAL_EVAL_DIR (measurement only). The stock recipe has
    # no real-voice training set; REAL_TRAIN_DIR is filled by the split
    # helper but is never turned into features or trained on.
    _add_real_voices()
    generate_samples("hey jarvis", 60, 60, CONTROL_DIR)
    log("control clips: 60 PSG 'hey jarvis' clips for the harness control")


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



# ---------------------------------------------------------------- features
def stage_features(args):
    """Stock features: augmented positives + the four pre-generated
    negative spectrogram sets, exactly as notebook cells 7-8."""
    augmenter = _notebook_augmenter()
    _make_feature_set(SAMPLES_DIR, WORK / "generated_augmented_features",
                      augmenter)
    neg_root = WORK / "negative_datasets"
    if not neg_root.exists():
        neg_root.mkdir(parents=True)
        base = ("https://huggingface.co/datasets/kahrendt/"
                "microwakeword/resolve/main/")
        for fname in ("dinner_party.zip", "dinner_party_eval.zip",
                      "no_speech.zip", "speech.zip"):
            _fetch_zip(base + fname, neg_root, fname)
    (WORK / "speech_negatives_included.txt").write_text("yes")
    log("pre-generated negative sets included: speech, dinner_party, "
        "no_speech, dinner_party_eval")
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



# ---------------------------------------------------------------- train
def stage_train(args):
    """Stock training: notebook cell 9 config + cell 10 command, verbatim
    values. Selection is upstream best_weights with the notebook's
    two-step config (minimization_metric None -> maximize
    average_viable_recall)."""
    import yaml

    features = [
        {
            "features_dir": "generated_augmented_features",
            "sampling_weight": 2.0,
            "penalty_weight": 1.0,
            "truth": True,
            "truncation_strategy": "truncate_start",
            "type": "mmap",
        },
        {
            "features_dir": "negative_datasets/speech",
            "sampling_weight": 10.0,
            "penalty_weight": 1.0,
            "truth": False,
            "truncation_strategy": "random",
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
    config = {
        "window_step_ms": 10,
        "train_dir": "trained_models/wakeword",
        "features": features,
        "training_steps": [STOCK_STEPS],
        "positive_class_weight": [1],
        "negative_class_weight": [20],
        "learning_rates": [0.001],
        "batch_size": 128,
        "time_mask_max_size": [0],
        "time_mask_count": [0],
        "freq_mask_max_size": [0],
        "freq_mask_count": [0],
        "eval_step_interval": 500,
        "clip_duration_ms": 1500,
        "target_minimization": 0.9,
        "minimization_metric": None,
        "maximization_metric": "average_viable_recall",
    }
    config_path = WORK / "training_parameters.yaml"
    with open(config_path, "w") as fh:
        yaml.dump(config, fh)
    (WORK / "stock_recipe.json").write_text(json.dumps({
        "recipe": "basic_training_notebook.ipynb",
        "upstream": "ohf-voice/micro-wake-word@4665173",
        "phrase": TARGET_SPELLING,
        "samples": STOCK_SAMPLES,
        "steps": STOCK_STEPS,
        "use_weights": "best_weights",
        "minimization_metric": None,
        "maximization_metric": "average_viable_recall",
    }, indent=2))
    (WORK / "phase2_completed.txt").write_text("no")
    log(f"stock training config written: steps={STOCK_STEPS}, "
        f"feature sets={len(features)}")
    run_capture(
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
            "--use_weights", "best_weights",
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
    model = WORK / ("trained_models/wakeword/tflite_stream_state_internal_quant/"
                    "stream_state_internal_quant.tflite")
    if not model.exists():
        raise SystemExit(f"trained model not found at {model}")
    log(f"stock trained model: {model} ({model.stat().st_size} bytes)")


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
        _load_wav_16k(p) for p in sorted(CONTROL_DIR.glob("*.wav"))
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
    import hashlib as _hashlib

    report["recipe"] = "stock-notebook-ohf-voice/micro-wake-word@4665173"
    report["model_sha256"] = _hashlib.sha256(model.read_bytes()).hexdigest()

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
    "generate": stage_generate,
    "backgrounds": stage_backgrounds,
    "features": stage_features,
    "train": stage_train,
    "evaluate": stage_evaluate,
}

if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("stage", choices=list(STAGES))
    parser.add_argument("--spelling", default=TARGET_SPELLING)
    args = parser.parse_args()
    WORK.mkdir(parents=True, exist_ok=True)
    OUT_DIR.mkdir(parents=True, exist_ok=True)
    STAGES[args.stage](args)


