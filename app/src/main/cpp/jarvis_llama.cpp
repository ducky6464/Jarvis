#include <jni.h>
#include <android/log.h>
#include <llama.h>

#include <algorithm>
#include <mutex>
#include <string>
#include <vector>

#define LOG_TAG "JARVIS-LLAMA"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {
std::mutex g_mutex;
llama_model * g_model = nullptr;
llama_context * g_context = nullptr;
const llama_vocab * g_vocab = nullptr;
bool g_backend_initialized = false;

void unload_locked() {
    if (g_context) { llama_free(g_context); g_context = nullptr; }
    if (g_model) { llama_model_free(g_model); g_model = nullptr; }
    g_vocab = nullptr;
}

jstring java_string(JNIEnv * env, const std::string & value) {
    return env->NewStringUTF(value.c_str());
}
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_jarvis_assistant_LocalLlm_nativeLoadModel(JNIEnv * env, jobject, jstring model_path) {
    const char * path_chars = env->GetStringUTFChars(model_path, nullptr);
    if (!path_chars) return java_string(env, "Could not read model path.");
    const std::string path(path_chars);
    env->ReleaseStringUTFChars(model_path, path_chars);

    std::lock_guard<std::mutex> lock(g_mutex);
    unload_locked();
    if (!g_backend_initialized) { llama_backend_init(); g_backend_initialized = true; }

    llama_model_params model_params = llama_model_default_params();
    model_params.n_gpu_layers = 0;
    g_model = llama_model_load_from_file(path.c_str(), model_params);
    if (!g_model) return java_string(env, "llama.cpp couldn't load the model. The file may be damaged or unsupported.");

    llama_context_params context_params = llama_context_default_params();
    context_params.n_ctx = 1024;
    context_params.n_batch = 256;
    context_params.n_ubatch = 128;
    context_params.n_threads = 2;
    context_params.n_threads_batch = 2;
    context_params.no_perf = true;
    g_context = llama_init_from_model(g_model, context_params);
    if (!g_context) {
        unload_locked();
        return java_string(env, "Not enough available memory to initialize the offline model.");
    }
    g_vocab = llama_model_get_vocab(g_model);
    return nullptr;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_jarvis_assistant_LocalLlm_nativeGenerate(JNIEnv * env, jobject, jstring prompt_text, jint max_tokens) {
    const char * prompt_chars = env->GetStringUTFChars(prompt_text, nullptr);
    if (!prompt_chars) return java_string(env, "__JARVIS_ERROR__:Could not read prompt.");
    const std::string prompt(prompt_chars);
    env->ReleaseStringUTFChars(prompt_text, prompt_chars);

    std::lock_guard<std::mutex> lock(g_mutex);
    if (!g_model || !g_context || !g_vocab)
        return java_string(env, "__JARVIS_ERROR__:The offline model is not loaded.");

    llama_memory_clear(llama_get_memory(g_context), true);

    const int token_count = -llama_tokenize(g_vocab, prompt.c_str(),
        static_cast<int32_t>(prompt.size()), nullptr, 0, true, true);
    if (token_count <= 0 || token_count > 850)
        return java_string(env, "__JARVIS_ERROR__:This conversation is too long for the phone's offline model. Start a new chat or shorten the message.");

    std::vector<llama_token> prompt_tokens(static_cast<size_t>(token_count));
    const int actual_tokens = llama_tokenize(g_vocab, prompt.c_str(),
        static_cast<int32_t>(prompt.size()), prompt_tokens.data(),
        static_cast<int32_t>(prompt_tokens.size()), true, true);
    if (actual_tokens < 0)
        return java_string(env, "__JARVIS_ERROR__:Couldn't tokenize the message.");

    llama_sampler_chain_params sampler_params = llama_sampler_chain_default_params();
    llama_sampler * sampler = llama_sampler_chain_init(sampler_params);
    llama_sampler_chain_add(sampler, llama_sampler_init_top_k(40));
    llama_sampler_chain_add(sampler, llama_sampler_init_top_p(0.90f, 1));
    llama_sampler_chain_add(sampler, llama_sampler_init_temp(0.70f));
    llama_sampler_chain_add(sampler, llama_sampler_init_dist(LLAMA_DEFAULT_SEED));

    llama_batch batch{};
    int prompt_offset = 0;
    while (prompt_offset < actual_tokens) {
        const int chunk_size = std::min(256, actual_tokens - prompt_offset);
        batch = llama_batch_get_one(prompt_tokens.data() + prompt_offset, chunk_size);
        if (llama_decode(g_context, batch) != 0) {
            llama_sampler_free(sampler);
            return java_string(env, "__JARVIS_ERROR__:The phone ran out of memory while processing the prompt.");
        }
        prompt_offset += chunk_size;
    }

    std::string output;
    const int limit = std::clamp(static_cast<int>(max_tokens), 16, 160);
    for (int i = 0; i < limit; ++i) {
        const llama_token token = llama_sampler_sample(sampler, g_context, -1);
        if (llama_vocab_is_eog(g_vocab, token)) break;
        char piece[512];
        const int piece_size = llama_token_to_piece(g_vocab, token, piece, sizeof(piece), 0, true);
        if (piece_size > 0) output.append(piece, static_cast<size_t>(piece_size));
        if (output.size() > 12000) break;
        llama_token next_token = token;
        batch = llama_batch_get_one(&next_token, 1);
        if (llama_decode(g_context, batch) != 0) break;
    }

    llama_sampler_free(sampler);
    if (output.empty())
        return java_string(env, "__JARVIS_ERROR__:The model returned an empty response. Try again.");
    return java_string(env, output);
}

extern "C" JNIEXPORT void JNICALL
Java_com_jarvis_assistant_LocalLlm_nativeUnload(JNIEnv *, jobject) {
    std::lock_guard<std::mutex> lock(g_mutex);
    unload_locked();
    if (g_backend_initialized) { llama_backend_free(); g_backend_initialized = false; }
}
