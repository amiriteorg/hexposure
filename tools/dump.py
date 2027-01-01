#!/usr/bin/env python3
"""Puts a debug print into an engine copy: every call of the LTX model writes its inputs and its output to files.
Only for comparing two engines on the lab machine.   dump.py <path of ltxv.hpp>"""
import sys
p = sys.argv[1]
s = open(p).read()
if "HEX_DUMP" in s:
    sys.exit()
old = """            return compute(n_threads,
                           *diffusion_params.x,
                           *diffusion_params.timesteps,
                           tensor_or_empty(diffusion_params.context),
                           tensor_or_empty(extra->audio_x),
                           tensor_or_empty(extra->audio_timesteps),
                           extra->audio_length,
                           extra->frame_rate,
                           tensor_or_empty(extra->video_positions));
"""
assert s.count(old) == 1
new = old.replace("return compute", "auto result = compute") + """            if (const char* folder = getenv("HEX_DUMP")) {
                static int call = 0;
                auto save = [&](const char* name, const sd::Tensor<float>& t) {
                    if (t.empty()) return;
                    std::string path = std::string(folder) + "/" + std::to_string(call) + "." + name;
                    for (auto d : t.shape()) path += "." + std::to_string(d);
                    if (FILE* f = fopen(path.c_str(), "wb")) {
                        fwrite(t.data(), 4, t.numel(), f);
                        fclose(f);
                    }
                };
                save("x", *diffusion_params.x);
                save("time", *diffusion_params.timesteps);
                save("context", tensor_or_empty(diffusion_params.context));
                save("audio", tensor_or_empty(extra->audio_x));
                save("out", result);
                ++call;
            }
            return result;
"""
open(p, "w").write(s.replace(old, new))
