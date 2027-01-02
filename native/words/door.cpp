// The door between Kotlin and the prompt helper. Texts travel as UTF-8 bytes, because Java's own form breaks emoji.
#include <android/log.h>
#include <jni.h>

#include <string>

#include "llama.h"
#include "words.h"

namespace {

std::string text(JNIEnv* env, jbyteArray bytes) {
    std::string out(env->GetArrayLength(bytes), '\0');
    env->GetByteArrayRegion(bytes, 0, static_cast<jsize>(out.size()), reinterpret_cast<jbyte*>(out.data()));
    return out;
}

jbyteArray bytes(JNIEnv* env, const std::string& text) {
    jbyteArray out = env->NewByteArray(static_cast<jsize>(text.size()));
    if (out) env->SetByteArrayRegion(out, 0, static_cast<jsize>(text.size()), reinterpret_cast<const jbyte*>(text.data()));
    return out;
}

words::Helper* helper(jlong handle) { return reinterpret_cast<words::Helper*>(handle); }

void note(const char* what, const std::exception& e) { __android_log_print(ANDROID_LOG_ERROR, "graven-words", "%s: %s", what, e.what()); }

}  // namespace

extern "C" {

JNIEXPORT jlong JNICALL Java_run_hexposure_engine_WordsNative_open(JNIEnv* env, jobject, jstring path, jint threads, jint room) {
    // Nothing of what somebody writes goes into the phone's log, only problems.
    llama_log_set([](ggml_log_level level, const char* line, void*) {
        if (level == GGML_LOG_LEVEL_ERROR) __android_log_write(ANDROID_LOG_ERROR, "graven-words", line);
    }, nullptr);
    const char* name = env->GetStringUTFChars(path, nullptr);
    if (!name) return 0;
    const std::string file(name);
    env->ReleaseStringUTFChars(path, name);
    try {
        std::string why;
        words::Helper* made = words::Helper::open(file, threads, room, why);
        if (!made) __android_log_print(ANDROID_LOG_ERROR, "graven-words", "not opened: %s", why.c_str());
        return reinterpret_cast<jlong>(made);
    } catch (const std::exception& e) {
        note("open", e);
        return 0;
    }
}

JNIEXPORT jbyteArray JNICALL Java_run_hexposure_engine_WordsNative_write(JNIEnv* env, jobject, jlong handle, jbyteArray head, jbyteArray tail, jint most, jfloat warmth, jint seed, jfloat sure) {
    try {
        words::Ask ask{text(env, head), text(env, tail), most, warmth, static_cast<uint32_t>(seed), sure};
        bool ok = false;
        const std::string answer = helper(handle)->write(ask, ok);
        return ok ? bytes(env, answer) : nullptr;
    } catch (const std::exception& e) {
        note("write", e);
        return nullptr;
    }
}

JNIEXPORT jbyteArray JNICALL Java_run_hexposure_engine_WordsNative_soFar(JNIEnv* env, jobject, jlong handle) { return bytes(env, helper(handle)->so_far()); }

JNIEXPORT void JNICALL Java_run_hexposure_engine_WordsNative_stop(JNIEnv*, jobject, jlong handle) { helper(handle)->stop(); }

JNIEXPORT void JNICALL Java_run_hexposure_engine_WordsNative_close(JNIEnv*, jobject, jlong handle) { delete helper(handle); }
}
