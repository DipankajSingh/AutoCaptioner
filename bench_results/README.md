# AutoCaptioner Benchmark Results & Harness

This directory stores performance benchmarks, Real-Time Factor (RTF) measurements, and Word Error Rate (WER) outputs for AutoCaptioner.

## Directory Structure
- `bench_corpus/`: Local directory containing input audio/video test clips (`.mp4`, `.wav`, etc.) and reference ground truth `.txt` files.
- `bench_results/`: Stores raw output `results_<timestamp>.json` and `results_<timestamp>.csv` pulled from target devices.
- `scripts/`:
  - `run_corpus.sh`: Laptop automation script to push clips, trigger broadcast intent, and pull results.
  - `calculate_wer.py`: Python script for calculating WER against ground truth reference text.
  - `aggregate_bench.py`: Python script generating Markdown summary tables from raw benchmark JSON outputs.

## How to Run Benchmark on Device

### 1. Push Test Corpus to Device
```bash
adb push ./bench_corpus/* /sdcard/Android/data/com.dipdev.aiautocaptioner/files/benchmark/corpus/
```

### 2. Trigger Benchmark Broadcast via ADB
```bash
adb shell am broadcast \
  -a com.dipdev.aiautocaptioner.RUN_BENCHMARK \
  --es model tiny.en \
  --ei iterations 3
```

Optional intent extras:
- `--es model <modelId>` (e.g., `tiny.en`, `base.en`, `base`)
- `--ei threads <numThreads>` (0 for auto/optimal via `ThreadPolicy`)
- `--ez flashAttention <true|false>` (enable/disable E5.3 flash attention on model load; reloads engine when changed)
- `--es fallbackPolicy <default|reduced|single_pass>` (E5.1 temperature fallback step: `0.2`, `0.4`, or `0.0`)
- `--ei beamSize <1..5>` (E5.6 decoding strategy: `1` = greedy, `2..5` = beam search)
- `--ef entropyThold <float>` (E5.7 entropy threshold, default `2.4`)
- `--ef logprobThold <float>` (E5.7 average log-probability threshold, default `-1.0`)
- `--ef noSpeechThold <float>` (E5.7 no-speech probability threshold, default `0.6`)
- `--ei iterations <num>` (default: 3)
- `--es language <langCode>` (default: "en")
- `--ez resamplerV2 <true|false>` (enable E4.2 band-limited polyphase Kaiser resampler)
- `--ez normalize <true|false>` (enable E4.3 audio level normalization)
- `--ez audioCtxReduction <true|false>` (enable E4.6 audio context reduction for clips <= 30s)
- `--ei audioCtx <num>` (explicit audio context position override, e.g. 512, 768)
- `--ez vadEnabled <true|false>` (enable E4.5 Silero VAD + window packing)
- `--es vadModelPath <path>` (path to ggml-silero-vad.bin model file)

### 3. Pull Results
```bash
adb pull /sdcard/Android/data/com.dipdev.aiautocaptioner/files/benchmark/results/. ./bench_results/
```

### 4. Aggregate & Calculate WER
```bash
python3 scripts/aggregate_bench.py ./bench_results
python3 scripts/calculate_wer.py ./bench_results/results_<timestamp>.json ./bench_corpus
```
