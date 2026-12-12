#include <jni.h>
#include <atomic>
#include <memory>
#include <stdexcept>
#include <string>
#include <vector>
#include "llama.h"
#include "chat.h"
#include "mtmd.h"
#include "mtmd-helper.h"

namespace {
std::atomic<jlong> cancelled_through{0};
bool cancelled(jlong id) { return cancelled_through.load() >= id; }
bool abort_decode(void * data) { return cancelled(*static_cast<jlong *>(data)); }
bool continue_load(float, void * data) { return !abort_decode(data); }

struct Session {
    std::unique_ptr<llama_model, decltype(&llama_model_free)> model{nullptr, llama_model_free};
    std::unique_ptr<llama_context, decltype(&llama_free)> context{nullptr, llama_free};
    common_chat_templates_ptr chat;
    mtmd::context_ptr vision;
    jlong job = 0;
};
std::unique_ptr<Session> session; // Java serializes all access except cancellation.

std::string bytes(JNIEnv * env, jbyteArray array) {
    if (!array) return {};
    std::string result(env->GetArrayLength(array), '\0');
    if (!result.empty()) env->GetByteArrayRegion(array, 0, result.size(),
            reinterpret_cast<jbyte *>(result.data()));
    return result;
}
void fail(JNIEnv * env, const char * message) {
    if (!env->ExceptionCheck()) env->ThrowNew(env->FindClass("java/io/IOException"), message);
}
void decode(Session & s, std::vector<llama_token> & tokens, int batch) {
    for (size_t start = 0; start < tokens.size(); start += batch) {
        if (abort_decode(&s.job) ||
            llama_decode(s.context.get(), llama_batch_get_one(tokens.data() + start,
                         std::min<size_t>(batch, tokens.size() - start))) != 0) {
            throw std::runtime_error("Prompt processing stopped");
        }
    }
}
void append_tokens(std::vector<llama_token> & tokens, const llama_vocab * vocab,
                   const std::string & text, bool add_special, bool parse_special) {
    int32_t needed = llama_tokenize(vocab, text.data(), text.size(), nullptr, 0, add_special, parse_special);
    if (needed == 0) return;
    if (needed > 0 || needed == INT32_MIN) throw std::runtime_error("Cannot tokenize prompt");
    size_t start = tokens.size();
    tokens.resize(start - needed);
    int32_t count = llama_tokenize(vocab, text.data(), text.size(), tokens.data() + start,
                                   -needed, add_special, parse_special);
    if (count < 0) throw std::runtime_error("Cannot tokenize prompt");
    tokens.resize(start + count);
}
}
extern "C" JNIEXPORT void JNICALL Java_dev_muse_plus_EmbeddedEngine_nativeCancel(
        JNIEnv *, jclass, jlong id) {
    jlong old = cancelled_through.load();
    while (id > old && !cancelled_through.compare_exchange_weak(old, id)) {}
}

extern "C" JNIEXPORT jint JNICALL Java_dev_muse_plus_EmbeddedEngine_nativeLoad(
        JNIEnv * env, jclass, jbyteArray model, jbyteArray projection, jint context, jint threads, jlong id) {
    try {
        static const bool initialized = [] {
            llama_log_set([](ggml_log_level, const char *, void *) {}, nullptr);
            mtmd_helper_log_set([](ggml_log_level, const char *, void *) {}, nullptr);
            llama_backend_init();
            return true;
        }();
        (void) initialized;
        session.reset();
        auto s = std::make_unique<Session>();
        s->job = id;
        auto mp = llama_model_default_params();
        mp.n_gpu_layers = 0;
        mp.load_mode = LLAMA_LOAD_MODE_MMAP;
        mp.progress_callback = continue_load;
        mp.progress_callback_user_data = &s->job;
        s->model.reset(llama_model_load_from_file(bytes(env, model).c_str(), mp));
        if (!s->model) throw std::runtime_error("GGUF could not be loaded");
        if (!llama_model_chat_template(s->model.get(), nullptr)) throw std::runtime_error("GGUF chat template missing");
        s->chat = common_chat_templates_init(s->model.get(), "");
        if (!s->chat) throw std::runtime_error("GGUF chat template invalid");
        auto cp = llama_context_default_params();
        cp.n_ctx = context;
        cp.n_batch = 256;
        cp.n_ubatch = 128;
        cp.n_seq_max = 1;
        cp.n_threads = cp.n_threads_batch = threads;
        cp.abort_callback = abort_decode;
        cp.abort_callback_data = &s->job;
        s->context.reset(llama_init_from_model(s->model.get(), cp));
        if (!s->context) throw std::runtime_error("Context allocation failed");
        std::string path = bytes(env, projection);
        if (!path.empty() && !cancelled(id)) {
            try {
                auto vp = mtmd_context_params_default();
                vp.use_gpu = false;
                vp.warmup = false;
                vp.n_threads = threads;
                vp.image_min_tokens = 64;
                vp.image_max_tokens = 256;
                vp.progress_callback = continue_load;
                vp.progress_callback_user_data = &s->job;
                s->vision.reset(mtmd_init_from_file(path.c_str(), s->model.get(), vp));
                if (s->vision && !mtmd_support_vision(s->vision.get())) s->vision.reset();
            } catch (const std::exception &) { s->vision.reset(); }
        }
        if (cancelled(id)) throw std::runtime_error("Model loading stopped");
        const int mode = s->vision ? 2 : 1;
        session = std::move(s);
        return mode;
    } catch (const std::exception & error) {
        fail(env, error.what());
        return 0;
    }
}

extern "C" JNIEXPORT void JNICALL Java_dev_muse_plus_EmbeddedEngine_nativeUnload(JNIEnv *, jclass) {
    session.reset();
}

extern "C" JNIEXPORT jint JNICALL Java_dev_muse_plus_EmbeddedEngine_nativeGenerate(
        JNIEnv * env, jclass, jbyteArray system, jbyteArray user, jbyteArray jpeg,
        jint max_tokens, jboolean structured, jlong id, jobject sink) {
    try {
        if (!session || cancelled(id)) throw std::runtime_error("Model is unavailable or stopped");
        Session & s = *session;
        s.job = id;
        const auto * vocab = llama_model_get_vocab(s.model.get());
        std::string image = bytes(env, jpeg);
        mtmd::bitmap_ptr bitmap;
        if (!image.empty() && s.vision) {
            auto decoded = mtmd_helper_bitmap_init_from_buf(s.vision.get(),
                reinterpret_cast<const unsigned char *>(image.data()), image.size(), false,
                mtmd_helper_init_opt_default());
            bitmap.reset(decoded.bitmap);
        }
        common_chat_templates_inputs inputs;
        inputs.enable_thinking = false;
        inputs.chat_template_kwargs["enable_thinking"] = "false";
        common_chat_msg instruction;
        instruction.role = "system";
        instruction.content = bytes(env, system);
        common_chat_msg question;
        question.role = "user";
        if (bitmap) {
            question.content_parts.push_back({"media_marker", mtmd_default_marker(), ""});
            question.content_parts.push_back({"text", bytes(env, user), ""});
        } else {
            question.content = bytes(env, user);
        }
        inputs.messages = {instruction, question};
        auto prompt = common_chat_templates_apply(s.chat.get(), inputs).prompt;
        llama_memory_clear(llama_get_memory(s.context.get()), true);
        const int batch = llama_n_batch(s.context.get());
        const int room = llama_n_ctx(s.context.get()) - max_tokens - 4;
        auto text_prompt = [&] {
            std::vector<llama_token> tokens;
            for (const auto & part : prompt.parts) {
                if (!part.is_media()) append_tokens(tokens, vocab, part.text, tokens.empty(), !part.is_input());
            }
            if (tokens.empty() || tokens.size() > static_cast<size_t>(room)) {
                throw std::runtime_error("Prompt exceeds context");
            }
            decode(s, tokens, batch);
        };
        bool used_image = false;
        if (bitmap) {
            mtmd::input_chunks_ptr chunks(mtmd_input_chunks_init());
            std::vector<mtmd_input_text> texts;
            std::vector<mtmd_input_part> parts;
            std::vector<const mtmd_input_part *> pointers;
            texts.reserve(prompt.parts.size());
            parts.reserve(prompt.parts.size());
            size_t media = 0;
            for (const auto & part : prompt.parts) {
                if (part.is_media()) {
                    parts.push_back({nullptr, bitmap.get()});
                    ++media;
                } else if (!part.text.empty()) {
                    texts.push_back({part.text.data(), part.text.size(), false, !part.is_input()});
                    parts.push_back({&texts.back(), nullptr});
                }
            }
            for (const auto & part : parts) pointers.push_back(&part);
            llama_pos position = 0;
            bool ok = media == 1 && mtmd_tokenize_from_parts(s.vision.get(), chunks.get(),
                pointers.data(), pointers.size(), true) == 0
                && mtmd_helper_get_n_pos(chunks.get()) <= room
                && mtmd_helper_eval_chunks(s.vision.get(), s.context.get(), chunks.get(), 0, 0, batch, true, &position) == 0;
            used_image = ok;
            if (!ok && !cancelled(id)) {
                llama_memory_clear(llama_get_memory(s.context.get()), true);
                question.content_parts.clear();
                question.content = bytes(env, user);
                inputs.messages.back() = question;
                prompt = common_chat_templates_apply(s.chat.get(), inputs).prompt;
                text_prompt();
            }
        } else {
            text_prompt();
        }
        std::unique_ptr<llama_sampler, decltype(&llama_sampler_free)> sampler(
                llama_sampler_chain_init(llama_sampler_chain_default_params()), llama_sampler_free);
        if (structured) {
            const char * grammar = R"GRAMMAR(
root ::= object
object ::= "{" ws (string ":" ws value ("," ws string ":" ws value)*)? "}" ws
array ::= "[" ws (value ("," ws value)*)? "]" ws
value ::= object | array | string | number | ("true" | "false" | "null") ws
string ::= "\"" ([^"\\\x00-\x1F] | "\\" ["\\/bfnrt] | "\\u" [0-9a-fA-F]{4})* "\"" ws
number ::= "-"? ("0" | [1-9] [0-9]*) ("." [0-9]+)? ([eE] [+-]? [0-9]+)? ws
ws ::= [ \t\r\n]*
)GRAMMAR";
            auto * constraint = llama_sampler_init_grammar(vocab, grammar, "root");
            if (!constraint) throw std::runtime_error("JSON grammar invalid");
            llama_sampler_chain_add(sampler.get(), constraint);
        }
        llama_sampler_chain_add(sampler.get(), llama_sampler_init_greedy());
        jmethodID emit = env->GetMethodID(env->GetObjectClass(sink), "emit", "([B)V");
        int generated = 0;
        for (; generated < max_tokens && !cancelled(id); ++generated) {
            auto token = llama_sampler_sample(sampler.get(), s.context.get(), -1);
            if (llama_vocab_is_eog(vocab, token)) break;
            std::vector<char> piece(256);
            int size = llama_token_to_piece(vocab, token, piece.data(), piece.size(), 0, false);
            if (size < 0) {
                piece.resize(-size);
                size = llama_token_to_piece(vocab, token, piece.data(), piece.size(), 0, false);
            }
            if (size > 0) {
                auto out = env->NewByteArray(size);
                if (!out) return generated;
                env->SetByteArrayRegion(out, 0, size, reinterpret_cast<jbyte *>(piece.data()));
                env->CallVoidMethod(sink, emit, out);
                env->DeleteLocalRef(out);
                if (env->ExceptionCheck()) return generated;
            }
            const int status = llama_decode(s.context.get(), llama_batch_get_one(&token, 1));
            if (status != 0 && !cancelled(id)) throw std::runtime_error("Generation failed");
        }
        return generated + (used_image ? 10000 : 0);
    } catch (const std::exception & error) {
        fail(env, error.what());
        return 0;
    }
}
