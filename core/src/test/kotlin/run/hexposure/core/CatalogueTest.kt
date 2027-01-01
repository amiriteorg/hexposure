package run.hexposure.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogueTest {
    private val catalogue = Catalogue.builtIn()

    // The names that bridge.cpp reads in open().
    private val roles = setOf("model", "diffusion", "high_noise", "clip_l", "clip_g", "t5xxl", "llm", "llm_vision", "vae", "audio_vae", "tae", "hires_model")
    // Becomes a LoRA in run().
    private val extras = setOf("boost")
    // Civitai has no name for these. Looked up on 1 January 2027.
    private val notOnCivitai = setOf("kandinsky6")

    @Test fun everyFileIsPinnedAndHasAChecksum() {
        val files = catalogue.families.flatMap { f -> f.variants.map { it.file } + f.parts.map { it.file } } + catalogue.upscalers.map { it.file }
        assertTrue(files.size > 20)
        for (file in files) {
            assertEquals(file.path, 40, file.rev.length)
            assertEquals(file.path, 64, file.sha256?.length)
            assertTrue(file.path, file.size > 1_000_000)
            assertTrue(file.path, file.name.endsWith(".safetensors") || file.name.endsWith(".gguf"))
            assertTrue(file.url.startsWith("https://huggingface.co/"))
        }
    }

    @Test fun everyFamilyIsComplete() {
        assertEquals(catalogue.families.size, catalogue.families.map { it.id }.toSet().size)
        for (family in catalogue.families) {
            assertTrue(family.id, family.makes == "picture" || family.makes == "video")
            assertTrue(family.id, family.qualities.isNotEmpty())
            assertTrue(family.id, family.licence.url.startsWith("https://"))
            assertTrue(family.id, family.hub.isNotEmpty() && (family.civitai.isNotEmpty() || family.id in notOnCivitai))
            assertTrue(family.id, (family.variants.map { it.role } + family.parts.filter { it.extra == null }.map { it.role }).all { it in roles })
            assertTrue(family.id, family.parts.filter { it.extra != null }.all { it.role in extras })
            assertEquals(family.id, family.qualities.any { it.boost }, family.recipe.boost != null && family.parts.any { it.role == "boost" })
            if (family.video) assertTrue(family.id, family.seconds.isNotEmpty() && family.recipe.frameStep > 1)
            if (family.qualities.any { it.secondPass }) assertTrue(family.id, family.recipe.secondPass != null)
            // LTX has a model of its own that enlarges. For the others the engine does it.
            assertEquals(family.id, family.id == "ltx25", family.parts.any { it.role == "hires_model" })
        }
    }

    @Test fun findsFamiliesByTheNamesThatTheSitesUse() {
        assertEquals("ltx25", catalogue.byCivitaiBase("LTXV 2.5")?.id)
        assertEquals("sdxl", catalogue.byCivitaiBase("Illustrious")?.id)
        assertEquals("zimage", catalogue.byHubTags(listOf("lora", "base_model:adapter:Tongyi-MAI/Z-Image-Turbo"))?.id)
        assertNull(catalogue.byCivitaiBase("MiniMax H3"))
    }
}
