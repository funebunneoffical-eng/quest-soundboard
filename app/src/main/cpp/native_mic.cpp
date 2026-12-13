#include <jni.h>

#include <aaudio/AAudio.h>
#include <shadowhook.h>

#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstdint>
#include <dlfcn.h>
#include <memory>
#include <mutex>
#include <vector>

namespace {

constexpr size_t kMaxStreams = 128;
constexpr size_t kMaxBuilders = 128;

struct Clip {
    int sample_rate;
    int channels;
    int64_t generation;
    std::vector<float> mono;
};

struct BuilderCallback {
    AAudioStreamBuilder* builder = nullptr;
    AAudioStream_dataCallback callback = nullptr;
    void* user_data = nullptr;
};

struct CallbackContext {
    AAudioStream* stream = nullptr;
    AAudioStream_dataCallback callback = nullptr;
    void* user_data = nullptr;
    bool reserved = false;
};

struct StreamCursor {
    AAudioStream* stream = nullptr;
    int64_t generation = INT64_MIN;
    double source_position = 0.0;
};

using ReadFunction = aaudio_result_t (*)(AAudioStream*, void*, int32_t, int64_t);
using SetDataCallbackFunction = void (*)(AAudioStreamBuilder*, AAudioStream_dataCallback, void*);
using OpenStreamFunction = aaudio_result_t (*)(AAudioStreamBuilder*, AAudioStream**);
using CloseStreamFunction = aaudio_result_t (*)(AAudioStream*);
using DeleteBuilderFunction = void (*)(AAudioStreamBuilder*);

std::shared_ptr<const Clip> g_clip;
std::mutex g_builder_mutex;
std::mutex g_stream_mutex;
BuilderCallback g_builders[kMaxBuilders];
CallbackContext g_callbacks[kMaxStreams];
StreamCursor g_cursors[kMaxStreams];
ReadFunction g_original_read = nullptr;
SetDataCallbackFunction g_original_set_callback = nullptr;
OpenStreamFunction g_original_open_stream = nullptr;
CloseStreamFunction g_original_close_stream = nullptr;
DeleteBuilderFunction g_original_delete_builder = nullptr;
void* g_read_stub = nullptr;
void* g_set_callback_stub = nullptr;
void* g_open_stream_stub = nullptr;
void* g_close_stream_stub = nullptr;
void* g_delete_builder_stub = nullptr;
std::atomic<bool> g_initialized{false};

void ReplaceInput(AAudioStream* stream, void* audio_data, int32_t frames) {
    if (stream == nullptr || audio_data == nullptr || frames <= 0
            || AAudioStream_getDirection(stream) != AAUDIO_DIRECTION_INPUT) {
        return;
    }

    std::shared_ptr<const Clip> clip = std::atomic_load(&g_clip);
    if (clip == nullptr || clip->mono.empty()) {
        return;
    }

    const int sample_rate = AAudioStream_getSampleRate(stream);
    const int channels = AAudioStream_getChannelCount(stream);
    const aaudio_format_t format = AAudioStream_getFormat(stream);
    if (sample_rate <= 0 || channels <= 0
            || (format != AAUDIO_FORMAT_PCM_I16 && format != AAUDIO_FORMAT_PCM_FLOAT)) {
        return;
    }

    std::unique_lock<std::mutex> lock(g_stream_mutex, std::try_to_lock);
    if (!lock.owns_lock()) {
        return;
    }
    StreamCursor* cursor = nullptr;
    for (StreamCursor& candidate : g_cursors) {
        if (candidate.stream == stream) {
            cursor = &candidate;
            break;
        }
    }
    if (cursor == nullptr) {
        for (StreamCursor& candidate : g_cursors) {
            if (candidate.stream == nullptr) {
                candidate.stream = stream;
                cursor = &candidate;
                break;
            }
        }
    }
    if (cursor == nullptr) {
        return;
    }
    if (cursor->generation != clip->generation) {
        cursor->generation = clip->generation;
        cursor->source_position = 0.0;
    }

    const double step = static_cast<double>(clip->sample_rate) / sample_rate;
    for (int32_t frame = 0; frame < frames && cursor->source_position < clip->mono.size(); ++frame) {
        const size_t first = static_cast<size_t>(cursor->source_position);
        const size_t second = std::min(first + 1, clip->mono.size() - 1);
        const float fraction = static_cast<float>(cursor->source_position - first);
        const float sample = clip->mono[first] + (clip->mono[second] - clip->mono[first]) * fraction;

        for (int channel = 0; channel < channels; ++channel) {
            const size_t output_index = static_cast<size_t>(frame) * channels + channel;
            if (format == AAUDIO_FORMAT_PCM_I16) {
                auto* output = static_cast<int16_t*>(audio_data);
                const float scaled = std::max(-1.0f, std::min(1.0f, sample)) * 32767.0f;
                output[output_index] = static_cast<int16_t>(std::lrintf(scaled));
            } else {
                static_cast<float*>(audio_data)[output_index] = sample;
            }
        }
        cursor->source_position += step;
    }
}

aaudio_result_t HookedRead(AAudioStream* stream, void* buffer, int32_t frames, int64_t timeout) {
    const aaudio_result_t result = g_original_read(stream, buffer, frames, timeout);
    if (result > 0) {
        ReplaceInput(stream, buffer, result);
    }
    return result;
}

aaudio_data_callback_result_t HookedDataCallback(
        AAudioStream* stream, void* user_data, void* audio_data, int32_t frames) {
    auto* context = static_cast<CallbackContext*>(user_data);
    if (context == nullptr) {
        return AAUDIO_CALLBACK_RESULT_STOP;
    }
    if (!context->reserved) {
        return AAUDIO_CALLBACK_RESULT_STOP;
    }
    AAudioStream_dataCallback callback = context->callback;
    void* callback_user_data = context->user_data;
    ReplaceInput(stream, audio_data, frames);
    if (callback == nullptr) {
        return AAUDIO_CALLBACK_RESULT_STOP;
    }
    return callback(stream, callback_user_data, audio_data, frames);
}

void HookedSetDataCallback(
        AAudioStreamBuilder* builder, AAudioStream_dataCallback callback, void* user_data) {
    if (g_original_set_callback == nullptr) {
        return;
    }
    {
        std::lock_guard<std::mutex> lock(g_builder_mutex);
        BuilderCallback* slot = nullptr;
        for (BuilderCallback& candidate : g_builders) {
            if (candidate.builder == builder) {
                slot = &candidate;
                break;
            }
        }
        if (slot == nullptr) {
            for (BuilderCallback& candidate : g_builders) {
                if (candidate.builder == nullptr) {
                    slot = &candidate;
                    break;
                }
            }
        }
        if (slot != nullptr) {
            slot->builder = builder;
            slot->callback = callback;
            slot->user_data = user_data;
        }
    }
    g_original_set_callback(builder, callback, user_data);
}

void HookedDeleteBuilder(AAudioStreamBuilder* builder) {
    g_original_delete_builder(builder);
    std::lock_guard<std::mutex> lock(g_builder_mutex);
    for (BuilderCallback& candidate : g_builders) {
        if (candidate.builder == builder) {
            candidate = BuilderCallback{};
        }
    }
}

aaudio_result_t HookedOpenStream(AAudioStreamBuilder* builder, AAudioStream** stream) {
    BuilderCallback callback;
    {
        std::lock_guard<std::mutex> lock(g_builder_mutex);
        for (BuilderCallback& candidate : g_builders) {
            if (candidate.builder == builder) {
                callback = candidate;
                break;
            }
        }
    }

    CallbackContext* context = nullptr;
    if (callback.callback != nullptr) {
        std::lock_guard<std::mutex> lock(g_stream_mutex);
        for (CallbackContext& candidate : g_callbacks) {
            if (!candidate.reserved) {
                context = &candidate;
                context->reserved = true;
                context->callback = callback.callback;
                context->user_data = callback.user_data;
                break;
            }
        }
    }

    if (context != nullptr) {
        g_original_set_callback(builder, HookedDataCallback, context);
    }
    const aaudio_result_t result = g_original_open_stream(builder, stream);
    if (context != nullptr) {
        g_original_set_callback(builder, callback.callback, callback.user_data);
        if (result == AAUDIO_OK && stream != nullptr && *stream != nullptr) {
            std::lock_guard<std::mutex> lock(g_stream_mutex);
            context->stream = *stream;
        } else {
            std::lock_guard<std::mutex> lock(g_stream_mutex);
            *context = CallbackContext{};
        }
    }
    return result;
}

aaudio_result_t HookedCloseStream(AAudioStream* stream) {
    const aaudio_result_t result = g_original_close_stream(stream);
    std::lock_guard<std::mutex> lock(g_stream_mutex);
    for (StreamCursor& cursor : g_cursors) {
        if (cursor.stream == stream) {
            cursor = StreamCursor{};
        }
    }
    for (CallbackContext& context : g_callbacks) {
        if (context.stream == stream) {
            context = CallbackContext{};
        }
    }
    return result;
}

int InstallHook(const char* symbol, void* replacement, void** original, void** stub) {
    *stub = shadowhook_hook_sym_name(
            "libaaudio.so", symbol, replacement, original);
    return *stub != nullptr ? 1 : 0;
}

}  // namespace

extern "C" JNIEXPORT jint JNICALL
Java_com_funebunne_questsoundboard_NativeMicBridge_nativeInit(JNIEnv*, jclass) {
    bool expected = false;
    if (!g_initialized.compare_exchange_strong(expected, true)) {
        return (g_read_stub != nullptr ? 1 : 0)
                | (g_set_callback_stub != nullptr && g_open_stream_stub != nullptr ? 2 : 0);
    }

    if (shadowhook_init(SHADOWHOOK_MODE_SHARED, false) != 0) {
        return 0;
    }
    if (dlopen("libaaudio.so", RTLD_NOW) == nullptr) {
        return 0;
    }

    int hooks = 0;
    hooks |= InstallHook("AAudioStream_read", reinterpret_cast<void*>(HookedRead),
                         reinterpret_cast<void**>(&g_original_read), &g_read_stub);
    const int set_callback = InstallHook(
            "AAudioStreamBuilder_setDataCallback",
            reinterpret_cast<void*>(HookedSetDataCallback),
            reinterpret_cast<void**>(&g_original_set_callback), &g_set_callback_stub);
    const int open_stream = InstallHook(
            "AAudioStreamBuilder_openStream",
            reinterpret_cast<void*>(HookedOpenStream),
            reinterpret_cast<void**>(&g_original_open_stream), &g_open_stream_stub);
    if (set_callback && open_stream) {
        hooks |= 2;
    }
    if (set_callback && open_stream) {
        InstallHook("AAudioStream_close", reinterpret_cast<void*>(HookedCloseStream),
                    reinterpret_cast<void**>(&g_original_close_stream), &g_close_stream_stub);
        InstallHook("AAudioStreamBuilder_delete", reinterpret_cast<void*>(HookedDeleteBuilder),
                    reinterpret_cast<void**>(&g_original_delete_builder), &g_delete_builder_stub);
    }
    return hooks;
}

extern "C" JNIEXPORT void JNICALL
Java_com_funebunne_questsoundboard_NativeMicBridge_nativeSetClip(
        JNIEnv* env, jclass, jbyteArray pcm, jint sample_rate, jint channels, jlong generation) {
    if (pcm == nullptr || sample_rate < 8000 || sample_rate > 192000
            || channels < 1 || channels > 2) {
        return;
    }
    const jsize byte_count = env->GetArrayLength(pcm);
    const int bytes_per_frame = channels * 2;
    if (byte_count <= 0 || byte_count > 8 * 1024 * 1024
            || byte_count % bytes_per_frame != 0) {
        return;
    }

    std::vector<jbyte> bytes(static_cast<size_t>(byte_count));
    env->GetByteArrayRegion(pcm, 0, byte_count, bytes.data());
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        return;
    }

    auto clip = std::make_shared<Clip>();
    clip->sample_rate = sample_rate;
    clip->channels = channels;
    clip->generation = generation;
    const size_t frame_count = static_cast<size_t>(byte_count / bytes_per_frame);
    clip->mono.resize(frame_count);
    for (size_t frame = 0; frame < frame_count; ++frame) {
        const size_t offset = frame * static_cast<size_t>(bytes_per_frame);
        const int16_t left = static_cast<int16_t>(
                static_cast<uint16_t>(bytes[offset])
                | (static_cast<uint16_t>(bytes[offset + 1]) << 8));
        if (channels == 1) {
            clip->mono[frame] = static_cast<float>(left) / 32768.0f;
        } else {
            const int16_t right = static_cast<int16_t>(
                    static_cast<uint16_t>(bytes[offset + 2])
                    | (static_cast<uint16_t>(bytes[offset + 3]) << 8));
            clip->mono[frame] = (static_cast<float>(left) + right) / 65536.0f;
        }
    }
    std::atomic_store(&g_clip, std::shared_ptr<const Clip>(std::move(clip)));
}

extern "C" JNIEXPORT void JNICALL
Java_com_funebunne_questsoundboard_NativeMicBridge_nativeStop(JNIEnv*, jclass) {
    std::atomic_store(&g_clip, std::shared_ptr<const Clip>());
}
