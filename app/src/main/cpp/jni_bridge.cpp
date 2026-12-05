#include <jni.h>
#include <string>
#include <vector>
#include <algorithm>
#include <atomic>
#include <android/log.h>
#include "whisper.h"

#define TAG "WhisperJNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO,  TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

static std::atomic<bool> g_abort_flag{false};

static bool android_whisper_abort_callback(void * /*user_data*/) {
    return g_abort_flag.load();
}

// NOTE: The static g_ctx global has been removed.
// The whisper_context pointer is now returned as a jlong (64-bit handle) by
// loadModel() and passed back into every subsequent JNI call by the Kotlin
// layer (WhisperEngine.kt).  This eliminates the static-global race condition
// that could cause segfaults during model switches or concurrent access.

struct ProgressCallbackContext {
    JavaVM* jvm;
    jobject listener;
    jmethodID onProgress;

    ProgressCallbackContext(JNIEnv* env, jobject lst) : jvm(nullptr), listener(nullptr), onProgress(nullptr) {
        env->GetJavaVM(&jvm);
        if (lst) {
            listener = env->NewGlobalRef(lst);
            jclass clazz = env->GetObjectClass(lst);
            if (clazz) {
                onProgress = env->GetMethodID(clazz, "onProgress", "(I)V");
                if (env->ExceptionCheck()) { env->ExceptionClear(); }
                env->DeleteLocalRef(clazz);
            }
        }
    }

    ~ProgressCallbackContext() {
        if (listener && jvm) {
            JNIEnv* env = nullptr;
            jint rc = jvm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6);
            if (rc == JNI_OK) {
                env->DeleteGlobalRef(listener);
            } else if (rc == JNI_EDETACHED) {
                // Inference ran on a thread that got detached (e.g. after cancellation).
                // Temporarily attach so we can release the global ref — otherwise it leaks.
                if (jvm->AttachCurrentThread(&env, nullptr) == JNI_OK) {
                    env->DeleteGlobalRef(listener);
                    jvm->DetachCurrentThread();
                }
            }
            listener = nullptr;
        }
    }
};

struct SegmentCallbackContext {
    JavaVM* jvm;
    jobject listener;
    jmethodID onSegment;

    SegmentCallbackContext(JNIEnv* env, jobject lst) : jvm(nullptr), listener(nullptr), onSegment(nullptr) {
        env->GetJavaVM(&jvm);
        if (lst) {
            listener = env->NewGlobalRef(lst);
            jclass clazz = env->GetObjectClass(lst);
            if (clazz) {
                onSegment = env->GetMethodID(clazz, "onSegment", "([BJJ)V");
                if (env->ExceptionCheck()) { env->ExceptionClear(); }
                env->DeleteLocalRef(clazz);
            }
        }
    }

    ~SegmentCallbackContext() {
        if (listener && jvm) {
            JNIEnv* env = nullptr;
            jint rc = jvm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6);
            if (rc == JNI_OK) {
                env->DeleteGlobalRef(listener);
            } else if (rc == JNI_EDETACHED) {
                if (jvm->AttachCurrentThread(&env, nullptr) == JNI_OK) {
                    env->DeleteGlobalRef(listener);
                    jvm->DetachCurrentThread();
                }
            }
            listener = nullptr;
        }
    }
};

static void android_whisper_progress_callback(struct whisper_context * /*ctx*/, struct whisper_state * /*state*/, int progress, void * user_data) {
    if (!user_data) return;
    auto* cb = static_cast<ProgressCallbackContext*>(user_data);
    if (!cb->listener || !cb->onProgress) return;

    JNIEnv * env = nullptr;
    if (cb->jvm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) == JNI_OK) {
        env->CallVoidMethod(cb->listener, cb->onProgress, (jint)progress);
        env->ExceptionClear();
    }
}

static void android_whisper_new_segment_callback(struct whisper_context * /*ctx*/, struct whisper_state * state, int n_new, void * user_data) {
    if (!user_data) return;
    auto* cb = static_cast<SegmentCallbackContext*>(user_data);
    if (!cb->listener || !cb->onSegment) return;

    JNIEnv * env = nullptr;
    if (cb->jvm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK) {
        return;
    }

    int total = whisper_full_n_segments_from_state(state);
    for (int i = total - n_new; i < total; i++) {
        const char * text = whisper_full_get_segment_text_from_state(state, i);
        if (text == nullptr) continue;

        int64_t t0 = whisper_full_get_segment_t0_from_state(state, i);
        int64_t t1 = whisper_full_get_segment_t1_from_state(state, i);

        auto len = static_cast<jsize>(strlen(text));
        jbyteArray jtext = env->NewByteArray(len);
        if (jtext != nullptr) {
            env->SetByteArrayRegion(jtext, 0, len, reinterpret_cast<const jbyte*>(text));
            env->CallVoidMethod(cb->listener, cb->onSegment, jtext, (jlong)(t0 * 10), (jlong)(t1 * 10));
            env->ExceptionClear();
            env->DeleteLocalRef(jtext);
        }
    }
}

extern "C" {

// ---------------------------------------------------------------------------
// loadModel — initialises whisper and returns an opaque jlong handle.
// Returns 0L on failure so Kotlin can treat 0 as "not loaded".
// ---------------------------------------------------------------------------
JNIEXPORT jlong JNICALL
Java_com_dipdev_aiautocaptioner_core_whisper_WhisperEngine_loadModel(
        JNIEnv * env, jobject, jstring model_path_str, jboolean flash_attn) {

    const char * model_path = env->GetStringUTFChars(model_path_str, nullptr);
    bool use_flash_attn = (flash_attn == JNI_TRUE);
    LOGI("Loading model from: %s (flash_attn=%s)", model_path, use_flash_attn ? "true" : "false");

    whisper_context_params params = whisper_context_default_params();
    params.use_gpu    = false;
    params.flash_attn = use_flash_attn;

    whisper_context * ctx = whisper_init_from_file_with_params(model_path, params);
    env->ReleaseStringUTFChars(model_path_str, model_path);

    if (ctx == nullptr) {
        LOGE("Failed to load model!");
        return 0L;
    }

    LOGI("Model loaded successfully");
    return reinterpret_cast<jlong>(ctx);
}

// ---------------------------------------------------------------------------
// transcribe — plain text transcription (no timestamps).

// transcribeWithTimestamps — returns word|startMs|endMs|confidence entries.
//
// FIX: Each NewStringUTF() call consumes a JNI local reference slot.
// The JVM enforces a hard cap of 512 local refs per native call frame.
// On long videos this overflows and crashes the app.
// Fix: call DeleteLocalRef immediately after SetObjectArrayElement so the
// slot is reclaimed within the same loop iteration.
// ---------------------------------------------------------------------------
JNIEXPORT jbyteArray JNICALL
Java_com_dipdev_aiautocaptioner_core_whisper_WhisperEngine_transcribeWithTimestamps(
        JNIEnv * env, jobject, jlong handle, jfloatArray audio_data, jstring lang_str, jboolean translate_to_english, jint n_threads, jint audio_ctx, jfloat temperature_inc, jint beam_size, jfloat entropy_thold, jfloat logprob_thold, jfloat no_speech_thold, jboolean vad_enabled, jstring vad_model_path_str, jstring initial_prompt, jobject listener, jobject segmentListener) {

    auto * ctx = reinterpret_cast<whisper_context *>(handle);
    if (ctx == nullptr) {
        LOGE("transcribeWithTimestamps called with null handle!");
        return nullptr;
    }

    const char * lang = nullptr;
    if (lang_str != nullptr) {
        lang = env->GetStringUTFChars(lang_str, nullptr);
    }

    const char * prompt = nullptr;
    if (initial_prompt != nullptr) {
        prompt = env->GetStringUTFChars(initial_prompt, nullptr);
    }

    const char * vad_model_path = nullptr;
    if (vad_model_path_str != nullptr) {
        vad_model_path = env->GetStringUTFChars(vad_model_path_str, nullptr);
    }

    jsize n_samples   = env->GetArrayLength(audio_data);
    jfloat * samples  = env->GetFloatArrayElements(audio_data, nullptr);
    if (samples == nullptr) {
        if (lang != nullptr) env->ReleaseStringUTFChars(lang_str, lang);
        if (prompt != nullptr) env->ReleaseStringUTFChars(initial_prompt, prompt);
        if (vad_model_path != nullptr) env->ReleaseStringUTFChars(vad_model_path_str, vad_model_path);
        return nullptr;
    }

    g_abort_flag.store(false);

    bool use_beam_search = ((int) beam_size > 1);
    whisper_full_params params = whisper_full_default_params(
            use_beam_search ? WHISPER_SAMPLING_BEAM_SEARCH : WHISPER_SAMPLING_GREEDY);
    params.n_threads        = (int) n_threads;
    params.temperature      = 0.0f;
    if (temperature_inc >= 0.0f) {
        params.temperature_inc = (float) temperature_inc;
    }
    if (use_beam_search) {
        params.beam_search.beam_size = (int) beam_size;
    }
    params.greedy.best_of   = 1;
    params.entropy_thold    = (float) entropy_thold;
    params.logprob_thold    = (float) logprob_thold;
    params.no_speech_thold  = (float) no_speech_thold;
    if (audio_ctx > 0) {
        params.audio_ctx    = (int) audio_ctx;
    }
    if (vad_enabled == JNI_TRUE && vad_model_path != nullptr && strlen(vad_model_path) > 0) {
        params.vad            = true;
        params.vad_model_path = vad_model_path;
        LOGI("VAD enabled with model: %s", vad_model_path);
    }
    params.language         = lang;
    params.translate        = translate_to_english == JNI_TRUE;
    params.print_special    = false;
    params.print_progress   = false;
    params.print_realtime   = false;
    params.print_timestamps = true;
    params.token_timestamps = true;
    params.max_len          = 0;
    params.abort_callback   = android_whisper_abort_callback;
    params.abort_callback_user_data = nullptr;

    if (prompt != nullptr) {
        params.initial_prompt       = prompt;
        params.carry_initial_prompt = true;
    }

    ProgressCallbackContext* cb_ctx = nullptr;
    SegmentCallbackContext* seg_ctx = nullptr;
    try {
        if (listener != nullptr) {
            cb_ctx = new ProgressCallbackContext(env, listener);
            params.progress_callback = android_whisper_progress_callback;
            params.progress_callback_user_data = cb_ctx;
        }

        if (segmentListener != nullptr) {
            seg_ctx = new SegmentCallbackContext(env, segmentListener);
            params.new_segment_callback = android_whisper_new_segment_callback;
            params.new_segment_callback_user_data = seg_ctx;
        }
    } catch (...) {
        LOGE("Failed to allocate callback contexts");
    }

    int result = whisper_full(ctx, params, samples, (int) n_samples);

    delete cb_ctx;
    delete seg_ctx;

    env->ReleaseFloatArrayElements(audio_data, samples, JNI_ABORT);
    if (lang != nullptr) {
        env->ReleaseStringUTFChars(lang_str, lang);
    }
    if (prompt != nullptr) {
        env->ReleaseStringUTFChars(initial_prompt, prompt);
    }
    if (vad_model_path != nullptr) {
        env->ReleaseStringUTFChars(vad_model_path_str, vad_model_path);
    }

    if (result != 0) {
        LOGE("Transcription failed: %d", result);
        return nullptr;
    }

    const int n_segments = whisper_full_n_segments(ctx);
    const whisper_token eot_id = whisper_token_eot(ctx);

    std::string text_result;
    std::string cur_word;
    long  word_t0_ms   = -1;
    long  word_t1_ms   = -1;
    float word_conf_sum = 0.0f;
    int   word_tok_cnt  = 0;

    auto flush_word = [&]() {
        if (cur_word.empty() || word_t0_ms < 0) return;

        // Trim leading whitespace
        size_t s = cur_word.find_first_not_of(" \t\n\r");
        if (s == std::string::npos) return;
        std::string trimmed = cur_word.substr(s);
        size_t e = trimmed.find_last_not_of(" \t\n\r");
        if (e != std::string::npos) trimmed = trimmed.substr(0, e + 1);

        // Replace any newlines or tabs with spaces to prevent breaking the IPC format
        std::replace(trimmed.begin(), trimmed.end(), '\n', ' ');
        std::replace(trimmed.begin(), trimmed.end(), '\t', ' ');

        if (trimmed.empty()) return;
        if (trimmed.front() == '[' && trimmed.back() == ']') return;

        float avg_conf = word_tok_cnt > 0 ? word_conf_sum / static_cast<float>(word_tok_cnt) : 1.0f;
        text_result += trimmed + "\t" + std::to_string(word_t0_ms) + "\t"
                     + std::to_string(word_t1_ms) + "\t" + std::to_string(avg_conf) + "\n";
    };

    for (int i = 0; i < n_segments; i++) {
        const int n_tokens = whisper_full_n_tokens(ctx, i);

        for (int j = 0; j < n_tokens; j++) {
            const whisper_token_data td = whisper_full_get_token_data(ctx, i, j);

            if (td.id >= eot_id) continue;

            const char * tok_text = whisper_full_get_token_text(ctx, i, j);
            if (!tok_text) continue;

            std::string tok(tok_text);
            if (tok.empty()) continue;

            // A space or tab at the boundary signals a new word.
            bool starts_with_space = !tok.empty() && (tok.front() == ' ' || tok.front() == '\t' || tok.front() == '\n');
            bool prev_ends_with_space = !cur_word.empty() && (cur_word.back() == ' ' || cur_word.back() == '\t' || cur_word.back() == '\n');

            if (!cur_word.empty() && (starts_with_space || prev_ends_with_space)) {
                flush_word();
                cur_word.clear();
                word_t0_ms = word_t1_ms = -1;
                word_conf_sum = 0.0f;
                word_tok_cnt  = 0;
            }

            cur_word += tok;
            int64_t token_t0 = td.t0 >= 0 ? whisper_map_processed_to_original_time(ctx, td.t0) : -1;
            int64_t token_t1 = td.t1 >= 0 ? whisper_map_processed_to_original_time(ctx, td.t1) : -1;

            if (word_t0_ms < 0) {
                if (token_t0 >= 0) {
                    word_t0_ms = static_cast<long>(token_t0 * 10);
                } else {
                    word_t0_ms = static_cast<long>(whisper_full_get_segment_t0(ctx, i) * 10);
                }
            }
            if (token_t1 >= 0) {
                word_t1_ms = static_cast<long>(token_t1 * 10);
            } else {
                word_t1_ms = static_cast<long>(whisper_full_get_segment_t1(ctx, i) * 10);
            }
            word_conf_sum += td.p;
            word_tok_cnt++;
        }
        
        // Flush at the end of each segment to prevent cross-segment word merging
        flush_word();
        cur_word.clear();
        word_t0_ms = word_t1_ms = -1;
        word_conf_sum = 0.0f;
        word_tok_cnt  = 0;
    }

    LOGI("Total segments: %d", n_segments);

    auto len = static_cast<jsize>(text_result.size());
    jbyteArray jBytes = env->NewByteArray(len);
    if (jBytes != nullptr) {
        env->SetByteArrayRegion(jBytes, 0, len, reinterpret_cast<const jbyte*>(text_result.data()));
    }
    return jBytes;
}

// ---------------------------------------------------------------------------
// getDetectedLanguage — returns the language code detected/used by the last
// whisper_full() call.  Useful when language was set to "auto".
// ---------------------------------------------------------------------------
JNIEXPORT jstring JNICALL
Java_com_dipdev_aiautocaptioner_core_whisper_WhisperEngine_getDetectedLanguage(
        JNIEnv * env, jobject, jlong handle) {

    auto * ctx = reinterpret_cast<whisper_context *>(handle);
    if (ctx == nullptr) return nullptr;

    int lang_id = whisper_full_lang_id(ctx);
    if (lang_id < 0) return nullptr;

    const char * lang_str = whisper_lang_str(lang_id);
    if (lang_str == nullptr) return nullptr;

    return env->NewStringUTF(lang_str);
}

// ---------------------------------------------------------------------------
// freeModel — takes the handle, frees the context. Kotlin sets its own
// stored handle to 0L after this call so the pointer is never reused.
// ---------------------------------------------------------------------------
JNIEXPORT void JNICALL
Java_com_dipdev_aiautocaptioner_core_whisper_WhisperEngine_freeModel(
        JNIEnv *, jobject, jlong handle) {
    auto * ctx = reinterpret_cast<whisper_context *>(handle);
    if (ctx != nullptr) {
        whisper_free(ctx);
        LOGI("Model freed");
    }
}

// ---------------------------------------------------------------------------
// getNativeTimings — returns [sample_ms, encode_ms, decode_ms, batchd_ms, prompt_ms]
// ---------------------------------------------------------------------------
JNIEXPORT jfloatArray JNICALL
Java_com_dipdev_aiautocaptioner_core_whisper_WhisperEngine_getNativeTimings(
        JNIEnv * env, jobject, jlong handle) {
    auto * ctx = reinterpret_cast<whisper_context *>(handle);
    if (ctx == nullptr) return nullptr;

    whisper_timings * t = whisper_get_timings(ctx);
    if (t == nullptr) return nullptr;

    jfloatArray jarr = env->NewFloatArray(5);
    if (jarr == nullptr) return nullptr;

    jfloat vals[5] = { t->sample_ms, t->encode_ms, t->decode_ms, t->batchd_ms, t->prompt_ms };
    env->SetFloatArrayRegion(jarr, 0, 5, vals);
    return jarr;
}

// ---------------------------------------------------------------------------
// getSystemInfo — returns compiled native whisper CPU feature info
// ---------------------------------------------------------------------------
JNIEXPORT jstring JNICALL
Java_com_dipdev_aiautocaptioner_core_whisper_WhisperEngine_getSystemInfo(
        JNIEnv * env, jobject) {
    const char * sys_info = whisper_print_system_info();
    if (sys_info == nullptr) return nullptr;
    return env->NewStringUTF(sys_info);
}

// ---------------------------------------------------------------------------
// cancelNativeTranscription — signals the abort_callback to terminate whisper_full
// ---------------------------------------------------------------------------
JNIEXPORT void JNICALL
Java_com_dipdev_aiautocaptioner_core_whisper_WhisperEngine_cancelNativeTranscription(
        JNIEnv *, jobject) {
    g_abort_flag.store(true);
    LOGI("Native transcription cancellation requested");
}

} // extern "C"
