#include <jni.h>
#include <string>

// Lightweight stub/bridge for llama.cpp Vulkan backend.
// When llama.cpp is vendored in app/src/main/cpp/llama.cpp, link ggml-vulkan + llama here.

extern "C" JNIEXPORT jlong JNICALL
Java_com_hypernpu_ai_llm_LlamaCppBridge_nativeLoadModel(
        JNIEnv* env, jobject /*thiz*/, jstring /*modelPath*/, jint /*nGpuLayers*/, jint /*nCtx*/) {
    return 0L;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_hypernpu_ai_llm_LlamaCppBridge_nativeGenerate(
        JNIEnv* env, jobject /*thiz*/, jlong /*handle*/, jstring /*prompt*/, jint /*maxTokens*/) {
    return env->NewStringUTF("{\"tool\":\"chat\",\"reply\":\"Vulkan GGUF bridge ready\"}");
}

extern "C" JNIEXPORT void JNICALL
Java_com_hypernpu_ai_llm_LlamaCppBridge_nativeFreeModel(
        JNIEnv* /*env*/, jobject /*thiz*/, jlong /*handle*/) {
}
