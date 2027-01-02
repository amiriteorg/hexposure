package run.hexposure.place

import android.graphics.Bitmap
import kotlinx.coroutines.flow.StateFlow
import run.hexposure.core.Catalogue
import run.hexposure.core.Downloader
import run.hexposure.core.Family
import run.hexposure.core.Find
import run.hexposure.core.FindFile
import run.hexposure.core.Installed
import run.hexposure.core.Outline
import run.hexposure.core.Part
import run.hexposure.core.Plan
import run.hexposure.core.Stock
import run.hexposure.core.Variant
import run.hexposure.core.Wish
import run.hexposure.core.Writer
import run.hexposure.data.Download
import run.hexposure.engine.EngineState

/** Where the work is done: on this phone, or on a computer of the user's. Each place has its own models, downloads and queue. */
interface Place {
    /** Empty for this phone, and the address of a computer. */
    val key: String
    val name: String
    val catalogue: Catalogue
    val models: StateFlow<List<Installed>>
    val downloads: StateFlow<List<Download>>
    val state: StateFlow<EngineState>
    val preview: StateFlow<Pair<String, Bitmap>?>
    val stock: Stock
    val outline: Outline
    /** Memory for a model, in GB. */
    val gigabytes: Double
    val free: Long
    /** What has to stay free on the disk. */
    val spare: Long get() = Downloader.SPARE
    val far: Boolean get() = key.isNotEmpty()

    fun plan(wish: Wish): Plan
    /** Begins, or waits behind what is already going on. */
    suspend fun make(id: String, wish: Wish, model: Installed, family: Family)
    fun stop(id: String)
    /** Forgets a finished job on the screen. */
    fun clear()
    /** Gives the memory back. */
    fun rest()

    fun get(family: Family, variant: Variant)
    fun get(family: Family, part: Part)
    /** The language model that helps with the words. */
    fun get(writer: Writer) {}
    /** What the model would read for this wish. Null where nothing helps with the words. `seen` gets the text while it is being written, where that can be seen. */
    suspend fun write(wish: Wish, model: Installed, family: Family, seen: ((String) -> Unit)? = null): String? = null
    /** `role` is what the file turned out to be. */
    fun get(find: Find, file: FindFile, role: String? = null)
    fun pause(name: String? = null)
    fun resume(name: String? = null)
    fun drop(name: String)
    suspend fun remove(item: Installed)

    /** Under which name the app keeps how long things take here. */
    fun clock(family: Family, quality: String): String
}
