// The small prompt helper: a language model that writes a wish out, and that guesses how a half-typed one goes on.
#pragma once

#include <atomic>
#include <mutex>
#include <string>
#include <vector>

struct llama_model;
struct llama_context;

namespace words {

struct Ask {
    std::string head;     // What stays the same while somebody types: the task, the model and its add-ons.
    std::string tail;     // The wish, and the sign that it is the model's turn.
    int most = 400;       // Tokens of the answer.
    float warmth = 0.0f;  // 0 takes the likeliest word each time.
    uint32_t seed = 0;
    float sure = 0.0f;    // Ends before the first word that is less likely than this, because a wrong guess is worse than none.
};

class Helper {
public:
    // Returns nullptr when the file can't be used, and says why in `why`.
    static Helper* open(const std::string& path, int threads, int room, std::string& why);
    ~Helper();

    // One at a time. Another thread can end it with stop(). `ok` is false when it was stopped or didn't work.
    std::string write(const Ask& ask, bool& ok);
    void stop() { stopped = true; }
    // What is there of the answer that is being written.
    std::string so_far();

private:
    Helper() = default;
    bool read(const std::vector<int>& tokens, size_t from = 0);
    std::vector<int> split(const std::string& text) const;

    llama_model* model = nullptr;
    llama_context* context = nullptr;
    std::atomic<bool> stopped{false};
    std::mutex working, showing;
    std::string shown;
    // The model's state after the head. Typing changes only the tail, so the head is read once.
    std::string head;
    std::vector<unsigned char> state;
    int head_length = 0;
};

// How many letters at the end of `text` are an unfinished UTF-8 sign.
size_t unfinished(const std::string& text);

// Whether the last tokens are the same few, again and again.
bool stuck(const std::vector<int>& tokens);

}  // namespace words
