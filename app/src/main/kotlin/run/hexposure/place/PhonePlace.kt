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
        val plan = plan(wish)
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
                plan.steps, plan.secondSteps, pictures, null, wish, model.title, family.id, plan.seconds,
            ),
        )
    }

    override fun stop(id: String) = app.engine.stop(id)
    override fun clear() = app.engine.clear()
    override fun rest() = app.engine.rest()

    override fun get(family: Family, variant: Variant) = app.downloads.add(family, variant)
    override fun get(family: Family, part: Part) = app.downloads.add(family, part)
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
