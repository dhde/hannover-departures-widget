package de.dhde.hannover.departures.widget.widget

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.updateAll
import de.dhde.hannover.departures.widget.data.WidgetSessionStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class DeparturesWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget = DeparturesWidget()

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == PickerAutoCloseAlarm.ACTION) {
            val scope = CoroutineScope(Dispatchers.IO)
            scope.launch {
                val session = WidgetSessionStore(context)
                if (session.isPickerModeActive()) {
                    de.dhde.hannover.departures.widget.debug.DebugLog.log("[picker] autoclose alarm fired, closing")
                    session.clearPickerState()
                    DeparturesWidget().updateAll(context)
                }
            }
            return
        }
        if (intent.action == "de.dhde.hannover.departures.widget.TICK") {
            val scope = CoroutineScope(Dispatchers.IO)
            scope.launch {
                val session = WidgetSessionStore(context)
                if (session.isPickerModeActive() &&
                    System.currentTimeMillis() - session.getPickerOpenedAt() > 60_000L) {
                    de.dhde.hannover.departures.widget.debug.DebugLog.log("[picker] timeout after 60s, closing")
                    session.clearPickerState()
                    DeparturesWidget().updateAll(context)
                    return@launch
                }
                // Display aus (auch Always-On/Doze): nicht neu zeichnen. Jedes Neuzeichnen startet
                // eine Glance-Session, deren SessionWorker die CPU bis ~45–50 s wachhält – der
                // (nicht weckende) Tick feuert aber bei jedem fremden Kurz-Wakeup. Gemessen:
                // ~11 min Wakelock pro 6,5 h Display aus. Stattdessen nur die Tick-Kette im
                // Minutentakt weiterführen; beim Einschalten zeichnet ScreenOnRefreshManager sofort neu.
                val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
                if (!pm.isInteractive) {
                    de.dhde.hannover.departures.widget.debug.DebugLog.log("[ticker] display off, skip redraw")
                    ScreenOnRefreshManager.syncFromRepo(context)
                    WidgetTicker.scheduleNextTick(context, nextDepartureIso = null, fastTick = false)
                    return@launch
                }
                // Ohne geänderten State recomposed Glance innerhalb einer laufenden Session nicht –
                // dann bliebe die Anzeige stehen und der nächste Tick würde nie geplant.
                session.setLastTickTs(System.currentTimeMillis())
                // Fix B-light: Im GPS-Modus die nächste Haltestelle bei den Minuten-Ticks
                // neu bestimmen (hier ist der Bildschirm an, der Nutzer schaut hin).
                // Auf max. 1x pro Minute gedrosselt, da der Ticker vor Abfahrten alle 10 s feuert.
                val now = System.currentTimeMillis()
                if (session.isGpsModeActive() &&
                    now - session.getLastGpsTickTs() >= 55_000L) {
                    session.setLastGpsTickTs(now)
                    RefreshAction.triggerUpdate(context)
                } else {
                    DeparturesWidget().updateAll(context)
                }
            }
        }
    }

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        super.onUpdate(context, appWidgetManager, appWidgetIds)
        // Live-Receiver überlebt keinen Process-Death → nach jedem Widget-Update
        // Registrierung idempotent nachziehen (der Manager prüft den Flag selbst).
        ScreenOnRefreshManager.syncFromRepo(context)
    }

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        ScreenOnRefreshManager.syncFromRepo(context)
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        // Letztes Widget entfernt → Receiver in jedem Fall abmelden.
        ScreenOnRefreshManager.ensureState(context, enabled = false)
    }
}
