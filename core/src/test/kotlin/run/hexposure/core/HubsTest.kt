package run.hexposure.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class HubsTest {
    private val catalogue = Catalogue.builtIn()
    private fun saved(name: String) = javaClass.getResourceAsStream("/$name")!!.use { it.readBytes().decodeToString() }

    @Test fun readsCivitai() {
        val http = FakeHttp { Triple(200, saved("civitai.json"), emptyMap()) }
        val page = Civitai(http, catalogue, Site.CIVITAI).search(Search(kind = Kind.LORA, family = catalogue.family("ltx25")))
        val find = page.finds.single()
        assertEquals("ltx25", find.family)
        assertEquals(listOf("moves well"), find.triggers)
        assertEquals("https://civitai.com/models/2734359", find.page)
        // A still picture of a video has another address than a small picture of a picture.
        assertTrue(find.picture!!, find.picture!!.endsWith("/anim=false,transcode=true,width=450/preview.jpeg"))
        assertEquals("https://image.civitai.com/x/y/anim=false,width=450/preview.jpeg", Civitai.small("https://image.civitai.com/x/y/original=true/39840876.jpeg"))
        val file = find.files.single()
        assertEquals("8e2799e1272c18bca341ee3da8f2496bde28e00dfedc624e1e6e691cf5667537", file.sha256)
        assertEquals(428150680L, file.size)
        assertTrue(http.asked.single(), "baseModels=LTXV%202.5" in http.asked.single() && "nsfw=false" in http.asked.single())
        assertEquals("https://civitai.com/api/v1/models?limit=2&cursor=991%7C67", page.next)
    }

    @Test fun asksForOneFileAmongSeveralByItsNumber() {
        // As the site answered on 2 January 2027: three files of one version, and the same address for two of them.
        fun file(number: Int, name: String, type: String, ask: String) =
            """{"id": $number, "name": "$name.safetensors", "type": "$type", "sizeKB": $number, "downloadUrl": "https://civitai.red/api/download/models/3228916$ask"}"""
        val files = listOf(
            file(3145276, "r128_v1_1", "Model", ""), file(3145279, "r64_v1_1", "Model", "?type=Model&format=SafeTensor&fp=fp16"),
            file(3145426, "r128_v1", "Model", "?type=Model&format=SafeTensor&fp=fp16"), file(233666, "decoder", "VAE", "?type=VAE&format=SafeTensor"),
        )
        val text = """{"items": [{"id": 1, "name": "Two", "type": "LORA", "modelVersions": [{"id": 3228916, "name": "v1", "files": $files}]}]}"""
        val find = Civitai(FakeHttp { Triple(200, text, emptyMap()) }, catalogue, Site.CIVITAI_RED).search(Search()).finds.single()
        val address = "https://civitai.red/api/download/models/3228916"
        // The site answers 404 to the number of a decoder that belongs to another version, and there is only one decoder to ask for.
        assertEquals(listOf("$address?fileId=3145276", "$address?fileId=3145279", "$address?fileId=3145426", "$address?type=VAE&format=SafeTensor"), find.files.map { it.url })
    }

    @Test fun findsNothingForAModelThatCivitaiDoesNotKnow() {
        val http = FakeHttp { Triple(200, saved("civitai.json"), emptyMap()) }
        assertEquals(0, Civitai(http, catalogue, Site.CIVITAI).search(Search(kind = Kind.LORA, family = catalogue.family("kandinsky6"))).finds.size)
        assertTrue(http.asked.isEmpty())
    }

    @Test fun keepsAdultModelsAwayUnlessAskedForOnCivitaiRed() {
        val adult = saved("civitai.json").replace("\"nsfw\": false", "\"nsfw\": true")
        fun find(text: String, site: Site, wanted: Boolean) =
            Civitai(FakeHttp { Triple(200, text, emptyMap()) }, catalogue, site).search(Search(adult = wanted)).finds.size
        assertEquals(0, find(adult, Site.CIVITAI_RED, false))
        assertEquals(0, find(adult, Site.CIVITAI, true))
        assertEquals(1, find(adult, Site.CIVITAI_RED, true))
        // Whatever the settings say, never these.
        assertEquals(0, find(adult.replace("\"minor\": false", "\"minor\": true"), Site.CIVITAI_RED, true))
        assertEquals(0, find(adult.replace("\"poi\": false", "\"poi\": true"), Site.CIVITAI_RED, true))
    }

    @Test fun leavesOutFilesThatCanHoldPrograms() {
        val pickled = saved("civitai.json").replace("mvmt_ltx_25_500.safetensors", "mvmt.ckpt")
        assertEquals(0, Civitai(FakeHttp { Triple(200, pickled, emptyMap()) }, catalogue, Site.CIVITAI).search(Search()).finds.size)
    }

    @Test fun readsHuggingFace() {
        val http = FakeHttp { url ->
            if ("/tree/" in url) Triple(200, """[{"type":"file","path":"a/x.safetensors","size":120,"lfs":{"oid":"${"b".repeat(64)}"}},{"type":"file","path":"y.ckpt","size":5}]""", emptyMap())
            else if ("search" in url || "filter" in url) Triple(200, saved("huggingface.json"), mapOf("link" to "<https://huggingface.co/api/models?cursor=abc>; rel=\"next\""))
            else Triple(200, """{"sha":"${"c".repeat(40)}"}""", emptyMap())
        }
        val hub = HuggingFace(http, catalogue)
        val page = hub.search(Search(family = catalogue.family("zimage")))
        val find = page.finds.single()
        assertEquals("zimage", find.family)
        assertEquals(Kind.LORA, find.kind)
        assertEquals("https://huggingface.co/somebody/Z-Image-Turbo-DeJPEG-Lora/resolve/main/images/02.png", find.picture)
        assertEquals("https://huggingface.co/api/models?cursor=abc", page.next)
        val file = hub.open(find).files.single()
        assertEquals("https://huggingface.co/${find.id}/resolve/${"c".repeat(40)}/a/x.safetensors", file.url)
        assertEquals("b".repeat(64), file.sha256)
    }

    @Test fun explainsRefusals() {
        val http = FakeHttp { Triple(403, "", emptyMap()) }
        val error = assertThrows(SiteError::class.java) { HuggingFace(http, catalogue).search(Search()) }
        assertTrue(error.message!!, "agree" in error.message!!)
    }

    @Test fun sendsEachKeyOnlyToItsOwnSite() {
        val keys = Keys("hf_x", "civ_y")
        assertEquals("Bearer hf_x", keys.headersFor("huggingface.co")["Authorization"])
        assertEquals("Bearer civ_y", keys.headersFor("civitai.red")["Authorization"])
        for (host in listOf("us.aws.cdn.hf.co", "blobs-b2.civitai.com", "huggingface.co.example.org", "image.civitai.com")) assertTrue(host, keys.headersFor(host).isEmpty())
    }

    @Test fun readsPastedLinks() {
        assertEquals(Link.HubRepo("Lightricks/LTX-2.5"), Link.read("https://huggingface.co/Lightricks/LTX-2.5"))
        assertEquals(Link.HubRepo("a/b", "x/y.gguf"), Link.read("look: https://huggingface.co/a/b/blob/main/x/y.gguf"))
        assertEquals(Link.CivitaiModel(Site.CIVITAI, "2734359", "3448611"), Link.read("https://civitai.com/models/2734359/better-human-motion?modelVersionId=3448611"))
        assertEquals(Link.CivitaiModel(Site.CIVITAI_RED, "5"), Link.read("https://civitai.red/models/5"))
        assertNull(Link.read("https://huggingface.co/datasets/a/b"))
        assertNull(Link.read("https://example.org/models/5"))
    }

    /** The site answers with the whole video when the address is wrong. */
    private fun still(url: String): Boolean {
        val ask = java.net.URI(url).toURL().openConnection()
        ask.setRequestProperty("User-Agent", "hexposure")
        return ask.contentType.startsWith("image/").also { ask.getInputStream().close() }
    }

    /** Asks the real sites: HEXPOSURE_ONLINE=1 ./gradlew :core:test */
    @Test fun worksWithTheRealSites() {
        assumeTrue(System.getenv("HEXPOSURE_ONLINE") != null)
        val http = WebHttp { Keys() }
        for (family in catalogue.families) {
            val search = Search(kind = Kind.LORA, family = family)
            val a = Civitai(http, catalogue, Site.CIVITAI).search(search).finds
            val b = HuggingFace(http, catalogue).search(search).finds
            println("${family.id}: Civitai ${a.size} (${a.firstOrNull()?.title}), Hugging Face ${b.size} (${b.firstOrNull()?.title})")
            assertTrue(a.all { find -> find.files.any { it.family == family.id } })
            assertFalse(a.any { it.adult })
            a.firstOrNull { it.picture != null }?.let { assertTrue(it.picture!!, still(it.picture!!)) }
            assertFalse(b.any { "controlnet" in it.id.lowercase() || "ic-lora" in it.id.lowercase() })
        }
        val page = Civitai(http, catalogue, Site.CIVITAI).search(Search("anime", Kind.MODEL, catalogue.family("sdxl")))
        println("search: " + page.finds.take(3).map { it.title + " " + it.files.first().format })
        val next = Civitai(http, catalogue, Site.CIVITAI).search(Search(kind = Kind.LORA), null).let { Civitai(http, catalogue, Site.CIVITAI).search(Search(kind = Kind.LORA), it.next) }
        assertTrue(next.finds.isNotEmpty())
        val opened = HuggingFace(http, catalogue).byName("unsloth/FLUX.2-VAE")
        assertTrue(opened.files.any { it.sha256 == "d64f3a68e1cc4f9f4e29b6e0da38a0204fe9a49f2d4053f0ec1fa1ca02f9c4b5" })
    }
}
