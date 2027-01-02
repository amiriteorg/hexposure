package run.hexposure.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.BufferedInputStream
import java.io.EOFException

class DetectTest {
    private fun look(bytes: ByteArray, name: String = "") = Detect.look(Header.read(bytes.inputStream()), name)

    @Test fun readsBothKindsOfFile() {
        val a = Header.read(safetensors(Triple("x", "F16", listOf(2, 3)), notes = mapOf("format" to "pt")).inputStream())
        assertEquals(listOf(Header.Tensor("x", "F16", listOf(2, 3))), a.tensors)
        assertEquals("pt", a.notes["format"])
        val b = Header.read(gguf("qwen3", Triple("token_embd.weight", 2, listOf(151936, 2560))).inputStream())
        assertEquals(listOf(Header.Tensor("token_embd.weight", "Q4_0", listOf(151936, 2560))), b.tensors)
        assertEquals("qwen3", b.notes["general.architecture"])
    }

    @Test fun refusesDamagedFiles() {
        assertThrows(Header.NotAModel::class.java) { Header.read("<!DOCTYPE html><html>".toByteArray().inputStream()) }
        assertThrows(EOFException::class.java) { Header.read("GGUF".toByteArray().inputStream()) }
        val huge = gguf("x").also { it[16] = 0x7f; it[22] = 0x7f }
        assertThrows(Header.NotAModel::class.java) { Header.read(huge.inputStream()) }
        val good = safetensors(Triple("x", "F16", listOf(2, 3)))
        assertThrows(EOFException::class.java) { Header.read(good.copyOf(good.size - 5).inputStream()) }
    }

    @Test fun tellsModelsApart() {
        val klein = look(safetensors(Triple("double_stream_modulation_img.lin.weight", "I8", listOf(18432, 3072)), notes = mapOf("_quantization_metadata" to "int8_convrot")))
        assertEquals("Flux.2 klein", klein.engine); assertEquals(Fit.FAST, klein.fit); assertEquals("diffusion", klein.role)
        val xl = look(safetensors(
            Triple("model.diffusion_model.input_blocks.0.0.weight", "F16", listOf(320, 4, 3, 3)),
            Triple("conditioner.embedders.1.model.x.weight", "F16", listOf(4, 4)), Triple("first_stage_model.decoder.conv_in.weight", "F16", listOf(4, 4)),
        ))
        assertEquals("SDXL", xl.engine); assertEquals("model", xl.role)
        val strange = look(safetensors(Triple("cap_embedder.0.weight", "I8", listOf(2560, 64))))
        assertEquals(Fit.NO, strange.fit)
        assertNotNull(strange.problem)
        // Type 39 is the small format that the phone's chip reads directly. The text reader in it came as "type 39" and was called slow.
        look(gguf("lumina2", Triple("cap_embedder.0.weight", 39, listOf(2560, 64)))).run { assertEquals(Fit.FAST, fit); assertEquals("MXFP4", formats) }
        assertEquals(Fit.CONVERTED, look(gguf("lumina2", Triple("cap_embedder.0.weight", 12, listOf(2560, 64)))).fit)
    }

    @Test fun knowsKandinskyAndItsParts() {
        val main = look(safetensors(
            Triple("audio_text_transformer_blocks.0.attn.key_norm.weight", "F32", listOf(64)), Triple("audio_text_embeddings.in_layer.weight", "F32", listOf(896, 3584)),
            Triple("transformer_blocks.0.feed_forward.in_layer.weight", "I8", listOf(7168, 1792)), notes = mapOf("convrot" to "true"),
        ))
        assertEquals("Kandinsky 6", main.engine); assertEquals("diffusion", main.role); assertEquals(Fit.FAST, main.fit)
        val small = look(safetensors(Triple("encoder.0.weight", "F16", listOf(64, 3, 3, 3)), Triple("decoder.1.weight", "F16", listOf(256, 16, 3, 3)), Triple("decoder.3.conv.0.weight", "F16", listOf(256, 512, 3, 3))))
        assertEquals("tae", small.role); assertEquals(Kind.PART, small.kind)
        // The newer, larger sort numbers its layers in another way.
        assertEquals("tae", look(safetensors(Triple("decoder.0.weight", "F16", listOf(512, 48, 3, 3)), Triple("decoder.1.conv.0.weight", "F16", listOf(512, 1024, 3, 3)))).role)
    }

    @Test fun tellsLorasApart() {
        fun lora(name: String, width: Long) = look(safetensors(Triple(name, "F16", listOf(16, width))))
        assertEquals("Z-Image", lora("diffusion_model.layers.0.attention.to_q.lora_A.weight", 3840).engine)
        assertEquals("LTXAV", lora("diffusion_model.transformer_blocks.0.audio_attn1.to_k.lora_A.weight", 2048).engine)
        assertEquals("SDXL", lora("lora_unet_input_blocks_4_1_transformer_blocks_0_attn2_to_k.lora_down.weight", 2048).engine)
        assertEquals("SD 1.x", lora("lora_unet_down_blocks_0_attentions_0_transformer_blocks_0_attn2_to_k.lora_down.weight", 768).engine)
        assertEquals("Wan 2.2 TI2V", lora("diffusion_model.blocks.0.self_attn.q.lora_A.weight", 3072).engine)
        assertEquals(Kind.LORA, lora("something.lora_A.weight", 8).kind)
        assertNull(lora("something.lora_A.weight", 8).engine)
    }

    /** Reads the start of every file in the catalogue from Hugging Face: HEXPOSURE_ONLINE=1 ./gradlew :core:test */
    @Test fun recognisesEveryFileInTheCatalogue() {
        assumeTrue(System.getenv("HEXPOSURE_ONLINE") != null)
        val http = WebHttp { Keys() }
        val catalogue = Catalogue.builtIn()
        val wrong = ArrayList<String>()
        fun check(file: RemoteFile, role: String, engine: String?) {
            val seen = http.get(file.url, mapOf("Range" to "bytes=0-${Header.LIMIT}")).use { Detect.look(Header.read(BufferedInputStream(it.body, 1 shl 16)), file.name) }
            println("${file.name}: ${seen.kind} ${seen.role} ${seen.engine} ${seen.fit} ${seen.formats}")
            val fits = if (role == "vae" || role == "audio_vae" || role == "hires_model" || role == "upscaler") seen.fit != Fit.NO else seen.fit == Fit.FAST
            if (role == "boost") { if (seen.kind != Kind.LORA) wrong += "${file.name}: $seen"; return }
            if (seen.role != role && !(role == "high_noise" && seen.role == "diffusion") || engine != null && seen.engine != engine || !fits) wrong += "${file.name}: $seen"
        }
        for (family in catalogue.families) {
            family.variants.forEach { check(it.file, it.role, family.engine) }
            family.parts.forEach { check(it.file, it.role, if (it.role == "high_noise" || it.role == "boost") family.engine else null) }
        }
        catalogue.upscalers.forEach { check(it.file, "upscaler", null) }
        assertEquals(emptyList<String>(), wrong)
    }
}
