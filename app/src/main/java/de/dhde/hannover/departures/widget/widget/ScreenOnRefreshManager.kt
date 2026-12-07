package de.dhde.hannover.departures.widget.widget

import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import androidx.glance.appwidget.updateAll
import de.dhde.hannover.departures.widget.data.FavoritesRepository
import de.dhde.hannover.departures.widget.data.WidgetSessionStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Registriert einen live-BroadcastReceiver für ACTION_SCREEN_ON (Display wird eingeschaltet).
 * Idempotent: mehrfaches ensureState ist safe.
 *
 * Beim Einschalten wird das Widget immer sofort neu gezeichnet – der Ticker zeichnet bei
 * ausgeschaltetem Display nicht (Akku, siehe TICK im DeparturesWidgetReceiver), die Anzeige
 * wäre sonst bis zum nächsten Tick veraltet. Nur mit der Option „Refresh bei Screen-On“
 * werden zusätzlich neue Abfahrten geladen.
 *
 * Live-Registrierung ist nötig, weil ACTION_SCREEN_ON ab O nicht mehr im Manifest
 * empfangen werden darf. Der Receiver überlebt keinen Process-Death — deshalb ruft der
 * DeparturesWidgetReceiver bei jedem Widget-Event und jedem Tick bei Display aus
 * syncFromRepo() erneut auf. Fällt er trotzdem weg, zeichnet spätestens der nächste
 * Minuten-Tick nach dem Einschalten neu.
 *
 * Hinweis: ACTION_SCREEN_ON feuert auch bei Notification-Peek / Ambient-Wake-Ups. Das
 * wird bewusst in Kauf genommen, weil ACTION_USER_PRESENT auf vielen Geräten (auch mit
 * Fingerprint/Face-Unlock) unzuverlässig ist. Die 60-s-Drossel in RefreshAction verhindert
 * dass daraus Traffic-Spam wird.
 */
object ScreenOnRefreshManager {
    @Volatile private var registered = false
    @Volatile private var receiver: BroadcastReceiver? = null

    /** Bringt die Registrierung in den gewünschten Zustand. */
    fun ensureState(context: Context, enabled: Boolean) {
        val appCtx = context.applicationContext
        if (enabled) register(appCtx) else unregister(appCtx)
    }

    /** Registriert, solange mindestens ein Widget existiert (unabhängig von der Refresh-Option). */
    fun syncFromRepo(context: Context) {
        val appCtx = context.applicationContext
        val ids = AppWidgetManager.getInstance(appCtx)
            .getAppWidgetIds(ComponentName(appCtx, DeparturesWidgetReceiver::class.java))
        ensureState(appCtx, ids.isNotEmpty())
    }

    @Synchronized
    private fun register(context: Context) {
        if (registered) return
        val r = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: Intent) {
                if (intent.action != Intent.ACTION_SCREEN_ON) return
                val app = ctx.applicationContext
                CoroutineScope(Dispatchers.IO).launch {
                    de.dhde.hannover.departures.widget.debug.DebugLog.log("[screen-on] redraw")
                    // lastTickTs ändern, damit auch eine noch laufende Session recomposed;
                    // updateAll direkt (nicht updateIfIdle), damit ein evtl. veralteter
                    // Session-Zähler das Neuzeichnen nicht verschluckt.
                    WidgetSessionStore(app).setLastTickTs(System.currentTimeMillis())
                    DeparturesWidget().updateAll(app)
                    // Bestehende 60-s-Drossel und Running-Check in RefreshAction verhindern Spam
                    // (auch bei Notification-Peek / Ambient-Wake-Ups).
                    if (FavoritesRepository(app).getRefreshOnScreenOnNow()) {
                        RefreshAction.triggerUpdate(app)
                    }
                }
            }
        }
        val filter = IntentFilter(Intent.ACTION_SCREEN_ON)
        ContextCompat.registerReceiver(context, r, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        receiver = r
        registered = true
    }

    @Synchronized
    private fun unregister(context: Context) {
        val r = receiver ?: return
        runCatching { context.unregisterReceiver(r) }
        receiver = null
        registered = false
    }
}
