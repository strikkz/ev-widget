package lt.strikkz.evwidget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.util.SizeF
import android.view.View
import android.widget.RemoteViews
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** The home screen widget: 1x1, 2x1 and 1x2, each with its own layout. */
class ChargeWidget : AppWidgetProvider() {

    override fun onEnabled(ctx: Context) {
        StatusWorker.schedule(ctx)
        StatusWorker.now(ctx)
    }

    override fun onDisabled(ctx: Context) {
        StatusWorker.cancel(ctx)
    }

    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) {
        StatusWorker.schedule(ctx)
        ids.forEach { mgr.updateAppWidget(it, views(ctx)) }
    }

    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action == ACTION_REFRESH) StatusWorker.now(ctx) else super.onReceive(ctx, intent)
    }

    companion object {
        const val ACTION_REFRESH = "lt.strikkz.evwidget.REFRESH"

        private const val GREEN = 0xFF34C76F.toInt()
        private const val RED = 0xFFFF6B5E.toInt()
        private const val GREY = 0xFFB8BDC4.toInt()
        private const val WHITE = 0xFFFFFFFF.toInt()
        private const val DARK = 0xFF0B3B22.toInt()

        fun updateAll(ctx: Context) {
            val mgr = AppWidgetManager.getInstance(ctx)
            val ids = mgr.getAppWidgetIds(ComponentName(ctx, ChargeWidget::class.java))
            ids.forEach { mgr.updateAppWidget(it, views(ctx)) }
        }

        /** One set of layouts; the launcher picks the one that fits the widget's size. */
        fun views(ctx: Context): RemoteViews {
            val s = Station.load(ctx)
            return RemoteViews(
                mapOf(
                    SizeF(40f, 40f) to small(ctx, s),
                    SizeF(110f, 40f) to wide(ctx, s),
                    SizeF(40f, 110f) to tall(ctx, s),
                )
            )
        }

        private fun tap(ctx: Context): PendingIntent {
            val i = Intent(ctx, ChargeWidget::class.java).setAction(ACTION_REFRESH)
            return PendingIntent.getBroadcast(ctx, 0, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }

        private fun title(s: Status) = when {
            !s.known && s.loading -> "Обновляю…"
            !s.known && s.failed -> "Нет связи"
            !s.known -> "Ищу станцию"
            s.free > 0 -> "Свободна"
            s.plugs.all { it.state == 2 } -> "Не работает"
            else -> "Занята"
        }

        private fun color(s: Status) = when {
            !s.known -> WHITE
            s.free > 0 -> GREEN
            s.plugs.all { it.state == 2 } -> GREY
            else -> RED
        }

        private fun time(s: Status) = if (s.at > 0) SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(s.at)) else ""

        private fun sub(s: Status, long: Boolean): String = when {
            s.loading -> "обновляю…"
            !s.known -> if (s.failed) "нажмите, чтобы повторить" else ""
            else -> (if (long) "свободно ${s.free} из ${s.plugs.size}" else "${s.free} из ${s.plugs.size}") +
                (if (s.failed) " · нет связи" else " · ${time(s)}")
        }

        private fun word(p: Plug) = when (p.state) { 0 -> "свободен"; 1 -> "занят"; 2 -> "сломан"; else -> "?" }

        private fun small(ctx: Context, s: Status) = RemoteViews(ctx.packageName, R.layout.widget_small).apply {
            setOnClickPendingIntent(R.id.root, tap(ctx))
            if (s.known) {
                setTextViewText(R.id.count, "${s.free}/${s.plugs.size}")
                setTextColor(R.id.count, color(s))
                setTextViewText(R.id.word, if (s.loading) "…" else if (s.free > 0) "свободно" else title(s).lowercase())
            } else {
                setTextViewText(R.id.count, "–")
                setTextColor(R.id.count, WHITE)
                setTextViewText(R.id.word, if (s.loading) "…" else title(s).lowercase())
            }
        }

        private fun wide(ctx: Context, s: Status) = RemoteViews(ctx.packageName, R.layout.widget_wide).apply {
            setOnClickPendingIntent(R.id.root, tap(ctx))
            setTextViewText(R.id.title, title(s))
            setInt(R.id.dot, "setColorFilter", color(s))
            setTextViewText(R.id.sub, sub(s, long = true))
            listOf(R.id.plugA to 0, R.id.plugB to 1).forEach { (id, i) ->
                val p = s.plugs.getOrNull(i)
                if (p == null && s.known) { setViewVisibility(id, View.GONE); return@forEach }
                setViewVisibility(id, View.VISIBLE)
                setTextViewText(id, p?.name ?: ('A' + i).toString())
                val st = p?.state ?: 3
                setInt(id, "setBackgroundResource", when (st) { 0 -> R.drawable.plug_free; 1 -> R.drawable.plug_busy; else -> R.drawable.plug_off })
                setTextColor(id, if (st == 0) DARK else WHITE)
                setContentDescription(id, "Разъём ${p?.name ?: ""}: ${p?.let { word(it) } ?: "нет данных"}")
            }
        }

        private fun tall(ctx: Context, s: Status) = RemoteViews(ctx.packageName, R.layout.widget_tall).apply {
            setOnClickPendingIntent(R.id.root, tap(ctx))
            setTextViewText(R.id.title, title(s))
            setTextColor(R.id.title, if (s.known) color(s) else WHITE)
            setTextViewText(R.id.sub, sub(s, long = false))
            listOf(Triple(R.id.boxA, R.id.nameA, R.id.stateA) to 0, Triple(R.id.boxB, R.id.nameB, R.id.stateB) to 1).forEach { (ids, i) ->
                val (box, name, state) = ids
                val p = s.plugs.getOrNull(i)
                if (p == null && s.known) { setViewVisibility(box, View.GONE); return@forEach }
                setViewVisibility(box, View.VISIBLE)
                val st = p?.state ?: 3
                setInt(box, "setBackgroundResource", when (st) { 0 -> R.drawable.box_free; 1 -> R.drawable.box_busy; else -> R.drawable.box_off })
                val ink = if (st == 0) DARK else WHITE
                setTextViewText(name, p?.name ?: ('A' + i).toString())
                setTextColor(name, ink)
                setTextViewText(state, p?.let { word(it) } ?: "—")
                setTextColor(state, ink)
            }
        }
    }
}
