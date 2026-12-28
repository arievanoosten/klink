package nl.thuis.deurbel

import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import org.json.JSONArray
import org.json.JSONObject

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        val k = NotificationChannel(Oproep.KANAAL, "Er wordt aangebeld", NotificationManager.IMPORTANCE_HIGH).apply {
            setSound(
                RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE),
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE).build()
            )
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 800, 500, 800, 500)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(k)
    }
}

object Oproep {
    const val KANAAL = "oproep"
    const val MELDING = 1
    const val DUUR_MS = 45_000L
    const val STOP = "nl.thuis.deurbel.STOP"

    fun toon(ctx: Context) {
        val o = Opslag(ctx); val naam = o.naam
        o.gebeld = System.currentTimeMillis(); o.gebeldOpgenomen = false; o.foto.delete()
        fun scherm(modus: String, code: Int) = PendingIntent.getActivity(
            ctx, code, OproepActivity.intent(ctx, modus), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val weiger = PendingIntent.getBroadcast(
            ctx, 3, Intent(ctx, WeigerOntvanger::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val wie = Person.Builder().setName(naam).setImportant(true).build()
        val m = NotificationCompat.Builder(ctx, KANAAL)
            .setSmallIcon(R.drawable.bel).setColor(0xFFC43E20.toInt())
            .setContentTitle(naam).setContentText("Er wordt aangebeld")
            .setCategory(NotificationCompat.CATEGORY_CALL).setPriority(NotificationCompat.PRIORITY_MAX)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC).setOngoing(true).setTimeoutAfter(DUUR_MS)
            .setContentIntent(scherm("oproep", 1)).setFullScreenIntent(scherm("oproep", 1), true)
            .setStyle(NotificationCompat.CallStyle.forIncomingCall(wie, weiger, scherm("opnemen", 2)))
            .build().apply { flags = flags or Notification.FLAG_INSISTENT }
        ctx.getSystemService(NotificationManager::class.java).notify(MELDING, m)
        // Bij een ontgrendelde telefoon toont Android alleen een balkje. Met "weergeven over andere apps" openen we het scherm zelf.
        if (Settings.canDrawOverlays(ctx)) runCatching { ctx.startActivity(OproepActivity.intent(ctx, "oproep")) }
    }

    fun stil(ctx: Context) = ctx.getSystemService(NotificationManager::class.java).cancel(MELDING)

    fun automationId(o: Opslag) = "deurbel_app_" + o.toestel.removePrefix("mobile_app_")

    /** De automation in Home Assistant die deze telefoon wekt via de Home Assistant-app. */
    fun automation(o: Opslag): JSONObject = JSONObject()
        .put("alias", "Klink: ${o.toestel.removePrefix("mobile_app_")}")
        .put("description", "Gemaakt door de app Klink. Toont het oproepscherm op deze telefoon als er wordt aangebeld.")
        .put("triggers", JSONArray().put(JSONObject().put("trigger", "state").put("entity_id", o.knop).put("from", "off").put("to", "on")))
        .put("conditions", JSONArray())
        .put(
            // Zonder echte druk op de bel (trigger is dan leeg) is het een proefoproep: 10 seconden om de telefoon te vergrendelen.
            "actions", JSONArray().put(
                JSONObject().put("delay", JSONObject().put("seconds", "{{ 0 if trigger is defined and trigger.platform == 'state' else 10 }}"))
            ).put(
                JSONObject().put("action", "notify.${o.toestel}").put(
                    "data", JSONObject().put("message", "command_broadcast_intent").put(
                        "data", JSONObject().put("ttl", 0).put("priority", "high")
                            .put("intent_package_name", "nl.thuis.deurbel")
                            .put("intent_class_name", "nl.thuis.deurbel.OproepOntvanger")
                            .put("intent_action", "nl.thuis.deurbel.OPROEP")
                            .put("intent_extras", "sleutel:${o.sleutel},tijd:t{{ now().timestamp() | int }}")
                    )
                )
            )
        ).put("mode", "restart")
}

class OproepOntvanger : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) {
        if (i.action != "nl.thuis.deurbel.OPROEP" || i.getStringExtra("sleutel") != Opslag(ctx).sleutel) return
        // Een oproep die pas minuten later aankomt (telefoon had geen bereik) laten we niet meer rinkelen.
        val tijd = i.getStringExtra("tijd")?.removePrefix("t")?.toLongOrNull() ?: return
        if (System.currentTimeMillis() / 1000 - tijd > 60) return
        Oproep.toon(ctx)
    }
}

class WeigerOntvanger : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) {
        Oproep.stil(ctx)
        ctx.sendBroadcast(Intent(Oproep.STOP).setPackage(ctx.packageName))
    }
}
