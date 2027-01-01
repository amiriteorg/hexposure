// Runs parts of Kandinsky 6 on given numbers, to compare them with the reference (tools/kandinsky6_reference.py).
//   kandinsky6 transformer <model> <folder>   x, audio, text, pooled, sigma[, start] -> video_out, audio_out
//   kandinsky6 sound <model> <folder>         latents -> sound_out
#include <cstdio>
#include <fstream>
#include <memory>
#include <string>
#include <vector>

#include "core/ggml_extend_backend.h"
#include "core/util.h"
#include "model/diffusion/kandinsky6.hpp"
#include "model/vae/mmaudio_vae.hpp"
#include "model_manager.h"

// int64 rank, int64 sizes (the fastest first), then 32-bit floats
static sd::Tensor<float> read(const std::string& path) {
    std::ifstream f(path, std::ios::binary);
    if (!f) return {};
    int64_t rank = 0;
    f.read(reinterpret_cast<char*>(&rank), 8);
    std::vector<int64_t> shape(static_cast<size_t>(rank));
    f.read(reinterpret_cast<char*>(shape.data()), rank * 8);
    sd::Tensor<float> t(shape);
    f.read(reinterpret_cast<char*>(t.data()), static_cast<std::streamsize>(t.numel() * 4));
    return t;
}

static void write(const std::string& path, const sd::Tensor<float>& t) {
    std::ofstream f(path, std::ios::binary);
    const int64_t rank = t.dim();
    f.write(reinterpret_cast<const char*>(&rank), 8);
    f.write(reinterpret_cast<const char*>(t.shape().data()), rank * 8);
    f.write(reinterpret_cast<const char*>(t.data()), static_cast<std::streamsize>(t.numel() * 4));
}

int main(int argc, char** argv) {
    if (argc < 4) return 2;
    const std::string part = argv[1], folder = std::string(argv[3]) + "/";
    sd_set_log_callback([](sd_log_level_t level, const char* text, void*) { if (level >= SD_LOG_INFO) fputs(text, stderr); }, nullptr);
    ggml_backend_t backend = sd_backend_cpu_init();
    auto manager           = std::make_shared<ModelManager>();
    ModelLoader loader;
    if (!loader.init_from_file(argv[2], part == "transformer" ? "model.diffusion_model." : "mmaudio.")) return 1;
    const int threads = sd_get_num_physical_cores();
    const auto tensors = loader.get_tensor_storage_map();
    auto use = [&](auto& runner, ModelComponent component) {
        return manager->set_loader(std::move(loader)) &&
               manager->register_runner_params(component, runner, ModelManager::ResidencyMode::ParamBackend, backend, backend) &&
               manager->validate_registered_tensors();
    };

    if (part == "transformer") {
        Kandinsky6::Runner runner(backend, tensors, "model.diffusion_model", manager);
        runner.set_flash_attention_enabled(getenv("PLAIN") == nullptr);
        if (!use(static_cast<DiffusionModelRunner&>(runner), ModelComponent::Diffusion)) return 1;
        auto x = read(folder + "x.bin"), audio = read(folder + "audio.bin"), text = read(folder + "text.bin"), pooled = read(folder + "pooled.bin");
        auto sigma = read(folder + "sigma.bin"), start = read(folder + "start.bin");
        // Put the sound behind the video channels.
        auto shape         = x.shape();
        const int64_t cell = shape[0] * shape[1] * shape[2], video = x.numel();
        shape[3] += (audio.numel() + cell - 1) / cell;
        auto packed = sd::Tensor<float>::zeros(shape);
        std::copy_n(x.data(), video, packed.data());
        std::copy_n(audio.data(), audio.numel(), packed.data() + video);

        auto time = sd::Tensor<float>::from_vector({sigma[0] * 1000.f});
        std::vector<sd::Tensor<float>> pictures;
        if (!start.empty()) pictures.push_back(start);
        DiffusionParams params;
        params.x = &packed, params.timesteps = &time, params.context = &text, params.y = &pooled, params.ref_latents = &pictures;
        params.extra = Kandinsky6DiffusionExtra{static_cast<int>(audio.shape()[1]), sigma[1]};
        auto out = runner.compute(threads, params);
        if (out.empty()) return 1;
        sd::Tensor<float> video_out(x.shape()), audio_out(audio.shape());
        std::copy_n(out.data(), video, video_out.data());
        std::copy_n(out.data() + video, audio.numel(), audio_out.data());
        write(folder + "video_out.bin", video_out);
        write(folder + "audio_out.bin", audio_out);
        return 0;
    }
    if (part == "sound") {
        MMAudio::Runner runner(backend, tensors, MMAudio::PREFIX, manager);
        if (!use(runner, ModelComponent::AudioVAE)) return 1;
        auto out = runner.decode(threads, read(folder + "latents.bin"));
        if (out.empty()) return 1;
        write(folder + "sound_out.bin", out);
        runner.only_mel = true;
        write(folder + "mel_out.bin", runner.decode(threads, read(folder + "latents.bin")));
        return 0;
    }
    return 2;
}
