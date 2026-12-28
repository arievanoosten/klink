package nl.thuis.deurbel

import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.net.Uri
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
        val gemist = NotificationChannel(Oproep.GEMIST_KANAAL, "Gemiste bezoeker", NotificationManager.IMPORTANCE_DEFAULT).apply { setSound(null, null) }
        getSystemService(NotificationManager::class.java).createNotificationChannels(listOf(k, gemist))
    }
}

object Oproep {
    const val KANAAL = "oproep"
    const val MELDING = 1
    const val GEMIST_KANAAL = "gemist"
    const val GEMIST = 2
    const val DUUR_MS = 45_000L
    const val STOP = "nl.thuis.deurbel.STOP"

    /** Meldingen van verschillende klinken staan los naast elkaar. */
    private fun merk(id: String) = id.ifEmpty { null }
    private fun balk(ctx: Context) = ctx.getSystemService(NotificationManager::class.java)
    private fun naar(ctx: Context, wie: Class<*>, id: String) = Intent(ctx, wie).putExtra("klink", id).setData(Uri.parse("klink:$id"))

    fun toon(ctx: Context, o: Opslag = Opslag(ctx)) {
        val naam = o.naam
        o.gebeld = System.currentTimeMillis(); o.gebeldOpgenomen = false; o.foto.delete()
        balk(ctx).cancel(merk(o.id), GEMIST)
        fun scherm(modus: String, code: Int) = PendingIntent.getActivity(
            ctx, code, OproepActivity.intent(ctx, modus, o.id), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val weiger = PendingIntent.getBroadcast(
            ctx, 3, naar(ctx, WeigerOntvanger::class.java, o.id), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        // Android roept dit alleen aan als de melding zelf afloopt, niet als Klink hem weghaalt.
        val afgelopen = PendingIntent.getBroadcast(
            ctx, 4, naar(ctx, GemistOntvanger::class.java, o.id), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val wie = Person.Builder().setName(naam).setImportant(true).build()
        val m = NotificationCompat.Builder(ctx, KANAAL)
            .setSmallIcon(R.drawable.bel).setColor(0xFFC43E20.toInt())
            .setContentTitle(naam).setContentText("Er wordt aangebeld")
            .setCategory(NotificationCompat.CATEGORY_CALL).setPriority(NotificationCompat.PRIORITY_MAX)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC).setOngoing(true).setTimeoutAfter(DUUR_MS).setDeleteIntent(afgelopen)
            .setContentIntent(scherm("oproep", 1)).setFullScreenIntent(scherm("oproep", 1), true)
            .setStyle(NotificationCompat.CallStyle.forIncomingCall(wie, weiger, scherm("opnemen", 2)))
            .build().apply { flags = flags or Notification.FLAG_INSISTENT }
        balk(ctx).notify(merk(o.id), MELDING, m)
        // Bij een ontgrendelde telefoon toont Android alleen een balkje. Met "weergeven over andere apps" openen we het scherm zelf.
        if (Settings.canDrawOverlays(ctx)) runCatching { ctx.startActivity(OproepActivity.intent(ctx, "oproep", o.id)) }
    }

    fun stil(ctx: Context, id: String) = balk(ctx).cancel(merk(id), MELDING)

    /** Net als een gemist telefoongesprek: wie er was, hoe laat, en de foto als die er is. */
    fun gemist(ctx: Context, o: Opslag) {
        if (o.gebeldOpgenomen) return
        val m = NotificationCompat.Builder(ctx, GEMIST_KANAAL)
            .setSmallIcon(R.drawable.bel).setColor(0xFFC43E20.toInt())
            .setContentTitle("Gemiste bezoeker").setContentText(o.naam)
            .setCategory(NotificationCompat.CATEGORY_MISSED_CALL).setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setWhen(o.gebeld).setShowWhen(true).setAutoCancel(true).setOnlyAlertOnce(true)
            .setContentIntent(PendingIntent.getActivity(ctx, 5, naar(ctx, MainActivity::class.java, o.id), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
        if (o.foto.exists()) BitmapFactory.decodeFile(o.foto.path)?.let {
            m.setLargeIcon(it).setStyle(NotificationCompat.BigPictureStyle().bigPicture(it).bigLargeIcon(null as Bitmap?))
        }
        balk(ctx).notify(merk(o.id), GEMIST, m.build())
    }

    fun automationId(o: Opslag) = "deurbel_app_" + o.toestel.removePrefix("mobile_app_") + (if (o.id.isEmpty()) "" else "_" + o.id)

    /** De automation in Home Assistant die deze telefoon wekt via de Home Assistant-app. */
    fun automation(o: Opslag): JSONObject = JSONObject()
        .put("alias", "Klink: ${o.toestel.removePrefix("mobile_app_")}" + if (o.id.isEmpty()) "" else " (${o.naam})")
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
                            .put("intent_extras", "sleutel:${o.sleutel},tijd:t{{ now().timestamp() | int }}" + if (o.id.isEmpty()) "" else ",klink:${o.id}")
                    )
                )
            )
        ).put("mode", "restart")
}

class OproepOntvanger : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) {
        val id = i.getStringExtra("klink") ?: ""
        if (i.action != "nl.thuis.deurbel.OPROEP" || id !in Klinken.lijst(ctx)) return // hoort bij een klink die hier is verwijderd
        val o = Opslag(ctx, id)
        if (i.getStringExtra("sleutel") != o.sleutel) return
        // Een oproep die pas minuten later aankomt (telefoon had geen bereik) laten we niet meer rinkelen.
        val tijd = i.getStringExtra("tijd")?.removePrefix("t")?.toLongOrNull() ?: return
        if (System.currentTimeMillis() / 1000 - tijd > 60) return
        Oproep.toon(ctx, o)
    }
}

class GemistOntvanger : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) {
        val id = i.getStringExtra("klink") ?: ""
        if (id in Klinken.lijst(ctx)) Oproep.gemist(ctx, Opslag(ctx, id))
    }
}

class WeigerOntvanger : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) {
        val id = i.getStringExtra("klink") ?: ""
        Oproep.stil(ctx, id)
        ctx.sendBroadcast(Intent(Oproep.STOP).setPackage(ctx.packageName).putExtra("klink", id))
    }
}
