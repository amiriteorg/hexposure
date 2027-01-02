package run.hexposure.place

import run.hexposure.App
import run.hexposure.core.CantPlan
import run.hexposure.core.Family
import run.hexposure.core.Find
import run.hexposure.core.FindFile
import run.hexposure.core.Installed
import run.hexposure.core.Part
import run.hexposure.core.Plan
import run.hexposure.core.Variant
import run.hexposure.core.Wish
import run.hexposure.core.Writer
import run.hexposure.core.Writing
import run.hexposure.data.Pictures
import run.hexposure.engine.Job
import run.hexposure.engine.JobPicture
import run.hexposure.engine.Native
import java.io.File

class PhonePlace(private val app: App) : Place {
    override val key = ""
    override val name = "This phone"
    override val catalogue get() = app.catalogue
    override val models get() = app.models
    override val downloads get() = app.downloads.items
    override val state get() = app.engine.state
    override val preview get() = app.engine.preview
    override val stock get() = app.library
    override val outline get() = app.planner
    override val gigabytes get() = app.phone().gigabytes
    override val free get() = app.library.folder.usableSpace

    override fun plan(wish: Wish): Plan = app.planner.plan(wish, app.phone(), app.settings.times.factor(wish.family))

    override suspend fun make(id: String, wish: Wish, model: Installed, family: Family) {
        plan(wish)  // Says at once when it can't be done.
        val words = wish.words ?: write(wish, model, family)
        app.words.rest()  // Drawing needs all the memory there is.
        val plan = plan(wish.copy(words = words))
        val pictures = wish.pictures.mapIndexed { i, given ->
            val role = when (given.role) { "start" -> Native.START; "end" -> Native.END; "mask" -> Native.MASK; else -> Native.REFERENCE }
            val from = File(given.path)
            if (!from.isFile) throw CantPlan("One of the pictures is gone. Choose it again.")
            if (role == Native.REFERENCE) JobPicture(role, from.path)
            else JobPicture(role, Pictures.fit(from, plan.width, plan.height, File(app.cacheDir, "jobs/$id-$i.png")).path)
        }
        app.engine.add(
            Job(
                id, title(wish), family.video, File(app.gallery.folder, id).path, plan.open, plan.run, plan.width, plan.height, plan.fps,
                plan.steps, plan.secondSteps, pictures, null, wish, model.title, family.id, plan.seconds, words,
            ),
        )
    }

    /** What the small language model makes of the wish. It can't see pictures, so it is only told that there is one. */
    override suspend fun write(wish: Wish, model: Installed, family: Family, seen: ((String) -> Unit)?): String? {
        val plain = wish.prompt.trim()
        if (!wish.improve || !family.can("improve") || plain.isEmpty() || !app.words.ready) return null
        val roles = wish.pictures.map { it.role }
        val guide = if ("reference" in roles) "edit-picture" else Writing.guide(family.guide, model, "start" in roles)
        val loras = Writing.strong(wish.loras.mapNotNull { use -> app.library.all().firstOrNull { it.file == use.file }?.let { Writing.Known(it.title, it.triggers) to use.weight } })
        if (Writing.long(plain, guide)) return Writing.start(plain, loras, guide)
        val ours = family.variants.any { app.library.of(it.file)?.file == model.file }
        val about = if (ours) Writing.Known(family.title) else Writing.Known(model.title, model.triggers)
        val pictures = when { "reference" in roles -> "the picture, which you can't see"; "start" in roles -> "the first picture of the video is given"; else -> "" }
        val question = Writing.write(guide, Writing.user(plain, loras, wish.seconds.toDouble().takeIf { family.video }, wish.like?.shape ?: wish.shape.title, pictures, about))
        val said = app.words.ask(question, 420, 0.5f, wish.again, seen = seen?.let { show -> { show(Writing.clean(it)) } }) ?: return null
        return Writing.finish(said, plain, loras, guide)
    }

    override fun stop(id: String) = app.engine.stop(id)
    override fun clear() = app.engine.clear()
    override fun rest() = app.engine.rest()

    override fun get(family: Family, variant: Variant) = app.downloads.add(family, variant)
    override fun get(family: Family, part: Part) = app.downloads.add(family, part)
    override fun get(writer: Writer) = app.downloads.add(writer)
    override fun get(find: Find, file: FindFile, role: String?) = app.downloads.add(find, file)
    override fun pause(name: String?) = app.downloads.pause(name)
    override fun resume(name: String?) = app.downloads.resume(name)
    override fun drop(name: String) = app.downloads.drop(name)

    override suspend fun remove(item: Installed) {
        if (app.engine.state.value.now?.over != false) app.engine.rest()
        app.library.remove(item)
        app.refresh()
    }

    override fun clock(family: Family, quality: String) = family.id
}

/** The beginning of what somebody wrote, without half a word at its end. */
internal fun title(wish: Wish): String = wish.prompt.trim().lineSequence().first().let { if (it.length <= 60) it else it.take(60).substringBeforeLast(' ').trimEnd(',', '.', ' ') + "…" }
