package run.hexposure.core

import kotlinx.serialization.Serializable

/** What a file is for. */
@Serializable
enum class Kind { MODEL, LORA, PART, UPSCALER, OTHER }

/** How well the phone's AI processor can read a file's number format. */
@Serializable
enum class Fit { FAST, CONVERTED, NO }

data class Finding(
    val kind: Kind,
    val role: String,
    /** The engine's name of the model family, as in `Family.engine`; null when the names don't tell. */
    val engine: String?,
    val fit: Fit,
    val formats: String,
    val problem: String? = null,
)

/** Recognises a model file from the names and shapes of its tensors, with the same signs the engine goes by. */
object Detect {
    private val loraMarks = listOf(".lora_A.", ".lora_B.", ".lora_down.", ".lora_up.", ".lora.down.", ".lora.up.", ".hada_w1_a", ".lokr_w1", ".lokr_w2", "lora_A.default")
    // These are the formats that the engine's NPU programs take as they are. Others are made into them while loading.
    private val fast = setOf("Q4_0", "Q8_0", "F16", "MXFP4", "F8_E4M3")
    private val neutral = setOf("F32", "BF16", "I8", "I4", "U8", "I16", "I32", "I64", "F64")

    fun look(header: Header, fileName: String = ""): Finding {
        val names = header.tensors.map { it.name }
        if (names.isEmpty()) return Finding(Kind.OTHER, "", null, Fit.NO, "", "The file holds no model.")
        val formats = formats(header)
        val fit = fit(header)

        if (names.any { n -> loraMarks.any { it in n } }) {
            return Finding(Kind.LORA, "lora", loraFamily(header), Fit.FAST, formats)
        }
        if (names.any { it == "model.0.weight" || it == "conv_first.weight" } &&
            names.any { it.startsWith("model.1.sub.0.RDB1") || it.startsWith("body.0.rdb1") }
        ) {
            return Finding(Kind.UPSCALER, "upscaler", null, Fit.FAST, formats)
        }
        if ("initial_conv.weight" in names && names.any { it.startsWith("post_upsample_res_blocks.") }) {
            return Finding(Kind.PART, "hires_model", null, Fit.FAST, formats)
        }
        val engine = modelFamily(header)
        if (engine != null) {
            val whole = names.any { it.startsWith("first_stage_model.") || it.startsWith("vae.") } &&
                names.any { it.startsWith("cond_stage_model.") || it.startsWith("conditioner.") || it.startsWith("text_encoders.") }
            return Finding(Kind.MODEL, if (whole) "model" else "diffusion", engine, fit, formats, problem(header, fit))
        }
        part(header, fileName)?.let { return Finding(Kind.PART, it, null, fit, formats, problem(header, fit)) }
        return Finding(Kind.OTHER, "", null, Fit.NO, formats, "Graven doesn't know this kind of model.")
    }

    private fun formats(header: Header): String =
        header.tensors.filter { it.shape.size >= 2 }.groupBy { it.type }.entries
            .sortedByDescending { e -> e.value.sumOf { t -> t.shape.fold(1.0) { a, b -> a * b } } }
            .take(2).joinToString(" + ") { it.key }

    private fun fit(header: Header): Fit {
        val large = header.tensors.filter { it.shape.size >= 2 }
        val convrot = header.notes.any { "convrot" in it.key.lowercase() || "convrot" in it.value.lowercase() } ||
            header.tensors.any { it.name.endsWith(".comfy_quant") }
        val main = large.groupBy { it.type }.maxByOrNull { e -> e.value.sumOf { t -> t.shape.fold(1.0) { a, b -> a * b } } }?.key
            ?: return Fit.FAST
        return when {
            main in fast -> Fit.FAST
            convrot && (main == "I8" || main == "I4" || main == "U8") -> Fit.FAST
            main in setOf("F32", "BF16", "F64") || main.startsWith("Q") -> Fit.CONVERTED
            main in neutral -> Fit.NO
            else -> Fit.NO
        }
    }

    private fun problem(header: Header, fit: Fit): String? = when (fit) {
        Fit.FAST -> null
        Fit.CONVERTED -> "The phone has to convert ${formats(header)} while loading, so it starts slower."
        Fit.NO -> "The phone can't read the format ${formats(header)}."
    }

    private fun Header.shape(vararg names: String): List<Long>? =
        tensors.firstOrNull { t -> names.any { t.name == it || t.name == "model.diffusion_model.$it" } }?.shape

    private fun modelFamily(header: Header): String? {
        val names = header.tensors.mapTo(HashSet()) { it.name.removePrefix("model.diffusion_model.").removePrefix("diffusion_model.") }
        fun has(name: String) = name in names
        fun starts(text: String) = names.any { it.startsWith(text) }
        val xl = names.any { it.startsWith("conditioner.embedders.1") || it.startsWith("cond_stage_model.1") }
        return when {
            has("emb_in.image.weight") && (has("txt_mode_blocks.0.q_proj.weight") || has("txt_mode_blocks.0.qkv.weight")) -> "Flux.3 Image Klein"
            has("txtfusion.projector.weight") || has("text_fusion.projector.weight") -> "Krea2"
            has("txt_in.text_norm.weight") -> "Qwen Image 2.1"
            has("video_patch_proj.weight") && has("audio_patch_proj.weight") -> "MiniMax-H3"
            has("adaln_single.emb.timestep_embedder.linear_1.bias") && starts("transformer_blocks.0.audio_") -> "LTXAV"
            has("adaln_single.emb.timestep_embedder.linear_1.bias") -> "LTXAV"
            has("audio_text_transformer_blocks.0.attn.key_norm.weight") && has("audio_text_embeddings.in_layer.weight") -> "Kandinsky 6"
            has("cap_embedder.0.weight") -> "Z-Image"
            has("transformer_blocks.0.img_mod.1.weight") -> "Qwen Image"
            has("double_stream_modulation_img.lin.weight") -> if (has("single_blocks.47.linear1.weight")) "Flux.2" else "Flux.2 klein"
            has("joint_blocks.0.context_block.attn.qkv.weight") -> "SD3.x"
            has("blocks.0.cross_attn.norm_k.weight") -> {
                // The engine tells them apart by the number of input channels times the patch width, 5120 or 3072.
                val patch = header.shape("patch_embedding.weight")
                val channels = patch?.getOrNull(1)
                when {
                    starts("img_emb") -> "Wan 2.x"
                    channels == 48L || patch?.firstOrNull() == 3072L -> "Wan 2.2 TI2V"
                    channels == 36L -> "Wan 2.2 I2V"
                    patch?.any { it == 184320L } == true -> "Wan 2.2 I2V"
                    patch?.any { it == 147456L } == true -> "Wan 2.2 TI2V"
                    else -> "Wan 2.x"
                }
            }
            starts("double_blocks.0.") && starts("single_blocks.0.") -> "Flux"
            starts("input_blocks.0.") -> {
                val context = header.shape("input_blocks.4.1.transformer_blocks.0.attn2.to_k.weight", "input_blocks.1.1.transformer_blocks.0.attn2.to_k.weight")?.lastOrNull()
                val inpaint = header.shape("input_blocks.0.0.weight")?.getOrNull(1) == 9L
                val name = when {
                    xl || context == 2048L -> "SDXL"
                    context == 1024L -> "SD 2.x"
                    else -> "SD 1.x"
                }
                if (inpaint) "$name Inpaint" else name
            }
            else -> null
        }
    }

    private fun part(header: Header, fileName: String): String? {
        val names = header.tensors.mapTo(HashSet()) { it.name }
        fun any(text: String) = names.any { text in it }
        val architecture = header.notes["general.architecture"].orEmpty()
        return when {
            architecture == "clip" || any("mm.0.weight") && any("v.blk.0.") -> "llm_vision"
            architecture.startsWith("t5") || any("encoder.block.0.layer.0.SelfAttention") || any("enc.blk.0.attn_q.weight") -> "t5xxl"
            architecture in setOf("qwen3", "qwen3vl", "qwen2vl", "gemma3", "gemma4", "llama", "mistral3") || names.contains("token_embd.weight") ||
                names.contains("model.layers.0.self_attn.q_proj.weight") || any("language_model.layers.0.self_attn.q_proj.weight") -> "llm"
            any("vocoder.") || fileName.contains("audio-vae") || fileName.contains("audio_vae") -> "audio_vae"
            "decoder.1.weight" in names && "decoder.3.conv.0.weight" in names || "decoder.0.weight" in names && "decoder.1.conv.0.weight" in names -> "tae"
            any("text_model.encoder.layers.31.") -> "clip_g"
            any("text_model.encoder.layers.0.") -> "clip_l"
            any("decoder.conv_in.") || any("decoder.conv1.") || any("decoder.up_blocks.0.") || any("decoder.middle.0.") -> "vae"
            else -> null
        }
    }

    private fun loraFamily(header: Header): String? {
        val names = header.tensors.map { it.name }
        fun any(vararg texts: String) = names.any { n -> texts.any { it in n } }
        fun side(marks: List<String>): Long? = header.tensors.firstOrNull { t ->
            marks.any { it in t.name } && (".lora_down." in t.name || ".lora_A." in t.name || ".lora.down." in t.name || "lora_A.default" in t.name)
        }?.shape?.lastOrNull()
        return when {
            any("txt_mode_blocks", "emb_in_image") -> "Flux.3 Image Klein"
            any("text_fusion", "txtfusion") -> "Krea2"
            any("audio_attn", "audio_to_video_attn", "video_to_audio_attn", "audio_ff") -> "LTXAV"
            any("transformer_blocks.0.attn1", "transformer_blocks_0_attn1") && any("transformer_blocks.47.", "transformer_blocks_47_") -> "LTXAV"
            any("lora_te2_", "lora_te1_") || any("input_blocks_7_1_transformer_blocks_9", "down_blocks_2_attentions_1_transformer_blocks_9", "down_blocks.2.attentions.1.transformer_blocks.9") -> "SDXL"
            any("lora_unet_input_blocks", "lora_unet_down_blocks", "unet.down_blocks") ->
                when (side(listOf("attn2_to_k", "attn2.to_k"))) { 2048L -> "SDXL"; 1024L -> "SD 2.x"; else -> "SD 1.x" }
            any("layers.0.adaLN_modulation", "layers_0_attention_", "layers.0.attention.", "layers_0_feed_forward", "layers.0.feed_forward") -> "Z-Image"
            any("single_transformer_blocks", "double_blocks", "single_blocks") -> {
                // Klein 4B works 3072 numbers wide, 9B 4096 and the large FLUX.2 6144. FLUX.1 is 3072 wide too, but has 19 double blocks.
                val width = side(listOf("double_blocks.0.img_attn", "double_blocks_0_img_attn", "transformer_blocks.0.attn.to_q", "single_blocks.0.linear1", "single_blocks_0_linear1", "single_transformer_blocks.0."))
                val first = any("double_blocks.18.", "double_blocks_18_", "single_blocks.37.", "single_blocks_37_", "single_transformer_blocks.37.", "single_transformer_blocks_37_")
                when {
                    first -> "Flux"
                    width == 6144L -> "Flux.2"
                    else -> "Flux.2 klein"
                }
            }
            any("img_mod", "img_mlp", "add_q_proj") -> "Qwen Image"
            any("blocks.0.self_attn", "blocks_0_self_attn", "blocks.0.cross_attn", "blocks_0_cross_attn") ->
                when (side(listOf("blocks.0.self_attn.q", "blocks_0_self_attn_q", "blocks.0.cross_attn.q", "blocks_0_cross_attn_q"))) {
                    3072L -> "Wan 2.2 TI2V"
                    5120L -> "Wan 2.2 I2V"
                    else -> "Wan 2.x"
                }
            else -> null
        }
    }
}
