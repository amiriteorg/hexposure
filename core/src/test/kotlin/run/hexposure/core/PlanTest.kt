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
        assertEquals(listOf("8"), plan.run("steps")); assertEquals(8, plan.run("sigmas").single().count { it == ',' })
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

    @Test fun everyFamilyHasGoodSizes() = goodSizes(catalogue, planner)

    /** What comes out has exactly the shape that somebody chose, and what the model draws for it is hardly larger. */
    private fun goodSizes(list: Catalogue, outline: Outline) {
        for (family in list.families.filter { !it.changes && !it.larger }) for (quality in family.qualities) for (shape in Shape.entries) {
            val (size, drawn) = outline.frame(family, quality, shape)
            val step = family.recipe.run { secondPass?.takeIf { quality.secondPass }?.sizeStep(sizeStep) ?: sizeStep }
            val name = "${family.id} ${quality.id} ${shape.title} ${size.width}x${size.height} of ${drawn.width}x${drawn.height}"
            assertTrue(name, drawn.width % step == 0 && drawn.height % step == 0)
            family.recipe.secondPass?.takeIf { quality.secondPass }?.let { second ->
                for (side in listOf(drawn.width, drawn.height)) assertTrue(name, second.before(side) % family.recipe.sizeStep == 0 && second.before(side) * second.scale == side.toDouble())
            }
            assertTrue(name, drawn.width.toDouble() * drawn.height / quality.pixels in 0.75..1.25)
            if (family.can("reference")) { assertEquals(name, size, drawn); continue }
            assertEquals(name, 0, size.width * shape.down - size.height * shape.across)
            assertTrue(name, size.width % 2 == 0 && size.height % 2 == 0)
            assertTrue(name, drawn.width - size.width in 0 until step && drawn.height - size.height in 0 until step)
            assertTrue(name, size.width.toDouble() * size.height / (drawn.width * drawn.height) > 0.88)
        }
    }

    @Test fun drawsSizesThatPeopleKnow() {
        val outline = Outline(station, Listed(emptyList()))
        fun size(family: String, quality: String, shape: Shape) = station.family(family)!!.let { f -> outline.frame(f, f.qualities.first { it.id == quality }, shape) }
        assertEquals(Frame(Size(1920, 1080), Size(1920, 1088)), size("ltx25", "most", Shape.WIDE))
        assertEquals(Frame(Size(1080, 1920), Size(1088, 1920)), size("ltx25", "most", Shape.TALL))
        assertEquals(Frame(Size(1280, 720)), size("wan14b", "best", Shape.WIDE))
        assertEquals(Size(1024, 1024), size("zimage", "good", Shape.SQUARE).size)
        assertEquals(Size(1280, 720), size("ltx25", "best", Shape.WIDE).size)
    }

    /** Somebody types a size. It comes out like that, and where that is unwise, the app says so. */
    @Test fun drawsTheSizeThatSomebodyTypes() {
        val outline = Outline(station, Listed(emptyList()))
        val image = station.family("zimage")!!
        fun fit(width: Int, height: Int) = outline.fit(Size(width, height))
        assertEquals(Size(1000, 700), fit(1000, 700))
        assertEquals(Frame(Size(1000, 700), Size(1008, 704)), outline.frame(image, image.qualities.first(), Shape.SQUARE, own = Size(1000, 700)))
        assertEquals(Size(1000, 700), fit(1001, 701))
        assertEquals(Size(1500, 432), fit(1500, 432))
        // Only what no file or computer could take becomes another one.
        assertEquals(Size(64, 64), fit(0, 1))
        for ((wide, tall) in listOf(8000 to 6000, 6000 to 8000, 99999 to 300, 4032 to 4032)) for (family in station.families.filter { !it.changes && !it.larger }) {
            val (size, drawn) = outline.frame(family, family.qualities.last(), Shape.SQUARE, own = Size(wide, tall))
            assertTrue("$wide x $tall becomes $size of $drawn", drawn.width <= 4096 && drawn.height <= 4096 && drawn.width * drawn.height <= 4_500_000 && size.width % 2 == 0 && size.height % 2 == 0)
        }
        assertEquals(4.0 / 3, fit(8000, 6000).ratio, 0.01)
        assertEquals(null, outline.risk(image, Size(1000, 700)))
        assertTrue("larger" in outline.risk(image, Size(2300, 1700))!! && "strips" in outline.risk(image, Size(1800, 500))!! && "small" in outline.risk(image, Size(256, 256))!!)
        assertEquals("good", outline.near(image, Size(1000, 1000)).id)
        val here = listOf(Installed("a/z.safetensors", "Z", Kind.MODEL, "diffusion", "zimage")) + image.parts.map { Library.item(image, it) }
        val plan = Outline(station, Listed(here)).order(Wish("zimage", "a/z.safetensors", "A fox", size = Size(1000, 700)))
        assertEquals(listOf(1008, 704), listOf(plan.width, plan.height))
        assertEquals(Size(1000, 700), plan.size)
    }

    /** The engine rounds other sizes up, and then the result isn't what the app promised. */
    @Test fun usesTheSizesTheEngineUses() {
        val steps = mapOf("ltx25" to 32, "wan5b" to 32, "wan14b" to 16, "qwen21" to 32, "klein4" to 16, "zimage" to 16)
        for ((id, step) in steps) assertEquals(id, 0, catalogue.family(id)!!.recipe.sizeStep % step)
    }

    /** A clip of 544 x 736 came out of a real phone with a line down the middle, because the decoder ran out of memory. */
    @Test fun leavesMemoryForTheDecoder() {
        val wan = planner.plan(wish("wan5b").copy(shape = Shape.PORTRAIT), onePlus15)
        assertEquals(Frame(Size(528, 704), Size(544, 704)), Frame(wan.size, Size(wan.width, wan.height)))
        assertEquals(listOf("1"), wan.run("vae_temporal_tiling"))
        assertEquals(listOf("temporal_tile_frames=2"), wan.run("vae_tiling_args"))
        assertTrue(wan.run("vae_tiling").isEmpty())
        // The drawing model makes room before the decoder begins.
        assertEquals("te=disk,diffusion=disk,vae=disk", wan.open("params_backend"))
        assertEquals(null, wan.open("max_vram"))
        // The large decoder needed pieces for the largest size. The one that took its place doesn't.
        assertTrue(planner.plan(wish("wan5b", "best"), onePlus15).run("vae_tiling").isEmpty())
        val large = planner.plan(wish("ltx25", "best").copy(seconds = 10), onePlus15)
        assertEquals(listOf("1"), large.run("vae_tiling"))
        assertEquals(listOf("0.625x0.625"), large.run("vae_part"))
        assertEquals(listOf("1"), planner.plan(wish("ltx25", "best").copy(seconds = 10), onePlus15).run("vae_temporal_tiling"))
        assertTrue(planner.plan(wish("klein4"), onePlus15).run("vae_temporal_tiling").isEmpty())
    }

    @Test fun samplesTheFastVideoModelTheWayItWasTrained() {
        val plan = planner.plan(wish("wan5b"), onePlus15)
        assertEquals(listOf("lcm"), plan.run("sampler"))
        assertEquals(listOf("1.0,0.757,0.522,0.0"), plan.run("sigmas"))
        assertEquals(3, plan.steps)
    }

    /** The first pictures of a clip from words come out too hard and colourful, so they are made and left out. */
    @Test fun leavesOutThePicturesBeforeTheModelSettles() {
        val words = planner.plan(wish("wan5b"), onePlus15)
        assertEquals(121, words.frames)
        assertEquals(listOf("125", "4"), words.run("frames") + words.run("skip"))
        val picture = planner.plan(wish("wan5b").copy(pictures = listOf(Given("start", "fox.png"))), onePlus15)
        assertEquals(listOf("121"), picture.run("frames") + picture.run("skip"))
        // The full file reads the start picture, the super decoder makes the video.
        assertTrue(words.open("vae")!!.endsWith("wan2.2_vae.safetensors") && words.open("tae")!!.endsWith("taew2_2_super.safetensors"))
    }

    @Test fun plansKandinsky() {
        fun words(text: String) = planner.plan(wish("kandinsky6").copy(prompt = text), onePlus15).run("prompt").single()
        val plan = planner.plan(wish("kandinsky6", "quick").copy(seconds = 3), onePlus15)
        assertEquals(Triple(512, 288, 73), Triple(plan.width, plan.height, plan.frames))
        assertEquals(listOf("6"), plan.run("steps")); assertEquals(6, plan.steps)
        assertTrue(plan.run("hires").isEmpty()); assertEquals(0, plan.secondSteps)
        // Good: small first, then half as large again. Kandinsky has no file of its own that enlarges.
        val good = planner.plan(wish("kandinsky6", "good"), onePlus15)
        assertEquals(768 to 432, good.width to good.height)
        assertEquals(listOf("512", "288"), good.run("width") + good.run("height"))
        assertEquals(listOf("1", "1.5"), good.run("hires") + good.run("hires_scale"))
        assertTrue(good.run("hires_model").isEmpty())
        assertEquals(5 to 2, good.steps to good.secondSteps)
        assertEquals("0.652,0.333,0.0", good.run("hires_sigmas").single())
        assertEquals(listOf("10"), planner.plan(wish("kandinsky6", "good").copy(steps = 10), onePlus15).run("steps"))
        assertEquals(listOf("12"), planner.plan(wish("kandinsky6", "quick").copy(steps = 12), onePlus15).run("steps"))
        // The engine has the list of steps that the model was distilled for, and uses it when nobody gives another one.
        assertTrue(plan.run("sigmas").isEmpty() && plan.run("scheduler").isEmpty() && plan.run("shift").isEmpty())
        assertTrue(plan.open("tae")!!.endsWith("taehv-hunyuan-f16.safetensors"))
        assertEquals(null, plan.open("vae"))
        assertEquals(null, plan.open("max_vram"))
        assertEquals("She smiles: <S> Good morning. <E> Then “ ” and a cup.", words("She smiles: \"Good morning.\" Then “ ” and a cup."))
        assertEquals("A man says <S> hi <E>\n<AUDCAP> rain on a roof <ENDAUDCAP>", words("A man says “hi”\nSound: rain on a roof"))
        // Marks that somebody wrote stay as they are.
        assertEquals("<S> hi <E> \"no\"", words("<S> hi <E> \"no\""))
        assertEquals("a \"b\"", planner.plan(wish("ltx25").copy(prompt = "a \"b\""), onePlus15).run("prompt").single())
    }

    /** The engine's own list ends with a step from 0.001 to 0. It takes as long as the others and changes nothing. */
    @Test fun wastesNoStep() {
        val picture = arrayOf(Given("start", "/a.jpg"))
        fun sigmas(id: String, steps: Int? = null) = planner.plan(wish(id, "good", *picture).copy(steps = steps), onePlus15).run("sigmas").single().split(',').map { it.toDouble() }
        // The lists of the makers: lightx2v's four places with a shift of 5, and Krea's mu of 1.15.
        assertEquals(listOf(1.0, 0.9375, 0.83333, 0.625, 0.0), sigmas("wan14b"))
        for ((mine, theirs) in sigmas("krea2").zip(listOf(1.0, 0.95672, 0.90453, 0.84035, 0.75951, 0.65457, 0.51284, 0.3109, 0.0))) assertEquals(theirs, mine, 1e-4)
        for (steps in listOf(4, 8, 20)) sigmas("zimage", steps).run {
            assertEquals(steps + 1, size)
            assertTrue("$this", zipWithNext().all { (a, b) -> a - b > 0.01 })
        }
    }

    @Test fun drawsInTwoStepsWithTheExtraFile() {
        val ltx = catalogue.family("ltx25")!!
        val extra = ltx.parts.first { it.role == "boost" }
        val plan = planner.plan(wish("ltx25", "fast"), onePlus15)
        assertEquals(listOf("1.0,0.909375,0.0"), plan.run("sigmas"))
        assertEquals(listOf("euler_a"), plan.run("sampler"))
        assertEquals(listOf("2"), plan.run("steps")); assertEquals(2, plan.steps); assertEquals(0, plan.secondSteps)
        assertEquals("1.0|0|" + library.path(library.of(extra.file)!!).path, plan.run("lora").single())
        assertEquals("HTP0=5.8", plan.open("max_vram"))
        assertTrue(plan.seconds < planner.plan(wish("ltx25", "quick"), onePlus15).seconds)
        assertTrue(planner.plan(wish("ltx25"), onePlus15).run("lora").isEmpty())
        // The model is complete without it.
        library.remove(library.of(extra.file)!!)
        assertTrue(library.missing(ltx, ltx.variants.first()).isEmpty())
        assertEquals(8, planner.plan(wish("ltx25", "quick"), onePlus15).steps)
        assertTrue(assertThrows(CantPlan::class.java) { planner.plan(wish("ltx25", "fast"), onePlus15) }.message!!.contains("one more file"))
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
        // The engine adds the two together, and the model was made for four.
        assertEquals(listOf("2"), plan.run("high_noise_steps"))
        assertEquals(listOf("2"), plan.run("steps"))
        assertEquals(4, plan.steps)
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

    @Test fun filesWithTheSameNameGetTheirOwnPlace() {
        val find = Find(Site.CIVITAI, "77", "A style", kind = Kind.LORA, page = "https://civitai.com/models/77")
        val one = Library.place(find, FindFile("style.safetensors", "https://civitai.com/api/download/models/1", sha256 = "a".repeat(64), version = "v1"))
        val two = Library.place(find, FindFile("style.safetensors", "https://civitai.com/api/download/models/2", sha256 = "b".repeat(64), version = "v2"))
        assertTrue("$one $two", one != two && one.startsWith("civitai_77/") && one.endsWith(".safetensors"))
        assertEquals(one, Library.place(find, FindFile("style.safetensors", "https://civitai.com/api/download/models/1?x=y", sha256 = "a".repeat(64))))
        val plain = find.copy(site = Site.HUGGING_FACE)
        assertTrue(Library.place(plain, FindFile("x.gguf", "https://huggingface.co/a/b/resolve/r/low/x.gguf")) != Library.place(plain, FindFile("x.gguf", "https://huggingface.co/a/b/resolve/r/high/x.gguf")))
    }

    @Test fun cleansNamesFromOtherPeople() {
        assertEquals("_.._etc_passwd", Library.clean("../../etc/passwd").also { assertFalse('/' in it) })
        assertEquals("model", Library.clean("..."))
    }

    /** The list that the station on a computer gives to the app. It is the same kind of list as the phone's own. */
    private val station = Catalogue.read(File("../station/catalogue.json").readText())

    @Test fun ordersFromAComputer() {
        val video = station.family("ltx25")!!
        val here = video.parts.filter { it.extra == null }.map { Library.item(video, it).copy(sha256 = it.file.sha256) } + Library.item(video, video.variants.last())
        val outline = Outline(station, Listed(here))
        val wish = Wish("ltx25", here.last().file, "A fox", shape = Shape.WIDE, quality = "best")
        val plan = outline.order(wish)
        assertEquals(listOf(1280, 768, 121, 24, 8), listOf(plan.width, plan.height, plan.frames, plan.fps, plan.steps))
        assertEquals(Size(1280, 720), plan.size)
        assertEquals("ltx25-4bit", video.variants.first { 12.9 >= it.ram }.id)
        assertEquals("Second pass is missing. Open Models and finish the download.", assertThrows(CantPlan::class.java) { Outline(station, Listed(here.filter { it.role != "hires_model" })).order(wish) }.message)
        assertEquals("The model is no longer there.", assertThrows(CantPlan::class.java) { outline.order(wish.copy(model = "x")) }.message)
        val own = Installed("civitai_1/x.safetensors", "Own", Kind.MODEL, "model", "sdxl", base = "SDXL Lightning")
        assertEquals(station.family("sdxl")!!.faster.first { f -> f.match.any { it == "SDXL Lightning" } }.steps, Outline(station, Listed(listOf(own))).order(Wish("sdxl", own.file, "A fox")).steps)
    }

    @Test fun everyFamilyOfTheComputerHasGoodSizes() {
        val outline = Outline(station, Listed(emptyList()))
        goodSizes(station, outline)
        for (family in station.families.filter { it.video }) for (seconds in family.seconds) assertEquals(1, outline.frames(family, seconds) % family.recipe.frameStep)
    }

    /** What begins with a photo keeps all of it. Before, up to a twentieth was cut off, and before that it was cut to the nearest of five shapes. */
    @Test fun takesTheShapeOfAGivenPicture() {
        val photos = listOf(Size(4032, 3024), Size(3024, 4032), Size(6000, 4000), Size(1080, 2400), Size(1920, 1080), Size(2048, 870), Size(1080, 1350), Size(777, 777), Size(1000, 999), Size(1179, 2556), Size(613, 411))
        for (list in listOf(station, catalogue)) for (family in list.families.filter { !it.changes && !it.larger }) for (quality in family.qualities) for (photo in photos) {
            val (size, drawn) = Outline(list, Listed(emptyList())).frame(family, quality, Shape.SQUARE, photo)
            val step = family.recipe.sizeStep
            val name = "${family.id} ${quality.id} ${photo.width}x${photo.height}: ${size.width}x${size.height} of ${drawn.width}x${drawn.height}"
            assertTrue(name, drawn.width % step == 0 && drawn.height % step == 0 && drawn.width >= size.width && drawn.height >= size.height)
            assertTrue(name, drawn.width.toDouble() * drawn.height / quality.pixels in 0.72..1.3)
            val cut = kotlin.math.abs(kotlin.math.ln(size.ratio / photo.ratio))
            assertTrue("$name cuts $cut", cut < if (!family.can("reference")) 0.0061 else if (step >= 64) 0.075 else 0.03)
        }
        val image = station.family("zimage")!!
        fun shaped(photo: Size) = Outline(station, Listed(emptyList())).size(image, image.qualities.first { it.id == "good" }, Shape.SQUARE, photo)
        assertEquals(Size(1248, 832), shaped(Size(6000, 4000)))
        assertEquals(Size(1024, 1024), shaped(Size(1000, 999)))
        // A strip that is longer than anything the models saw is cut.
        assertEquals(2.5, shaped(Size(9000, 1000)).ratio, 0.05)
    }

    @Test fun namesShapesAsPhotographersDo() {
        val names = mapOf(Size(4032, 3024) to "4:3", Size(3024, 4032) to "3:4", Size(6000, 4000) to "3:2", Size(1080, 1920) to "9:16", Size(1366, 768) to "16:9", Size(1000, 999) to "1:1", Size(2048, 870) to "2.35:1", Size(1080, 2400) to "1:2.22", Size(1080, 1350) to "4:5")
        assertEquals(names, names.mapValues { it.key.shape })
    }

    @Test fun makesFinishedThingsLarger() {
        val outline = Outline(station, Listed(emptyList()))
        val (films, pictures) = station.larger(true)!! to station.larger(false)!!
        fun sizes(tool: Family, width: Int, height: Int) = outline.larger(tool, width, height).map { (q, s) -> "${q.id} ${s.width}x${s.height}" }
        assertEquals(listOf("hd 1920x1080", "2k 2560x1440", "4k 3840x2160"), sizes(films, 1024, 576))
        assertEquals(listOf("hd 1088x1920", "2k 1446x2550", "4k 2168x3826"), sizes(films, 1088, 1920))
        assertEquals(listOf("4k 3840x2160"), sizes(films, 3840, 2160))
        assertEquals(emptyList<String>(), sizes(films, 7680, 4320))
        assertEquals(listOf("hd 1670x1242", "2k 2228x1656", "4k 3340x2482", "8k 6682x4966"), sizes(pictures, 1184, 880))
        for ((quality, size) in outline.larger(films, 736, 544)) assertEquals(quality, outline.quality(films, size))
        // Measured: 67 s, 108 s with the time that it takes to load the models, and 296 s for 32 seconds of video.
        assertEquals(67.0, outline.larger(films, Size(1920, 1080), 121, null), 10.0)
        assertEquals(108.0, outline.larger(films, Size(3840, 2160), 121, null), 20.0)
        assertEquals(50.0, outline.larger(pictures, Size(4736, 3520), 1, null), 10.0)
        assertEquals(Kind.UPSCALER, Library.item(films, films.variants.first()).kind)
        assertEquals(films, station.family("enlarge_video"))
        assertEquals(null, Catalogue.builtIn().larger(true))
    }

    @Test fun readsThingsFromANewerComputer() {
        val one = Catalogue.json.decodeFromString(Installed.serializer(), """{"file":"a.safetensors","title":"A","kind":"CHECKPOINT","role":"diffusion","more":1}""")
        assertEquals(Kind.OTHER, one.kind)
    }

    @Test fun changesAPieceOfAVideo() {
        // The same model, but measured once: 61 pictures in 120 seconds.
        val bernini = Catalogue.json.decodeFromString(Family.serializer(), """{"id":"b","title":"Bernini","makes":"video","takes":"video","engine":"x","licence":{"name":"n","url":"u"},
            "recipe":{"steps":4,"sizeStep":16,"frameStep":4,"fps":16,"needs":"source","most":81},"qualities":[{"id":"quick","title":"Quick","pixels":235520}],"abilities":["source","reference"],
            "speed":{"pixels":235520,"frames":61,"steps":4,"seconds":120,"from":"a card"}}""")
        val here = Installed("b.safetensors", "Bernini", Kind.MODEL, "diffusion", family = "b")
        val outline = Outline(station.copy(families = listOf(bernini)), Listed(listOf(here)))
        val film = Film(1921, 1080, 20.0, 30)
        val wish = Wish("b", here.file, "Take the dog away.", quality = "quick", pictures = listOf(Given("source", "/a.mp4")), film = film, begin = 3.0, length = 4.0)
        val plan = outline.order(wish)
        // It comes back as it was: as large, and with all its pictures. The model sees every second one.
        assertEquals(listOf(1920, 1080, 120, 30), listOf(plan.width, plan.height, plan.frames, plan.fps))
        assertEquals(120.0, plan.seconds, 1.0)
        assertEquals(160 / 30.0, outline.longest(bernini, film), 0.001)
        assertEquals(160, outline.order(wish.copy(length = 15.0)).frames)
        assertEquals(30, outline.order(wish.copy(begin = 19.0)).frames)
        // One picture is tried out first. It keeps the size of the video too.
        val one = outline.order(wish.copy(trial = true))
        assertEquals(listOf(1920, 1080, 1), listOf(one.width, one.height, one.frames))
        assertEquals(31.5, one.seconds, 1.0)
        // A computer that goes on where a piece ended changes more of it.
        val long = bernini.copy(recipe = bernini.recipe.copy(longest = 309))
        assertEquals(20.0, outline.longest(long, film), 0.001)
        assertEquals(616 / 30.0, outline.longest(long, film.copy(seconds = 90.0)), 0.001)
        // A film with 24 pictures has pieces of almost seven seconds, and a short one is shorter.
        assertEquals(160 / 24.0, outline.longest(bernini, film.copy(rate = 24)), 0.001)
        assertEquals(2.0, outline.longest(bernini, film.copy(seconds = 2.0)), 0.001)
        assertEquals("Bernini needs a video to change.", assertThrows(CantPlan::class.java) { outline.order(wish.copy(pictures = emptyList())) }.message)
    }

    @Test fun findsTheHalvesOfALora() {
        val names = mapOf(
            "a/style_high_noise.safetensors" to Half.HIGH, "a/Style-HN-v2.safetensors" to Half.HIGH, "a/wan22-style-H-e8.safetensors" to Half.HIGH, "a/WAN22LowNoise_x.safetensors" to Half.LOW,
            "a/low_poly.safetensors" to null, "a/lowpoly_high.safetensors" to Half.HIGH, "a/style.safetensors" to null, "a/highlights.safetensors" to null, "a/slow_motion_LN.safetensors" to Half.LOW,
            "a/high_quality_low.safetensors" to Half.LOW, "a/Morphi2vHigh.safetensors" to Half.HIGH, "a/SlowPan.safetensors" to null, "a/XLR_look.safetensors" to null,
        )
        assertEquals(names, names.mapValues { Half.of(it.key) })
        val page = listOf("pan_v1_high.safetensors", "pan_v1_low.safetensors", "pan_v2_high.safetensors", "pan_v2_low.safetensors", "pan.safetensors")
        assertEquals("pan_v2_low.safetensors", Half.twin(page[2], page) { it })
        assertEquals("pan_v1_high.safetensors", Half.twin(page[1], page) { it })
        assertEquals(null, Half.twin(page[4], page) { it })
    }

    /** Seconds for LTX-2.5 on an RTX 5070 Ti Laptop with the driver 617.42. The time grows with the size there, and not faster. */
    @Test fun guessesTheTimeOfAGraphicsCard() {
        val family = station.family("ltx25")!!
        val here = family.parts.filter { it.extra == null }.map { Library.item(family, it).copy(sha256 = it.file.sha256) } + Library.item(family, family.variants.last())
        for ((quality, length, real) in listOf(Triple("quick", 5, 28), Triple("good", 5, 39), Triple("good", 10, 74), Triple("best", 5, 55), Triple("most", 5, 160))) {
            val guess = Outline(station, Listed(here)).order(Wish("ltx25", here.last().file, "A fox", quality = quality, seconds = length, shape = Shape.WIDE)).seconds
            assertEquals("$quality, $length s", real.toDouble(), guess, real * 0.15)
        }
    }
}
