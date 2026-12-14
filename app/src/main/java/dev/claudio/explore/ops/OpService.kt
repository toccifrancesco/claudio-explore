package dev.claudio.explore.ops

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import dev.claudio.explore.ExploreApp
import dev.claudio.explore.MainActivity
import dev.claudio.explore.R
import dev.claudio.explore.domain.Format
import kotlinx.coroutines.delay
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** Keeps Explore alive while an operation runs, with a progress notification and a cancel button. */
class OpService : Service() {
    companion object {
        private const val CHANNEL = "operations"
        private const val ID = 1
        const val ACTION_CANCEL = "dev.claudio.explore.CANCEL"
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var watcher: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val ops = (application as ExploreApp).container.operations
        if (intent?.action == ACTION_CANCEL) {
            ops.cancel()
            return START_NOT_STICKY
        }
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "File operations", NotificationManager.IMPORTANCE_LOW))
        startForeground(ID, build(ops.running.value), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        if (watcher == null) {
            watcher = scope.launch {
                // At most one update a second: Android drops a package's notifications beyond
                // ~5 a second ("shedding"), and the panel in the app shows the fine-grained figures.
                ops.running.collect { r ->
                    if (r == null) {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    } else {
                        nm.notify(ID, build(r))
                        delay(1000)
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun build(r: Operations.Running?): Notification {
        val p = r?.progress
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val cancel = PendingIntent.getService(
            this, 1, Intent(this, OpService::class.java).setAction(ACTION_CANCEL), PendingIntent.FLAG_IMMUTABLE,
        )
        val text = when {
            p == null -> "starting…"
            p.bytesTotal > 0 -> "${Format.size(p.bytesDone)} / ${Format.size(p.bytesTotal)} · ${p.current}"
            else -> "${p.itemsDone} / ${p.itemsTotal} · ${p.current}"
        }
        val max = 1000
        val value = when {
            p == null -> 0
            p.bytesTotal > 0 -> (p.bytesDone * max / p.bytesTotal).toInt()
            p.itemsTotal > 0 -> p.itemsDone * max / p.itemsTotal
            else -> 0
        }
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_explore)
            .setContentTitle(r?.label ?: "Explore")
            .setContentText(text)
            .setProgress(max, value, p == null)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Cancel", cancel).build())
            .build()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
