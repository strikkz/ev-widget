package lt.strikkz.evwidget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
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
        ids.forEach { mgr.updateAppWidget(it, views(ctx, mgr, it)) }
    }

    override fun onAppWidgetOptionsChanged(ctx: Context, mgr: AppWidgetManager, id: Int, newOptions: android.os.Bundle) {
        mgr.updateAppWidget(id, views(ctx, mgr, id))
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
            ids.forEach { mgr.updateAppWidget(it, views(ctx, mgr, it)) }
        }

        /**
         * The layout for the widget's shape. Launchers report cell sizes differently (ColorOS gives tall 1x1 cells),
         * so the shape is told by the ratio of width to height in portrait, not by fixed sizes.
         */
        fun views(ctx: Context, mgr: AppWidgetManager, id: Int): RemoteViews {
            val s = Station.load(ctx)
            val o = mgr.getAppWidgetOptions(id)
            val w = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH).toFloat()
            val h = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT).toFloat()
            val shape = when {
                w <= 0f || h <= 0f -> "1x1"
                w > h * 1.25f -> "2x1"
                h > w * 1.8f -> "1x2"
                else -> "1x1"
            }
            Station.prefs(ctx).edit().putString("size_$id", "$shape (${w.toInt()}×${h.toInt()} dp)").apply()
            return when (shape) {
                "2x1" -> wide(ctx, s)
                "1x2" -> tall(ctx, s)
                else -> small(ctx, s)
            }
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
            else -> "${s.free} из ${s.plugs.size}" +
                (if (s.failed) " · нет связи" else " · ${time(s)}")
        }

        private fun word(p: Plug) = when (p.state) { 0 -> "свободен"; 1 -> "занят"; 2 -> "сломан"; else -> "?" }

        /** A plug as a round key: filled green when free, outlined red when busy, grey when unknown or broken. */
        private fun RemoteViews.plug(id: Int, p: Plug?, i: Int, known: Boolean) {
            if (p == null && known) { setViewVisibility(id, View.GONE); return }
            setViewVisibility(id, View.VISIBLE)
            val st = p?.state ?: 3
            setTextViewText(id, p?.name ?: ('A' + i).toString())
            setInt(id, "setBackgroundResource", when (st) { 0 -> R.drawable.plug_free; 1 -> R.drawable.plug_busy; else -> R.drawable.plug_off })
            setTextColor(id, if (st == 0) DARK else WHITE)
            setContentDescription(id, "Разъём ${p?.name ?: ""}: ${p?.let { word(it) } ?: "нет данных"}")
        }

        private fun small(ctx: Context, s: Status) = RemoteViews(ctx.packageName, R.layout.widget_small).apply {
            setOnClickPendingIntent(R.id.root, tap(ctx))
            plug(R.id.plugA, s.plugs.getOrNull(0), 0, s.known)
            plug(R.id.plugB, s.plugs.getOrNull(1), 1, s.known)
            setTextViewText(R.id.time, when {
                s.loading -> "…"
                !s.known || s.failed -> "нет связи"
                else -> time(s)
            })
        }

        private fun wide(ctx: Context, s: Status) = RemoteViews(ctx.packageName, R.layout.widget_wide).apply {
            setOnClickPendingIntent(R.id.root, tap(ctx))
            plug(R.id.plugA, s.plugs.getOrNull(0), 0, s.known)
            plug(R.id.plugB, s.plugs.getOrNull(1), 1, s.known)
            setTextViewText(R.id.time, when {
                s.loading -> "…"
                !s.known || s.failed -> "нет связи"
                else -> time(s)
            })
        }

        private fun tall(ctx: Context, s: Status) = RemoteViews(ctx.packageName, R.layout.widget_tall).apply {
            setOnClickPendingIntent(R.id.root, tap(ctx))
            setTextViewText(R.id.title, title(s))
            setTextViewText(R.id.sub, when {
                s.loading -> "…"
                !s.known -> ""
                s.failed -> "нет связи"
                else -> time(s)
            })
            listOf(R.id.boxA to 0, R.id.boxB to 1).forEach { (id, i) ->
                val p = s.plugs.getOrNull(i)
                if (p == null && s.known) { setViewVisibility(id, View.GONE); return@forEach }
                setViewVisibility(id, View.VISIBLE)
                val st = p?.state ?: 3
                setTextViewText(id, p?.name ?: ('A' + i).toString())
                setInt(id, "setBackgroundResource", when (st) { 0 -> R.drawable.box_free; 1 -> R.drawable.box_busy; else -> R.drawable.box_off })
                setTextColor(id, if (st == 0) DARK else WHITE)
                setContentDescription(id, "Разъём ${p?.name ?: ""}: ${p?.let { word(it) } ?: "нет данных"}")
            }
        }
    }
}
