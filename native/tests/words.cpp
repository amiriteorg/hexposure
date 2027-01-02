// Tries the prompt helper on a computer: words-test FILE.gguf
// It has to say the same with and without the remembered head, stop when told, and never end in half a sign.
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <string>
#include <thread>

#include "../words/words.h"

static int failed = 0;
#define CHECK(what) do { if (!(what)) { std::printf("FAILED %s:%d %s\n", __FILE__, __LINE__, #what); failed++; } } while (0)

static double ms() { return std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now().time_since_epoch()).count(); }

int main(int argc, char** argv) {
    CHECK(words::unfinished("abc") == 0);
    CHECK(words::unfinished("caf\xC3\xA9") == 0);
    CHECK(words::unfinished("caf\xC3") == 1);
    CHECK(words::unfinished("a\xF0\x9F\x98") == 3);
    CHECK(words::unfinished("a\xF0\x9F\x98\x80") == 0);
    CHECK(words::unfinished("") == 0);
    CHECK(!words::stuck({}));
    CHECK(!words::stuck({1, 2, 3, 1, 2, 3, 1, 2, 3}));
    CHECK(words::stuck({9, 1, 2, 3, 1, 2, 3, 1, 2, 3, 1, 2, 3, 1, 2, 3}));
    CHECK(words::stuck(std::vector<int>(9, 5)) && !words::stuck(std::vector<int>(8, 5)));
    std::string why;
    CHECK(words::Helper::open("/nowhere/at/all.gguf", 4, 2048, why) == nullptr && !why.empty());
    if (argc < 2) return failed ? 1 : (std::puts("ok, without a model"), 0);

    double t = ms();
    words::Helper* helper = words::Helper::open(argv[1], argc > 2 ? std::atoi(argv[2]) : 4, 3072, why);
    CHECK(helper != nullptr);
    if (!helper) return 1;
    std::printf("opened in %.0f ms\n", ms() - t);

    const std::string turn = "<|im_end|>\n<|im_start|>assistant\n<think>\n\n</think>\n\n";
    const std::string head = "<|im_start|>system\nGo on with the wish for picture.<|im_end|>\n<|im_start|>user\nMODEL: Z-Image Turbo\nADD-ON 1: Ink drawings, strength 0.8\n  Words that start it: inkdraw\n  It is about: style, ink, drawing";
    auto ask = [&](const std::string& wish, int most, float sure) { return words::Ask{head, "\nWISH: " + wish + turn, most, 0.0f, 0, sure}; };
    bool ok = false;
    t = ms();
    const std::string cold = helper->write(ask("a red fox sleeps in the", 12, 0), ok);
    const double first = ms() - t;
    CHECK(ok && !cold.empty());
    t = ms();
    const std::string warm = helper->write(ask("a red fox sleeps in the", 12, 0), ok);
    const double again = ms() - t;
    CHECK(ok && warm == cold);
    std::printf("\"a red fox sleeps in the\" -> \"%s\"  %.0f ms, then %.0f ms\n", warm.c_str(), first, again);
    helper->write(ask("two old men play", 12, 0), ok);
    CHECK(helper->write(ask("a red fox sleeps in the", 12, 0), ok) == cold);
    CHECK(helper->write(ask("a red fox sleeps in the", 12, 1.1f), ok).empty() && ok);  // Never that sure.

    words::Ask full{"<|im_start|>system\nWrite for picture.<|im_end|>\n<|im_start|>user\nMODEL: Z-Image Turbo", "\nWISH: a red fox sleeps in the snow\nSHAPE: 1:1" + turn, 300, 0.6f, 7, 0};
    t = ms();
    const std::string text = helper->write(full, ok);
    const double took = ms() - t;
    CHECK(ok && text.size() > 40);
    CHECK(helper->so_far() == text);
    CHECK(helper->write(full, ok) == text);  // The same number gives the same text.
    std::printf("%s\n%.0f ms for %zu letters\n", text.c_str(), took, text.size());

    std::thread other([&] { std::this_thread::sleep_for(std::chrono::milliseconds(150)); helper->stop(); });
    full.most = 2000;
    full.warmth = 1.5f;
    helper->write(full, ok);
    other.join();
    CHECK(helper->write(ask("a red fox sleeps in the", 12, 0), ok) == cold);  // And it goes on working after that.
    delete helper;
    std::puts(failed ? "FAILED" : "ok");
    return failed ? 1 : 0;
}
