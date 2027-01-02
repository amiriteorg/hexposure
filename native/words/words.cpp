#include "words.h"

#include <algorithm>
#include <cmath>
#include <cstdint>

#include "llama.h"

namespace words {

size_t unfinished(const std::string& text) {
    for (size_t back = 1; back <= std::min<size_t>(3, text.size()); back++) {
        const unsigned char c = text[text.size() - back];
        if ((c & 0xC0) == 0x80) continue;  // The middle of a sign: look further back for its start.
        const size_t whole = c >= 0xF0 ? 4 : c >= 0xE0 ? 3 : c >= 0xC0 ? 2 : 1;
        return whole > back ? back : 0;
    }
    return 0;
}

bool stuck(const std::vector<int>& tokens) {
    for (size_t period = 1; period <= 32; period++) {
        const size_t long_enough = std::max<size_t>(4 * period, 8);
        if (tokens.size() < long_enough + period) return false;
        size_t same = 0;
        while (same < long_enough && tokens[tokens.size() - 1 - same] == tokens[tokens.size() - 1 - same - period]) same++;
        if (same == long_enough) return true;
    }
    return false;
}

Helper* Helper::open(const std::string& path, int threads, int room, std::string& why) {
    static std::once_flag once;
    std::call_once(once, [] { llama_backend_init(); });
    Helper* helper = new Helper();
    llama_model_params how = llama_model_default_params();
    how.n_gpu_layers = 0;
    helper->model = llama_model_load_from_file(path.c_str(), how);
    if (!helper->model) {
        why = "the file can't be read";
        delete helper;
        return nullptr;
    }
    llama_context_params with = llama_context_default_params();
    with.n_ctx = room;
    with.n_batch = with.n_ubatch = 512;
    with.n_outputs_max = 1;
    with.n_threads = with.n_threads_batch = threads;
    with.no_perf = true;
    with.abort_callback = [](void* self) { return static_cast<Helper*>(self)->stopped.load(); };
    with.abort_callback_data = helper;
    helper->context = llama_init_from_model(helper->model, with);
    if (!helper->context) {
        why = "there is not enough memory";
        delete helper;
        return nullptr;
    }
    return helper;
}

Helper::~Helper() {
    stop();
    std::lock_guard<std::mutex> lock(working);
    if (context) llama_free(context);
    if (model) llama_model_free(model);
}

std::vector<int> Helper::split(const std::string& text) const {
    const llama_vocab* vocab = llama_model_get_vocab(model);
    std::vector<int> tokens(text.size() + 8);
    const int count = llama_tokenize(vocab, text.data(), static_cast<int>(text.size()), tokens.data(), static_cast<int>(tokens.size()), false, true);
    tokens.resize(std::max(0, count));
    return tokens;
}

bool Helper::read(const std::vector<int>& tokens, size_t from) {
    const size_t most = llama_n_batch(context);
    for (size_t at = from; at < tokens.size(); at += most) {
        const int count = static_cast<int>(std::min(most, tokens.size() - at));
        if (stopped || llama_decode(context, llama_batch_get_one(const_cast<llama_token*>(tokens.data() + at), count)) != 0) return false;
    }
    return true;
}

std::string Helper::so_far() {
    std::lock_guard<std::mutex> lock(showing);
    return shown.substr(0, shown.size() - unfinished(shown));
}

std::string Helper::write(const Ask& ask, bool& ok) {
    std::lock_guard<std::mutex> lock(working);
    ok = false;
    stopped = false;
    {
        std::lock_guard<std::mutex> show(showing);
        shown.clear();
    }
    llama_memory_t memory = llama_get_memory(context);
    llama_memory_clear(memory, true);
    bool ready = false;
    if (!state.empty() && head == ask.head) ready = llama_state_seq_set_data(context, state.data(), state.size(), 0) > 0;
    if (!ready) {
        const std::vector<int> first = split(ask.head);
        state.clear();
        if (first.empty() || first.size() + 64 > llama_n_ctx(context) || !read(first)) return "";
        head_length = static_cast<int>(first.size());
        state.resize(llama_state_seq_get_size(context, 0));
        state.resize(llama_state_seq_get_data(context, state.data(), state.size(), 0));
        head = ask.head;
    }
    const std::vector<int> rest = split(ask.tail);
    const int room = static_cast<int>(llama_n_ctx(context)) - head_length - static_cast<int>(rest.size()) - 1;
    if (rest.empty() || room < 16 || !read(rest)) return "";

    const llama_vocab* vocab = llama_model_get_vocab(model);
    llama_sampler* choose = llama_sampler_chain_init(llama_sampler_chain_default_params());
    if (ask.warmth > 0) {
        llama_sampler_chain_add(choose, llama_sampler_init_top_p(0.92f, 1));
        llama_sampler_chain_add(choose, llama_sampler_init_temp(ask.warmth));
        llama_sampler_chain_add(choose, llama_sampler_init_dist(ask.seed));
    } else {
        llama_sampler_chain_add(choose, llama_sampler_init_greedy());
    }
    std::string answer;
    std::vector<int> said;
    const int vocabulary = llama_vocab_n_tokens(vocab);
    for (int n = 0; n < std::min(ask.most, room); n++) {
        if (ask.sure > 0) {
            const float* scores = llama_get_logits_ith(context, -1);
            const float top = *std::max_element(scores, scores + vocabulary);
            double all = 0;
            for (int i = 0; i < vocabulary; i++) all += std::exp(static_cast<double>(scores[i] - top));
            if (1.0 / all < ask.sure) break;
        }
        llama_token token = llama_sampler_sample(choose, context, -1);
        if (llama_vocab_is_eog(vocab, token)) {
            ok = true;
            break;
        }
        char piece[256];
        const int length = llama_token_to_piece(vocab, token, piece, sizeof(piece), 0, false);
        if (length > 0) {
            answer.append(piece, length);
            std::lock_guard<std::mutex> show(showing);
            shown = answer;
        }
        said.push_back(token);
        if (stuck(said)) break;  // It would go on like this until there is no more room. The app cuts the repetition off.
        if (stopped || llama_decode(context, llama_batch_get_one(&token, 1)) != 0) break;
    }
    llama_sampler_free(choose);
    if (stopped) return "";
    ok = true;  // Also when there was no more room: what is there can be used, and the app cuts it at the end of a sentence.
    return answer.substr(0, answer.size() - unfinished(answer));
}

}  // namespace words
