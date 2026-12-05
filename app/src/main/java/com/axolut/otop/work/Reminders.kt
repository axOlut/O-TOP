package com.axolut.otop.work

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.*
import com.axolut.otop.MainActivity
import com.axolut.otop.R
import com.axolut.otop.data.*
import com.axolut.otop.ui.daysTo
import com.axolut.otop.ui.money
import com.axolut.otop.ui.tx
import java.util.concurrent.TimeUnit

/**
 * Rappels gratuits, calculés sur le téléphone (aucun service payant) : deux fois par jour, O'TOP regarde
 * les tontines et prévient « cotisation demain / aujourd'hui » et « c'est ton tour ».
 */
class Reminders(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        Prefs.init(applicationContext); Api.init(applicationContext)
        if (Prefs.token == null) return Result.success()
        val r = runCatching { Api.call("/api/tontines", cache = "home") }.getOrElse { return Result.retry() }
        val c = applicationContext
        r.arr("tontines").filter { it.str("status") == "active" && it.str("memberStatus") == "active" }.forEach { t ->
            val date = t.str("roundDate"); val d = daysTo(date)
            val id = t.str("id")
            if (t.str("myTurn") == date && d in 0..1) {
                val key = "turn.$id.$date.$d"
                if (!Prefs.notified(key)) { notify(c, key.hashCode(), t.str("name"), c.tx(if (d == 0) "n_turn_today" else "n_turn_tomorrow", t.str("name"))); Prefs.markNotified(key) }
            } else if (t.isNull("myPayment") && d in 0..1) {
                val key = "pay.$id.$date.$d"
                if (!Prefs.notified(key)) { notify(c, key.hashCode(), t.str("name"), c.tx(if (d == 0) "n_pay_today" else "n_pay_tomorrow", money(t.optInt("amount")), t.str("name"))); Prefs.markNotified(key) }
            }
        }
        return Result.success()
    }

    companion object {
        fun schedule(c: Context) {
            val req = PeriodicWorkRequestBuilder<Reminders>(12, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
            WorkManager.getInstance(c).enqueueUniquePeriodicWork("otop-reminders", ExistingPeriodicWorkPolicy.KEEP, req)
        }

        private fun notify(c: Context, id: Int, title: String, text: String) {
            val nm = c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel("reminders", c.tx("reminders"), NotificationManager.IMPORTANCE_DEFAULT))
            val pi = PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            val n = NotificationCompat.Builder(c, "reminders").setSmallIcon(R.drawable.ic_notify).setContentTitle(title).setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text)).setContentIntent(pi).setAutoCancel(true).build()
            runCatching { NotificationManagerCompat.from(c).notify(id, n) }
        }
    }
}
