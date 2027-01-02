package run.hexposure.core

import kotlinx.serialization.Serializable
import java.io.File

/** A file on the phone that the engine can use. */
@Serializable
data class Installed(
    val file: String,
    val title: String,
    /** A newer computer can know kinds that this app doesn't. */
    val kind: Kind = Kind.OTHER,
    val role: String,
    /** Catalogue family. Parts belong to several families, so theirs is empty. */
    val family: String? = null,
    val size: Long = 0,
    val sha256: String? = null,
    val fit: Fit = Fit.FAST,
    val formats: String = "",
    val base: String? = null,
    val page: String? = null,
    val picture: String? = null,
    val triggers: List<String> = emptyList(),
    val adult: Boolean = false,
    val note: String? = null,
    /** What its page says. Null until somebody has asked. */
    val lore: Lore? = null,
)

/** The models that are in one place: on this phone, or on a computer of the user's. */
interface Stock {
    fun all(): List<Installed>

    fun of(file: RemoteFile): Installed? =
        all().firstOrNull { file.sha256 != null && it.sha256 == file.sha256 } ?: all().firstOrNull { it.file == Library.place(file) && it.size == file.size }

    /** All files that a catalogue model needs: the main one, then its parts. */
    fun missing(family: Family, variant: Variant?): List<RemoteFile> =
        (listOfNotNull(variant?.file) + family.parts.filter { it.extra == null }.map { it.file }).filter { of(it) == null }
}

/** A list that somebody else keeps. */
class Listed(private val items: List<Installed>) : Stock {
    override fun all() = items
}

@Serializable
private data class Shelf(val format: Int = 1, val items: List<Installed> = emptyList())

/** The model folder and its list. Only files that are really there count, whatever the list says. */
class Library(val folder: File) : Stock {
    private val list = File(folder, "library.json")
    private var items: List<Installed> = load()

    @Synchronized
    override fun all(): List<Installed> = items

    fun path(item: Installed): File = File(folder, item.file)

    @Synchronized
    fun add(item: Installed) {
        items = items.filter { it.file != item.file } + item
        save()
    }

    /** Writes down what a page says about a file that is still there. */
    @Synchronized
    fun tell(file: String, lore: Lore) {
        items = items.map { if (it.file == file) it.copy(lore = lore) else it }
        save()
    }

    /** Removes the file as well. Returns how many bytes that freed. */
    @Synchronized
    fun remove(item: Installed): Long {
        val path = path(item)
        val freed = path.length()
        listOf("", ".part", ".marks").forEach { File(path.path + it).delete() }
        items = items.filter { it.file != item.file }
        save()
        return freed
    }

    /** Finds files that were copied into the folder with a cable or another app. */
    @Synchronized
    fun rescan(look: (File) -> Installed?): Int {
        val there = items.filter { File(folder, it.file).isFile }
        val known = there.mapTo(HashSet()) { it.file }
        val fresh = folder.walkTopDown().maxDepth(4)
            .filter { it.isFile && (it.extension == "safetensors" || it.extension == "gguf") }
            .filter { it.relativeTo(folder).invariantSeparatorsPath !in known }
            .mapNotNull(look).toList()
        if (fresh.isNotEmpty() || there.size != items.size) {
            items = there + fresh
            save()
        }
        return fresh.size
    }

    private fun load(): List<Installed> = try {
        Catalogue.json.decodeFromString(Shelf.serializer(), list.readText()).items.filter { File(folder, it.file).isFile }
    } catch (_: Exception) {
        emptyList()
    }

    private fun save() {
        folder.mkdirs()
        val next = File(folder, "library.json.new")
        next.writeText(Catalogue.json.encodeToString(Shelf.serializer(), Shelf(items = items)))
        next.renameTo(list)
    }

    companion object {
        /** Repositories use the same file names for different things, so each one has its own folder. */
        fun place(file: RemoteFile): String = clean(file.repo.replace('/', '_')) + "/" + clean(file.name)

        /**
         * The place of a file from a hub. Versions and folders there often use one name for different files, so the
         * name gets a mark made from its contents, or from its address when the site doesn't say what the contents are.
         */
        fun place(find: Find, file: FindFile): String {
            val folder = clean(find.site.name.lowercase() + "_" + find.id.replace('/', '_'))
            val mark = file.sha256?.take(8) ?: Downloader.short(file.url)
            val name = clean(file.name)
            return "$folder/" + name.substringBeforeLast('.').take(100) + "-" + mark.lowercase() + "." + name.substringAfterLast('.')
        }

        fun item(family: Family, variant: Variant) = Installed(
            place(variant.file), if (family.variants.size == 1) family.title else family.title + ", " + variant.title,
            if (family.larger) Kind.UPSCALER else Kind.MODEL, variant.role, family.id, variant.file.size, page = "https://huggingface.co/${variant.file.repo}",
        )

        fun item(family: Family, part: Part) = Installed(
            place(part.file), part.title + " · " + family.title, Kind.PART, part.role,
            size = part.file.size, page = "https://huggingface.co/${part.file.repo}",
        )

        fun item(writer: Writer) = Installed(place(writer.file), writer.title, Kind.PART, writer.role, size = writer.file.size, page = "https://huggingface.co/${writer.file.repo}")

        /** Something from a hub. */
        fun item(find: Find, file: FindFile) = Installed(
            place(find, file), find.title + if (find.files.size > 1 && file.version != null) " · ${file.version}" else "", find.kind,
            if (find.kind == Kind.LORA) "lora" else "model", file.family ?: find.family, file.size, file.sha256,
            base = file.base ?: find.base, page = find.page, picture = find.picture, triggers = file.triggers.ifEmpty { find.triggers }, adult = find.adult,
        )

        /** What the catalogue says about a file at this place. Null when it isn't from the catalogue, or isn't complete. */
        fun listed(catalogue: Catalogue, path: String, size: Long): Installed? {
            fun here(file: RemoteFile) = place(file) == path && file.size == size
            catalogue.writer?.takeIf { here(it.file) }?.let { return item(it) }
            return catalogue.families.firstNotNullOfOrNull { family ->
                family.variants.firstOrNull { here(it.file) }?.let { item(family, it) } ?: family.parts.firstOrNull { here(it.file) }?.let { item(family, it) }
            }
        }

        /** File names come from other people: no folders, no dots at the start, nothing strange. */
        fun clean(name: String): String =
            name.replace(Regex("[^A-Za-z0-9._ ()\\-]"), "_").trimStart('.', ' ').take(120).ifEmpty { "model" }
    }
}
