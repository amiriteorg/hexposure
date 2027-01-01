package run.hexposure.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.RandomAccessFile

class PlanTest {
    @get:Rule val folder = TemporaryFolder()
    private val catalogue = Catalogue.builtIn()
    private lateinit var library: Library
    private lateinit var planner: Planner
    private val onePlus15 = Phone(ram = 16_500_000_000, free = 10_000_000_000, npu = 81)

    @Before fun fill() {
        library = Library(folder.root)
        planner = Planner(catalogue, library)
        for (family in catalogue.families) {
            family.variants.forEach { put(it.file, Kind.MODEL, it.role, family.id) }
            family.parts.forEach { put(it.file, Kind.PART, it.role, null) }
        }
    }

    private fun put(file: RemoteFile, kind: Kind, role: String, family: String?) {
        val path = File(folder.root, Library.place(file))
        path.parentFile!!.mkdirs()
        // Files without contents that say they are large, so that the list accepts them.
        RandomAccessFile(path, "rw").use { it.setLength(1) }
        library.add(Installed(Library.place(file), file.name, kind, role, family, file.size, file.sha256))
    }

    private fun wish(family: String, quality: String = "good", vararg pictures: Given) =
        Wish(family, library.all().first { it.family == family }.file, "A fox", quality = quality, shape = Shape.WIDE, pictures = pictures.toList())

    private fun Plan.run(name: String) = run.filter { it.startsWith("$name=") }.map { it.substringAfter('=') }
    private fun Plan.open(name: String) = open.filter { it.startsWith("$name=") }.map { it.substringAfter('=') }.singleOrNull()

    @Test fun plansAVideoInTwoPasses() {
        val plan = planner.plan(wish("ltx25", "best"), onePlus15)
        assertEquals(1280 to 704, plan.width to plan.height)
        assertEquals(listOf("640"), plan.run("width"))
        assertEquals(listOf("352"), plan.run("height"))
        assertEquals(121, plan.frames)
        assertEquals(8, plan.steps); assertEquals(3, plan.secondSteps)
        assertEquals("0.85,0.725,0.421875,0.0", plan.run("hires_sigmas").single())
        assertTrue(plan.run("steps").isEmpty())
        // 38 GB of files on a phone with 16 GB: read from storage in parts.
        assertEquals("te=disk,diffusion=disk,vae=disk", plan.open("params_backend"))
        assertEquals("HTP0=7.0", plan.open("max_vram"))
        assertTrue(plan.open("audio_vae")!!.endsWith("ltx-2.5-audio-vae-bf16.safetensors"))
    }

    @Test fun keepsSmallModelsInMemory() {
        val plan = planner.plan(wish("zimage").copy(model = library.all().first { it.file.endsWith("zimage_turbo_w4a4.safetensors") }.file), onePlus15)
        assertEquals(null, plan.open("params_backend"))
        assertEquals("diffusion=HTP0,te=HTP0,vae=HTP0", plan.open("backend"))
        assertEquals(listOf("8"), plan.run("steps"))
        val small = planner.plan(wish("zimage"), onePlus15.copy(free = 6_000_000_000, ram = 12_000_000_000))
        assertEquals("te=disk,diffusion=disk,vae=disk", small.open("params_backend"))
        assertEquals(null, planner.plan(wish("zimage"), onePlus15.copy(npu = null)).open("backend"))
    }

    @Test fun everyFamilyHasGoodSizes() {
        for (family in catalogue.families) for (quality in family.qualities) for (shape in Shape.entries) {
            val size = planner.size(family, quality, shape)
            val step = family.recipe.sizeStep * if (quality.secondPass) 2 else 1
            assertTrue("${family.id} $size", size.width % step == 0 && size.height % step == 0)
            val off = (size.width.toLong() * size.height).toDouble() / quality.pixels
            assertTrue("${family.id} ${quality.id} $shape $size", off in 0.8..1.25)
        }
    }

    @Test fun countsFramesTheWayTheModelsNeed() {
        assertEquals(listOf(49, 73, 121, 241), catalogue.family("ltx25")!!.seconds.map { planner.frames(catalogue.family("ltx25")!!, it) })
        assertEquals(81, planner.frames(catalogue.family("wan14b")!!, 5))
    }

    @Test fun saysWhatIsMissing() {
        val needs = assertThrows(CantPlan::class.java) { planner.plan(wish("wan14b"), onePlus15) }
        assertTrue(needs.message!!, "start picture" in needs.message!!)
        library.remove(library.of(catalogue.family("klein4")!!.parts[1].file)!!)
        val part = assertThrows(CantPlan::class.java) { planner.plan(wish("klein4"), onePlus15) }
        assertTrue(part.message!!, "Picture decoder" in part.message!!)
    }

    @Test fun givesEachHalfOfATwoPartModelItsOwnLora() {
        val start = Given("start", "/x.png")
        val loras = listOf("style_high_noise.safetensors", "style_low_noise.safetensors", "plain.safetensors").map { LoraUse(it, it, 0.8) }
        val plan = planner.plan(wish("wan14b", "quick", start).copy(loras = loras), onePlus15)
        assertEquals(listOf("0.8|1", "0.8|0", "0.8|1", "0.8|0"), plan.run("lora").map { it.substringBeforeLast('|') })
        assertEquals(listOf("2"), plan.run("high_noise_steps"))
        assertEquals(listOf("0.8|0"), planner.plan(wish("zimage").copy(loras = loras.take(1)), onePlus15).run("lora").map { it.substringBeforeLast('|') })
    }

    @Test fun usesTheRightStepsForFastCheckpoints() {
        library.add(Installed("own/dreamshaper_lightning.safetensors", "x", Kind.MODEL, "model", "sdxl", 6_600_000_000, base = "SDXL Lightning").also { File(folder.root, "own").mkdirs(); File(folder.root, it.file).writeText("x") })
        val plan = planner.plan(Wish("sdxl", "own/dreamshaper_lightning.safetensors", "x", negative = "blurry", cfg = null), onePlus15)
        assertEquals(listOf("8"), plan.run("steps"))
        assertEquals(listOf("blurry"), plan.run("negative"))
        assertEquals("q8_0", plan.open("weight_type"))
        assertTrue(plan.open("model")!!.endsWith("dreamshaper_lightning.safetensors"))
    }

    @Test fun learnsHowFastThisPhoneIs() {
        val first = planner.plan(wish("klein4"), onePlus15)
        assertEquals("Snapdragon 8 Elite, measured by others", first.from)
        val times = Times().learn("klein4", first.seconds, first.seconds / 2, null)
        val second = planner.plan(wish("klein4"), onePlus15, times.factor("klein4"))
        assertEquals("this phone", second.from)
        assertEquals(first.seconds / 2, second.seconds, 0.01)
        // The same real time again must not move the estimate.
        assertEquals(0.5, times.learn("klein4", second.seconds, second.seconds, 0.5).factor("klein4")!!, 1e-9)
        assertTrue(planner.plan(wish("ltx25", "best"), onePlus15).seconds > 2 * planner.plan(wish("ltx25", "good"), onePlus15).seconds)
    }

    @Test fun theLibraryForgetsDeletedFilesAndFindsNewOnes() {
        val one = library.all().first()
        library.path(one).delete()
        assertFalse(Library(folder.root).all().any { it.file == one.file })
        File(folder.root, "copied.gguf").writeText("x")
        assertEquals(1, library.rescan { Installed(it.name, it.name, Kind.LORA, "lora") })
        assertTrue(Library(folder.root).all().any { it.file == "copied.gguf" })
    }

    @Test fun aReadyMadeFileKeepsItsNameHoweverItArrived() {
        val catalogue = Catalogue.builtIn()
        val klein = catalogue.family("klein4")!!
        val variant = klein.variants.first()
        val model = Library.listed(catalogue, Library.place(variant.file), variant.file.size)!!
        assertEquals("klein4", model.family)
        assertEquals(Kind.MODEL, model.kind)
        assertTrue(model.title.startsWith(klein.title))
        val part = klein.parts.first()
        assertEquals(Kind.PART, Library.listed(catalogue, Library.place(part.file), part.file.size)!!.kind)
        assertEquals(null, Library.listed(catalogue, Library.place(variant.file), 12))
        assertEquals(null, Library.listed(catalogue, "somebody_else/" + variant.file.name, variant.file.size))
    }

    @Test fun cleansNamesFromOtherPeople() {
        assertEquals("_.._etc_passwd", Library.clean("../../etc/passwd").also { assertFalse('/' in it) })
        assertEquals("model", Library.clean("..."))
    }
}
