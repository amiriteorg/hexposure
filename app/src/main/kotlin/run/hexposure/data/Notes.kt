package run.hexposure.data

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Bundle
import kotlin.math.ceil
import kotlin.math.roundToInt
import run.hexposure.MainActivity
import run.hexposure.R
import run.hexposure.engine.JobState
import run.hexposure.engine.Stage

/** The notifications about pictures and videos, wherever they are made. */
object Notes {
    const val WORKING = "engine"
    private const val FINISHED = "finished"
    const val FINISHED_NOTE = 3

    fun prepare(context: Context) = context.getSystemService(NotificationManager::class.java).run {
        createNotificationChannel(NotificationChannel(WORKING, context.getString(R.string.channel_engine), NotificationManager.IMPORTANCE_LOW))
        createNotificationChannel(NotificationChannel(FINISHED, context.getString(R.string.channel_finished), NotificationManager.IMPORTANCE_DEFAULT))
    }

    fun open(context: Context): PendingIntent = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)

    /** `small` is the path of a small picture of the result. */
    fun finished(context: Context, done: Boolean, video: Boolean, line: String?, small: String?) {
        prepare(context)
        val picture = if (done && small != null) BitmapFactory.decodeFile(small) else null
        val title = context.getString(if (!done) R.string.stage_failed else if (video) R.string.video_ready else R.string.picture_ready)
        context.getSystemService(NotificationManager::class.java).notify(
            FINISHED_NOTE,
            Notification.Builder(context, FINISHED).setSmallIcon(R.drawable.ic_note).setContentTitle(title).setContentText(line).setContentIntent(open(context)).setAutoCancel(true)
                .apply { if (picture != null) setLargeIcon(picture).setStyle(Notification.BigPictureStyle().bigPicture(picture).bigLargeIcon(null as Bitmap?)) }.build(),
        )
    }

    /** What goes on, and how long it still takes. `ago` is how many seconds old this news is. New versions of Android show it at the top of the screen too. */
    fun working(context: Context, job: JobState?, place: String? = null, ago: Double = 0.0): Notification {
        val text = if (job?.resting == true) context.getString(R.string.resting) else when (job?.stage) {
            null, Stage.WAITING -> context.getString(R.string.engine_ready)
            Stage.LOADING -> context.getString(R.string.stage_loading)
            Stage.READING -> context.getString(R.string.stage_reading)
            Stage.DRAWING -> if (job.steps > 0) context.getString(R.string.stage_drawing_step, minOf(job.step + 1, job.steps), job.steps) else context.getString(R.string.stage_drawing)
            Stage.REFINING -> if (job.steps > 0) context.getString(R.string.stage_refining_step, minOf(job.step + 1, job.steps), job.steps) else context.getString(R.string.stage_refining)
            Stage.DECODING -> context.getString(R.string.stage_decoding)
            Stage.SAVING -> context.getString(R.string.stage_saving)
            Stage.SENDING -> context.getString(R.string.stage_sending)
            Stage.FETCHING -> context.getString(R.string.stage_fetching)
            Stage.DONE -> context.getString(R.string.stage_done)
            Stage.STOPPED -> context.getString(R.string.stage_stopped)
            Stage.FAILED -> context.getString(R.string.stage_failed)
        }
        val run = job?.takeIf { !it.over && !it.resting }
        val left = run?.left?.let { it - ago }?.takeIf { it > 0 }
        val time = left?.let { if (it < 90) context.getString(R.string.seconds, (ceil(it / 5) * 5).toInt()) else context.getString(R.string.minutes, (it / 60).roundToInt()) }
        // What is sent or fetched says itself how far it is.
        val part = if (run == null) null else if (run.stage == Stage.SENDING || run.stage == Stage.FETCHING) run.step.takeIf { it > 0 } else left?.let { (100 * (run.worked + ago) / (run.worked + ago + it)).toInt() }
        return Notification.Builder(context, WORKING).setSmallIcon(R.drawable.ic_note).setContentTitle(job?.title ?: context.getString(R.string.app_name))
            .setContentText(listOfNotNull(time?.let { context.getString(R.string.left, it) }, text, place).joinToString(" · ")).setContentIntent(open(context)).setOnlyAlertOnce(true).setOngoing(job?.over == false)
            // Otherwise Android waits ten seconds with it.
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .apply {
                if (run == null) return@apply
                if (Build.VERSION.SDK_INT < 36) { setProgress(100, part ?: 0, part == null); return@apply }
                setStyle(Notification.ProgressStyle().addProgressSegment(Notification.ProgressStyle.Segment(100)).setProgress(part ?: 0).setProgressIndeterminate(part == null))
                if (time != null) setShortCriticalText(time)
                addExtras(Bundle().apply { putBoolean("android.requestPromotedOngoing", true) })
            }
            .build()
    }
}
