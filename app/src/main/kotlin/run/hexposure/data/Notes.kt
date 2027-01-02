package run.hexposure.data

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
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

    fun working(context: Context, job: JobState?, place: String? = null): Notification {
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
        return Notification.Builder(context, WORKING).setSmallIcon(R.drawable.ic_note).setContentTitle(job?.title ?: context.getString(R.string.app_name))
            .setContentText(if (place == null) text else "$place · $text").setContentIntent(open(context)).setOnlyAlertOnce(true).setOngoing(job?.over == false)
            .apply { if (job != null && !job.over) setProgress(job.steps, job.step, job.steps == 0) }
            .build()
    }
}
