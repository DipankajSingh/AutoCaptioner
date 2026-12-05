# AutoCaptioner - Deep Technical & Architectural Specification

This document provides a comprehensive, code-level architectural specification for **AutoCaptioner**. It details every subsystem, native JNI C++ interop, audio extraction pipeline, custom physics and graphics rendering engine, database schema, Room DAO queries, state machines, and hardware video export pipeline.

---

## Table of Contents
1. [System Architecture & Overview](#1-system-architecture--overview)
2. [Native C++ & JNI Layer (`cpp/` & `core/whisper`)](#2-native-c--jni-layer-cpp--corewhisper)
3. [Audio Extraction & Processing Pipeline (`core/audio`)](#3-audio-extraction--processing-pipeline-coreaudio)
4. [Whisper Transcription Manager & Segmenter (`core/whisper`)](#4-whisper-transcription-manager--segmenter-corewhisper)
5. [Custom Graphics & Caption Engine (`engine/`)](#5-custom-graphics--caption-engine-engine)
6. [Multi-Pass OpenGL Hardware Renderer (`engine/render/`)](#6-multi-pass-opengl-hardware-renderer-enginerender)
7. [Video Export & MediaCodec Encoding (`ui/export/`)](#7-video-export--mediacodec-encoding-uiexport)
8. [Database Schema, DAOs & Repositories (`data/`)](#8-database-schema-daos--repositories-data)
9. [UI Screens, Navigation & State Management (`ui/`)](#9-ui-screens-navigation--state-management-ui)
10. [Hardware Benchmarking & Model Recommendation (`core/device/`)](#10-hardware-benchmarking--model-recommendation-coredevice)
11. [Hilt Dependency Injection Architecture (`di/`)](#11-hilt-dependency-injection-architecture-di)

---

## 1. System Architecture & Overview

AutoCaptioner is an offline-first, on-device video captioning studio built with 100% Kotlin, Jetpack Compose, C++ JNI, Room, and OpenGL ES 3.0.

```
┌─────────────────────────────────────────────────────────────────────────────────┐
│                              Jetpack Compose UI                                 │
│  (Onboarding · Home · Processing · Video Editor · Caption Editor · Export UI)   │
└────────────────────────┬────────────────────────────────┬───────────────────────┘
                         │                                │
                         ▼                                ▼
       ┌─────────────────────────────────┐     ┌─────────────────────┐
       │      Hilt ViewModel Layer       │     │ Shared Media Player │
       │ (StateFlow / Screen MVI States) │     │ (ExoPlayer / Media3)│
       └────────────────┬────────────────┘     └─────────────────────┘
                        │
       ┌────────────────┴────────────────┬───────────────────────────┐
       ▼                                 ▼                           ▼
┌───────────────┐               ┌─────────────────┐         ┌─────────────────┐
│ Room Database │               │ Custom Graphics │         │ Native C++ AI   │
│  Repository   │               │ Caption Engine  │         │  Whisper JNI    │
└───────────────┘               └─────────────────┘         └─────────────────┘
```

---

## 2. Native C++ & JNI Layer (`cpp/` & `core/whisper`)

### 2.1 Native C++ Build Configuration (`CMakeLists.txt`)
The C++ core compiles GGML and Whisper.cpp (pinned to `v1.9.5`) into shared native libraries (`libwhisper-lib.so` and `libwhisper-lib-v82.so`) targeting `arm64-v8a` with 16 KB page-size alignment (`-Wl,-z,max-page-size=16384`) and ARM SIMD/dotprod vectorization. Runtime variant selection and fallback are managed dynamically by `NativeLibLoader.kt`.

### 2.2 JNI Bridge Interface (`jni_bridge.cpp`)
The JNI bridge exposes C functions matching Kotlin native declarations in `WhisperEngine.kt`:

```cpp
// Native Method Signatures in jni_bridge.cpp
JNIEXPORT jlong JNICALL Java_com_dipdev_aiautocaptioner_core_whisper_WhisperEngine_loadModel(
        JNIEnv * env, jobject, jstring model_path_str, jboolean flash_attn);

JNIEXPORT jbyteArray JNICALL Java_com_dipdev_aiautocaptioner_core_whisper_WhisperEngine_transcribeWithTimestamps(
        JNIEnv * env, jobject, jlong handle, jfloatArray audio_data, jstring lang_str,
        jboolean translate_to_english, jint n_threads, jint audio_ctx, jfloat temperature_inc,
        jint beam_size, jfloat entropy_thold, jfloat logprob_thold, jfloat no_speech_thold,
        jboolean vad_enabled, jstring vad_model_path_str, jstring initial_prompt,
        jobject listener, jobject segmentListener);

JNIEXPORT jstring JNICALL Java_com_dipdev_aiautocaptioner_core_whisper_WhisperEngine_getDetectedLanguage(
        JNIEnv * env, jobject, jlong handle);

JNIEXPORT void JNICALL Java_com_dipdev_aiautocaptioner_core_whisper_WhisperEngine_freeModel(
        JNIEnv *, jobject, jlong handle);

JNIEXPORT jfloatArray JNICALL Java_com_dipdev_aiautocaptioner_core_whisper_WhisperEngine_getNativeTimings(
        JNIEnv * env, jobject, jlong handle);

JNIEXPORT jstring JNICALL Java_com_dipdev_aiautocaptioner_core_whisper_WhisperEngine_getSystemInfo(
        JNIEnv * env, jobject);

JNIEXPORT void JNICALL Java_com_dipdev_aiautocaptioner_core_whisper_WhisperEngine_cancelNativeTranscription(
        JNIEnv *, jobject);
```

### 2.3 Execution Parameters
* `whisper_full_params` are configured with:
  * `params.strategy = WHISPER_SAMPLING_GREEDY` (when `beamSize <= 1`) or `WHISPER_SAMPLING_BEAM_SEARCH` (with `params.beam_search.beam_size` in `2..5` via `DecodingPolicy`, E5.6)
  * `params.n_threads = ThreadPolicy.computeThreads(...)` (big-core count capped at 4 on big.LITTLE topologies, dynamically reduced under thermal load)
  * `params.flash_attn` (configurable on `whisper_context_params` at model load via E5.3 toggle; defaults to `true`)
  * `params.temperature = 0.0f` and `params.temperature_inc` (`0.2f` default, `0.4f` reduced, or `0.0f` single-pass via `FallbackPolicy`, E5.1)
  * `params.entropy_thold` (`2.4f`), `params.logprob_thold` (`-1.0f`), `params.no_speech_thold` (`0.6f`) configured via `DecodingPolicy` (E5.7)
  * `params.audio_ctx` (dynamically reduced via `AudioContextCalculator` for clips $\le 30\text{ s}$ when enabled)
  * `params.vad` & `params.vad_model_path` (Silero VAD + native timeline remapping when enabled)
  * `params.token_timestamps = true` (enables word-level millisecond alignment)
  * `params.single_segment = false`
  * `params.language = languageCode` (or `"auto"` for automatic detection)

---

## 3. Audio Extraction & Processing Pipeline (`core/audio`)

Before AI transcription can execute, source video files must yield a clean 16kHz mono PCM FloatArray stream.

### 3.1 Extraction Pipeline Flow (`AudioExtractionUseCase.kt`)
1. **Track Discovery**: `MediaExtractor` inspects the input video URI and locates the first track with `mime.startsWith("audio/")`.
2. **Format Inspection**: Retrieves sample rate, channel count, and audio encoding.
3. **Hardware Decoding**: `MediaCodec` configures an asynchronous hardware decoder for the selected audio format (e.g. AAC, MP3, Opus).
4. **Streaming Resampling & Downmixing Pipeline (Stage 0, E4.1 & E4.2)**:
   * **Zero Intermediate Buffering**: Output `ByteBuffer` frames from `MediaCodec` are immediately downmixed to mono float chunks via `AudioDownmixer` and fed into `AudioResampler.process()`. Source-rate audio arrays are discarded immediately after processing each chunk.
   * **Correlation-Aware Stereo Downmixing (`AudioDownmixer.kt`, E4.1)**:
     * When audio channels are in-phase or uncorrelated ($\sum L[i] \cdot R[i] \ge 0$), arithmetic mean $(L + R)/2$ is used, boosting speech SNR.
     * When stereo audio channels are out-of-phase / negatively correlated ($\sum L[i] \cdot R[i] < 0$), standard averaging causes destructive interference and speech cancellation. `AudioDownmixer` detects antiphase polarity and selects the channel with higher energy, completely preventing cancellation.
     * Multichannel audio (> 2 channels) computes the arithmetic mean across all channels.
   * **Peak Memory Reduction**: Eliminates monolithic in-memory audio buffers; peak heap footprint is reduced by ~75% on long videos (from >1 GB down to ~115 MB for 30-minute files).
   * **Resampler Architecture (`AudioResampler.kt`)**:
     * `PassthroughResampler`: Active when input is already 16 kHz; returns frames without copying or math overhead.
     * `StreamingLinearResampler`: Baseline low-complexity linear resampler with continuous phase preservation across chunk boundaries.
     * `BandLimitedResampler` (E4.2): 64-phase Kaiser-windowed sinc resampler ($\beta = 8.6$) with continuous inter-phase interpolation:
       * **Cutoff**: ~7.6 kHz for 16 kHz output (Nyquist 8 kHz).
       * **Stopband Attenuation**: $\ge 80 \text{ dB}$ (attenuates high-frequency aliasing like 20 kHz tones to $\le -60 \text{ dBFS}$).
       * **Passband Accuracy**: Preserves 1 kHz tone energy within $\pm 1 \text{ dB}$ with 0 dB DC ripple.
       * **Zero-Phase Delay & Boundary Safety**: Maintains a causal history buffer across stream chunks to eliminate clicks and phase glitches.
       * **Efficiency**: Pure Kotlin implementation taking $< 1 \text{ ms}$ per audio second on modern ARM architectures ($< 0.5\%$ of transcription duration).
5. **Collection & Preprocessing (E4.3 & E4.4)**:
   * Aggregates 16 kHz resampled chunks into the final `FloatArray` and applies `AudioPreprocessor.process()`.

### 3.2 Audio Preprocessing Engine (`AudioPreprocessor.kt`)
Operates on the 16 kHz mono PCM `FloatArray` before passing it to Whisper decoding:
1. **80 Hz 2nd-Order Butterworth High-Pass Filter (E4.4)**:
   * Direct Form II Transposed biquad filter ($f_s = 16\text{ kHz}$, $f_c = 80\text{ Hz}$, $Q = 1/\sqrt{2}$).
   * Attenuates sub-audible HVAC rumble and wind noise below 30 Hz by $> 15\text{ dB}$ (and 20 Hz by $> 24\text{ dB}$) while preserving speech frequencies above 200 Hz with $< 0.1\text{ dB}$ loss.
   * Applied *prior* to level normalization so inaudible low-frequency rumble does not skew RMS or peak amplitude measurements.
2. **Dynamic Level Normalization & Peak Limiter (E4.3)**:
   * **`PEAK_0_9`**: Scales peak absolute amplitude to $0.90$ with a $+20\text{ dB}$ ($10\times$) gain limiter cap, boosting quiet speech audio without amplifying noise floor in silent recordings.
   * **`RMS_TARGET`**: Targets a calibrated RMS level (e.g. $-20\text{ dBFS}$) with a $+20\text{ dB}$ gain cap and a $0.95$ ceiling peak limiter to prevent digital clipping.
   * Driven by `BenchConfig.normalize` and feature flag `preprocess_normalize`.

### 3.3 Inference-Stage Audio Optimizers (`AudioContextCalculator.kt` & Native VAD)
1. **Dynamic Audio Context Reduction (`AudioContextCalculator.kt`, E4.6)**:
   * By default, Whisper allocates a full 30-second context window ($1500$ encoder positions at 50 positions/sec).
   * For short audio clips ($\le 30\text{ s}$), full context calculation wastes quadratic self-attention computation and memory bandwidth on padded zero-frames.
   * `AudioContextCalculator` computes $\text{audio\_ctx} = \lceil (\text{duration} \times 50) / 32 \rceil \times 32$ (capped at $1500$, 32-element aligned).
   * Overrides `params.audio_ctx` natively in `whisper.cpp` via `WhisperEngine.kt` and `jni_bridge.cpp`, accelerating encoder inference on short clips without altering longer recordings.
2. **Silero VAD + Window Packing & Timestamp Remapping (E4.5)**:
   * Leverages built-in Silero VAD in `whisper.cpp` (`params.vad = true` and `params.vad_model_path`) to detect speech boundaries and pack non-speech intervals out of the audio stream.
   * Automatically bypasses Whisper decoding and returns an empty transcript if no speech is detected in the input audio.
   * **Full-Chain Timestamp Remapping**: While Whisper maps segment timestamps using `state->vad_mapping_table`, word/token timestamps are mapped back to the original audio timeline via the exported `whisper_map_processed_to_original_time()` native API in `jni_bridge.cpp`, preserving exact word sync during video playback.

---

## 4. Whisper Transcription Manager & Segmenter (`core/whisper`)

### 4.1 Orchestrator State Machine (`TranscriptionManager.kt`)
`TranscriptionManager` executes audio transcription inside a `ForegroundService` container (`TranscriptionForegroundService.kt`), broadcasting progression updates via `StateFlow<TranscriptionState>`:

```
┌─────────────────┐      ┌──────────────┐      ┌──────────────┐      ┌───────────┐
│ ExtractingAudio ├────► │ Transcribing ├────► │  Segmenting  ├────► │ Completed │
└────────┬────────┘      └──────┬───────┘      └──────┬───────┘      └───────────┘
         │                      │                     │
         ▼                      ▼                     ▼
┌────────────────────────────────────────────────────────────────────────────────┐
│                                 Error Handling                                 │
└────────────────────────────────────────────────────────────────────────────────┘
```

### 4.2 Segmenting & Short-Form Optimization (`CaptionSegmenter.kt`)
Raw Whisper output usually returns long sentences or paragraphs. Short-form videos (Reels/Shorts) require 1 to 4 words per frame on vertical screens.

**Segmentation Rules Algorithm**:
1. **Target Chunk Size**: 1 to 4 words per segment.
2. **Line Length Limit**: Maximum 18 characters per line to avoid awkward text truncation.
3. **Pause Thresholding**: If the gap between word $W_n$ and word $W_{n+1}$ exceeds **300ms**, force a segment break regardless of word count.
4. **Punctuation Boundaries**: End of sentence marks (`.`, `?`, `!`, `,`) force an immediate line termination.

---

## 5. Custom Graphics & Caption Engine (`engine/`)

The caption engine converts plain text and timestamps into dynamic, spring-animated vector layouts rendered at 60 FPS.

```
┌─────────────────────────────────────────────────────────────────────────────────┐
│                                CaptionEngine                                    │
└────────┬──────────────────────┬────────────────────────┬────────────────────────┘
         │                      │                        │
         ▼                      ▼                        ▼
┌─────────────────┐    ┌──────────────────┐    ┌──────────────────┐
│  LayoutEngine   │    │   TimingEngine   │    │ AnimationEngine  │
│(Bounds/Wrapping)│    │ (Active Word t)  │    │ (Spring Physics) │
└─────────────────┘    └──────────────────┘    └──────────────────┘
```

### 5.1 Paint & Style Factory (`CaptionPaints.kt` & `PresetFactory.kt`)
* **Text Paint Setup**:
  * `fillPaint`: `Paint(ANTI_ALIAS_FLAG)` with `Paint.Style.FILL`.
  * `strokePaint`: `Paint(ANTI_ALIAS_FLAG)` with `Paint.Style.STROKE`, `strokeJoin = Paint.Join.ROUND`, `strokeCap = Paint.Cap.ROUND`.
  * `shadowPaint`: Configured via `Paint.setShadowLayer(radius, dx, dy, shadowColor)`.
  * `backgroundPaint`: `Paint(ANTI_ALIAS_FLAG)` with rounded corner rectangle parameters (`RectF`, `cornerRadius`).
* **Presets Supported**:
  * **Hormozi**: Bold uppercase font (`Montserrat Black`), vibrant yellow highlight, solid black outline stroke, scale pop animation.
  * **Neon Glow**: Cyberpunk neon cyan text with outer glowing blur and elastic animation.
  * **Vibrant Yellow**: High-contrast yellow and white dual-tone line highlights.
  * **Minimal**: Clean, elegant white text with soft dark drop shadow and subtle fade animation.

### 5.2 Safe-Zone Layout Calculation (`LayoutEngine.kt`)
Calculates safe drawing bounds on mobile screens:
* **Horizontal Safe Margins**: Default 10% side padding (`marginHorizontalRatio = 0.1f`).
* **Vertical Positioning**: Controlled by `positionY` (`0.0f` = Top, `0.5f` = Center, `0.8f` = Bottom).
* **Multi-Line Text Wrapping**:
  * Evaluates total text width using `Paint.measureText()`.
  * If width exceeds `maxWidth = canvasWidth * (1f - 2 * marginHorizontalRatio)`, breaks line at closest word boundary.

### 5.3 Timing Engine & Word Lifecycle (`TimingEngine.kt` & `WordLifecycle.kt`)
Given current playback timestamp $T_{ms}$:
* Locates active `CaptionSegmentEntity` where $Segment.startMs \le T_{ms} \le Segment.endMs$.
* Locates active `CaptionWordEntity` where $Word.startMs \le T_{ms} \le Word.endMs$.
* Computes normalized word animation time:
  $$t_{progress} = \text{clamp}\left(\frac{T_{ms} - Word.startMs}{Word.endMs - Word.startMs}, 0.0, 1.0\right)$$

### 5.4 Physics & Spring Oscillators (`SpringUtils.kt` & `AnimationEngine.kt`)
Animators compute transforms without keyframes using damped harmonic oscillator equations:

$$y(t) = 1 - e^{-\zeta \omega_n t} \left(\cos(\omega_d t) + \frac{\zeta}{\sqrt{1-\zeta^2}} \sin(\omega_d t)\right)$$

Where:
* $\zeta$ = Damping Ratio (e.g. `0.5f` for bouncy, `1.0f` for critically damped).
* $\omega_n$ = Undamped Natural Frequency.
* $\omega_d = \omega_n \sqrt{1 - \zeta^2}$ = Damped Frequency.

#### Active Word Animators
1. **`BounceAnimator`**: Scales word up to `1.25x` and applies vertical spring offset.
2. **`ScalePopAnimator`**: Rapid scale pop (`0.8x` $\rightarrow$ `1.15x` $\rightarrow$ `1.0x`).
3. **`ElasticAnimator`**: Overshooting scale expansion with damped spring oscillation.
4. **`SpringPopAnimator`**: Combined scale pop and $5^\circ$ rotational tilt.
5. **`FlipAnimator`**: 3D X/Y rotation matrix transformation (`Camera.rotateX()`).
6. **`ShakeAnimator`**: High-frequency horizontal/rotational jitter for emphatic words.
7. **`TypeWriterAnimator`**: Character-by-character reveal progress.
8. **`SlideUpAnimator` / `SlideDownAnimator`**: Off-screen translation entry.
9. **`FadeAnimator`**: Alpha opacity interpolation ($0.0 \rightarrow 1.0$).
10. **`NoneAnimator`**: Instant static text render.

---

## 6. Multi-Pass OpenGL Hardware Renderer (`engine/render/`)

For high-performance 60 FPS playback and hardware video export, caption drawing uses an OpenGL ES 3.0 multi-pass pipeline.

```
┌─────────────────────────────────────────────────────────────────────────────────┐
│                           OpenGL ES 3.0 Context (`EglCore.kt`)                  │
└────────────────────────────────────────┬────────────────────────────────────────┘
                                         │
                                         ▼
                               ┌───────────────────┐
                               │ RenderingPipeline │
                               └─────────┬─────────┘
                                         │
        ┌────────────────────────────────┼────────────────────────────────┐
        │                                │                                │
        ▼                                ▼                                ▼
┌───────────────┐              ┌───────────────────┐            ┌──────────────────┐
│BackgroundPass │              │    OutlinePass    │            │   TextFillPass   │
│(Pills/Shadows)│              │  (Text Strokes)   │            │(Active Highlights│
└───────────────┘              └───────────────────┘            └──────────────────┘
```

### 6.1 Multi-Pass Pipeline Breakdown
* **Pass 1: `BackgroundPass`**: Renders rounded rectangle background pills behind active text words or lines onto the target FBO (Framebuffer Object).
* **Pass 2: `OutlinePass`**: Renders expanded text path stroke outlines in a secondary shader pass.
* **Pass 3: `TextFillPass`**: Renders main text fill glyphs, applying color gradients and active word highlight colors.

---

## 7. Video Export & MediaCodec Encoding (`ui/export/`)

Video export renders edited captions and overlays onto source video frames, encoding a final MP4 file via Android hardware codecs.

### 7.1 Pipeline Architecture (`ExportForegroundService.kt`)

```
┌────────────────┐     ┌────────────────┐     ┌─────────────────┐     ┌──────────────┐
│ MediaExtractor ├────►│ MediaCodec     ├────►│ SurfaceTexture  ├────►│ EGL Offscreen│
│ (Source MP4)   │     │ (Decoder)      │     │ (OES Texture)   │     │ Render Thread│
└────────────────┘     └────────────────┘     └─────────────────┘     └──────┬───────┘
                                                                             │
┌────────────────┐     ┌────────────────┐                             │
│ MediaMuxer     │◄────┤ MediaCodec     │◄───────────────────────────────────┘
│ (Output MP4)   │     │ (Encoder H.264)│ (Draw Video Frame + Caption Overlay)
└────────────────┘     └────────────────┘
```

### 7.2 Step-by-Step Export Pipeline
1. **Service Initialization**: Spawns `ExportForegroundService` with notification channel and `WAKE_LOCK`.
2. **Codec Setup**:
   * Creates `MediaExtractor` for source video and audio tracks.
   * Configures `MediaCodec` H.264 video encoder targeting target width/height (e.g. 1080x1920) and high bitrate (~15 Mbps).
   * Obtains encoder input `Surface`.
3. **EGL Context Creation**:
   * Initializes `EglCore` and wraps the encoder input surface with a `WindowSurface`.
   * Creates an OES external texture ID for video decoding.
4. **Frame-by-Frame Processing Loop**:
   * `MediaExtractor` feeds compressed video frames into `MediaCodec` decoder.
   * `Decoder` outputs raw frame to `SurfaceTexture`.
   * `SurfaceTexture.updateTexImage()` binds video frame.
   * `RenderingPipeline` draws video texture pass + `CaptionEngine` vector overlay at exact frame timestamp $T_{pts}$.
   * `windowSurface.setPresentationTime(ptsNanos)` sets Android presentation time.
   * `windowSurface.swapBuffers()` sends composite frame to `MediaCodec` encoder.
5. **Audio Muxing**:
   * Concurrently extracts, transcodes (if necessary), and muxes audio track into output `MediaMuxer`.
6. **Completion**: Writes final file record into `ExportedFileEntity` and clears notification.

---

## 8. Database Schema, DAOs & Repositories (`data/`)

### 8.1 Database Entity Relational Schema (`AppDatabase.kt`)

```
┌──────────────────┐       1:N       ┌──────────────────────┐       1:N       ┌───────────────────┐
│  ProjectEntity   ├────────────────►│ CaptionSegmentEntity ├────────────────►│ CaptionWordEntity │
└────────┬─────────┘                 └──────────────────────┘                 └───────────────────┘
         │
         │ 1:1                       1:N       ┌───────────────────┐
         ├────────────────────────────────────►│ TextOverlayEntity │
         │                                     └───────────────────┘
         │ 1:1
         ├────────────────────────────────────►│ CaptionStyleEntity│
         │                                     └───────────────────┘
         │ 1:N                       1:N       ┌────────────────────┐
         ├────────────────────────────────────►│ ImageOverlayEntity │
         │                                     └────────────────────┘
         │ 1:N                       1:N       ┌────────────────────┐
         └────────────────────────────────────►│ ExportedFileEntity │
                                               └────────────────────┘
```

### 8.2 Entity Definitions

#### 1. `ProjectEntity`
```kotlin
@Entity(
    tableName = "projects",
    foreignKeys = [
        ForeignKey(
            entity = CaptionStyleEntity::class,
            parentColumns = ["id"],
            childColumns = ["activeStyleId"],
            onDelete = ForeignKey.SET_NULL
        )
    ],
    indices = [Index(value = ["activeStyleId"])]
)
data class ProjectEntity(
    @PrimaryKey val id: String,
    val title: String,
    val originalVideoUri: String,
    val workingVideoPath: String,
    val audioPath: String? = null,
    val thumbnailPath: String? = null,
    val videoDurationMs: Long,
    val videoWidth: Int,
    val videoHeight: Int,
    val videoRotation: Int = 0,
    val videoFps: Float,
    val status: ProjectStatus = ProjectStatus.IMPORTED,
    val activeStyleId: String? = null,
    val hasVisitedCaptionEditor: Boolean = false,
    val createdAt: Long,
    val updatedAt: Long,
    val exportedVideoPath: String? = null,
    val transcriptionLanguage: String? = "en",
    val transcribedWithModelId: String? = null,
    val facelessBackgroundType: String? = null,
    val facelessBackgroundValue: String? = null,
    val initialPrompt: String? = null,
    val creationMode: CreationMode = CreationMode.ADVANCED
)
```

#### 2. `CaptionSegmentEntity`
```kotlin
@Entity(
    tableName = "caption_segments",
    foreignKeys = [
        ForeignKey(
            entity = ProjectEntity::class,
            parentColumns = ["id"],
            childColumns = ["projectId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("projectId")]
)
data class CaptionSegmentEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val projectId: String,
    val startMs: Long,
    val endMs: Long,
    val text: String,
    val sequenceIndex: Int
)
```

#### 3. `CaptionWordEntity`
```kotlin
@Entity(
    tableName = "caption_words",
    foreignKeys = [
        ForeignKey(
            entity = CaptionSegmentEntity::class,
            parentColumns = ["id"],
            childColumns = ["segmentId"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = ProjectEntity::class,
            parentColumns = ["id"],
            childColumns = ["projectId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("segmentId"), Index("projectId")]
)
data class CaptionWordEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val segmentId: String,
    val projectId: String,
    val word: String,
    val startMs: Long,
    val endMs: Long,
    val confidence: Float = 1.0f
)
```

#### 4. `CaptionStyleEntity`
```kotlin
@Entity(
    tableName = "caption_styles",
    foreignKeys = [
        ForeignKey(
            entity = ProjectEntity::class,
            parentColumns = ["id"],
            childColumns = ["projectId"],
            onDelete = ForeignKey.CASCADE
        )
    ]
)
data class CaptionStyleEntity(
    @PrimaryKey val projectId: String,
    val fontFamily: String = "Montserrat",
    val fontSize: Float = 28f,
    val primaryTextColor: Int = 0xFFFFFFFF.toInt(),
    val secondaryTextColor: Int = 0xFFE0E0E0.toInt(),
    val highlightTextColor: Int = 0xFFFFD700.toInt(),
    val outlineColor: Int = 0xFF000000.toInt(),
    val outlineWidth: Float = 4f,
    val shadowColor: Int = 0x80000000.toInt(),
    val shadowRadius: Float = 8f,
    val shadowOffsetX: Float = 2f,
    val shadowOffsetY: Float = 4f,
    val activeWordAnimation: String = "BOUNCE",
    val displayMode: String = "WORD_BY_WORD",
    val positionY: Float = 0.8f
)
```

#### 5. `TextOverlayEntity` & `ImageOverlayEntity`
Stores user stickers and graphical text overlays with `startMs`, `endMs`, position (`x`, `y`), scale, and rotation angle.

#### 6. `ExportedFileEntity`
Logs output MP4 files with file size, resolution, and creation timestamp.

---

## 9. UI Screens, Navigation & State Management (`ui/`)

Navigation uses Jetpack Navigation Compose with type-safe `@Serializable` routes (`Screen.kt` & `NavGraph.kt`).

```
                              ┌──────────────────┐
                              │ Screen.Onboarding│
                              └────────┬─────────┘
                                       │
                                       ▼
                             ┌───────────────────┐
                             │Screen.SetupLanguage│
                             └─────────┬─────────┘
                                       │
                                       ▼
                             ┌───────────────────┐
                             │Screen.SetupQuality│
                             └─────────┬─────────┘
                                       │
                                       ▼
                                ┌─────────────┐
                                │ Screen.Home │
                                └──────┬──────┘
                                       │
            ┌──────────────────────────┼──────────────────────────┬──────────────────────────┐
            ▼                          ▼                          ▼                          ▼
   ┌──────────────────┐       ┌─────────────────┐        ┌─────────────────┐        ┌─────────────────┐
   │Screen.SmartRecord│       │Screen.Processing│        │Screen.VideoEditor│       │ Screen.Settings │
   └────────┬─────────┘       └────────┬────────┘        └────────┬────────┘        └─────────────────┘
            │                          │                          │
            └────────────────────────► │                          ▼
                                       │                 ┌──────────────────┐
                                       ▼                 │  Screen.Export   │
                              ┌────────────────────┐     └──────────────────┘
                              │Screen.CaptionEditor│
                              └────────────────────┘
```

### Screen ViewModel Architecture

1. **`HomeViewModel`**:
   * Observes `ProjectRepository.getAllProjects()`.
   * Manages video import routines (`importVideo` / `importVideoQuick`).
2. **`ProcessingViewModel`**:
   * Drives audio extraction, transcription foreground service binding, progress polling, and error recovery.
   * **Long-Video Guard Interception (`VideoLengthGuard.kt` & `LongVideoWarningDialog.kt`)**:
     * Intercepts videos exceeding 10 minutes (`WARN`) and 30 minutes (`STRONG_WARN`) before model loading or transcription begins.
     * Evaluates device class, model tier, and window count ($windows = \lceil \text{duration} / 30\text{s} \rceil$) to estimate processing duration.
     * Surfaces `LongVideoWarningDialog` with 4 actionable user choices: Continue Anyway, Choose a Faster Model (redirects to Model Picker), Trim First in Editor (redirects to Video Editor timeline), and Cancel/Cleanup.
3. **`EditorViewModel` & `SharedPlayerViewModel`**:
   * **`SharedPlayerViewModel`**: Scoped to `ProjectEditorGraph`, maintaining a single ExoPlayer instance across Video Editor and Style tabs to avoid player re-instantiation stutter.
   * **`HistoryManager.kt`**: Implements undo/redo state stacks for caption styling and text edits.
   * **`OverlayManager.kt`**: Handles touch drag/pinch-scale positioning for image/text overlays.
4. **`CaptionEditorViewModel`**:
   * Provides fine-grained word timestamp editing, word splitting, merging, and word insertion.
5. **`ExportViewModel`**:
   * Binds to `ExportForegroundService`, streaming progress percentage and navigating to `ExportHistoryScreen` upon completion.
6. **`CameraRecorderViewModel` & `SmartRecorderScreen`**:
   * Uses CameraX `VideoCapture<Recorder>` with a 16:9 `ResolutionSelector` aspect ratio strategy matching preview framing to recorded video output.
   * Dynamic camera lens switching (`LaunchedEffect(previewView, cameraSelector, lifecycleOwner)`) via top control bar toggle, bottom controls row flip button, and double-tap gesture on the live preview surface.
   * Lifecycle-aware recording safety (`DisposableEffect(lifecycleOwner)` observing `ON_PAUSE`/`ON_STOP`) to cleanly finalize active recordings when navigating away or backgrounding the app.
   * Display rotation matching (`previewView.display?.rotation`) on `Preview` and `VideoCapture`.
   * Enforces a 3-minute max recording cap, near-limit warning badge, review overlay, and project creation import pipeline.

---

## 10. Hardware Benchmarking & Model Recommendation (`core/device/`)

To prevent Out-Of-Memory (OOM) crashes on low-end devices, `DeviceCapabilityUseCase` and `ModelRecommendationUseCase` evaluate hardware specs before recommending GGML Whisper models:

### Benchmark & Recommendation Threshold Logic
* **RAM Memory Thresholds**:
  * `< 3,000 MB RAM`: Recommends `tiny.en` (~77 MB) for English content, or `base` for non-English content.
  * `3,000 MB – 6,000 MB RAM`: Recommends `base.en` (~148 MB) for English, or `base` for non-English content.
  * `≥ 6,000 MB RAM`: Recommends `small.en` / `small` (~487 MB) as higher-accuracy option.
* **Language & Model Compatibility Guard (`ModelRecommendationUseCase.isCompatible`)**:
  * **English-Only Models (`tiny.en`, `base.en`, `small.en`)**: Restricted strictly to English and Hinglish (where `whisperCode` maps to `"en"`). Selecting `"auto"` or non-English languages (e.g. `"hi"`, `"es"`) with English-only models is blocked at recommendation time and in `TranscriptionManager` / `ProcessingViewModel`.
  * **Multilingual & Language-Fine-Tuned Models**: Compatible across all languages or their specific fine-tuned language targets.
* **Hinglish Model Recommendation & Routing**:
  * **Hinglish (`hinglish`)**: Recommends `hi.hinglish.swift` (~57 MB, Q5_1 quantized GGML build) across hardware profiles to ensure lightweight, fast Latin/Roman script generation (*"Kal office mein meeting hai"*).
  * **Onboarding Model Tiering**: `OnboardingModelTierMapper` categorizes Hinglish models into:
    * **Fast & Light (Recommended)**: `hi.hinglish.swift` (57 MB)
    * **Standard**: `hi.hinglish.q5` (547 MB)
    * **Pro Quality**: `hi.hinglish.q8` (834 MB)
* **Dynamic Core & Thermal Thread Policy (`ThreadPolicy.kt`, E5.2)**:
  * Parses `CpuCapabilityInfo.cpuParts` to count ARM big/performance cores (e.g., Cortex-A73/A78/A710–A725/X-series), setting base worker threads to $\min(\text{bigCores}, 4)$ to avoid thread-barrier stalls on slow efficiency cores while leaving OS/UI headroom.
  * Falls back to core-count heuristics when `cpuParts` is unavailable (`>=8` cores $\to 4$, `>=6` cores $\to 2$, else `coreCount`).
  * Dynamically scales down threads during thermal throttling (`PowerManager.THERMAL_STATUS_*`: Light $-1$, Moderate $/2$, Severe+ $\to 1$), and honors explicit benchmark/user `threadOverride` unless severely throttled.
* **Telemetry & Crash Diagnostics (`TxAnalytics`)**:
  * Records detailed per-run telemetry (`tx_run`), device capability info (`tx_device`), and model download performance (`model_download`) via Firebase Analytics.
  * Sets Crashlytics custom keys (`model_id`, `threads`, `window_count`, `cpu_variant`) and logs non-fatal `slow_transcription` events for runs with high RTF.
  * Tracks `model_load`, `audio_extraction`, and `whisper_transcribe` performance traces via Firebase Performance Monitoring.

---

## 11. Hilt Dependency Injection Architecture (`di/`)

Hilt manages singleton dependency graph scopes across the app:

* **`AppModule.kt`**:
  * `@Provides @Singleton fun provideApplicationContext(@ApplicationContext context: Context): Context`
  * Provides `FileStorageManager`, `DeviceCapabilityUseCase`, `MediaProcessor`.
* **`DatabaseModule.kt`**:
  * `@Provides @Singleton fun provideAppDatabase(@ApplicationContext context: Context): AppDatabase`
  * Provides `ProjectDao`, `CaptionSegmentDao`, `CaptionWordDao`, `CaptionStyleDao`, `TextOverlayDao`, `ImageOverlayDao`, `ExportedFileEntityDao`.
* **`WhisperModule.kt`**:
  * `@Provides @Singleton fun provideWhisperEngine(context: Context): WhisperEngine`
  * Provides `TranscriptionManager`.
