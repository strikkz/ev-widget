package lt.strikkz.evwidget

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** A small screen: the status, Refresh, and a button that puts the widget on the home screen. */
class MainActivity : Activity() {

    private lateinit var title: TextView
    private lateinit var plugs: TextView
    private lateinit var time: TextView
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> runOnUiThread { show() } }

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun text(size: Float, bold: Boolean = false, alpha: Float = 1f) = TextView(this).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        setTextColor(Color.WHITE)
        this.alpha = alpha
        if (bold) typeface = android.graphics.Typeface.create("sans-serif-black", android.graphics.Typeface.NORMAL)
    }

    private fun button(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        setTextColor(Color.WHITE)
        background = GradientDrawable().apply { cornerRadius = dp(24).toFloat(); setColor(0x33FFFFFF); setStroke(dp(1), 0x66FFFFFF) }
        setOnClickListener { onClick() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = 0xFF0B3B26.toInt()
        title = text(40f, bold = true)
        plugs = text(18f)
        time = text(14f, alpha = 0.75f)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(56), dp(24), dp(24))
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0xFF0F6B3E.toInt(), 0xFF082E1C.toInt()))
            addView(text(16f, alpha = 0.8f).apply { text = "ChargeSpot · VILNIUS TECH" })
            addView(title)
            addView(plugs)
            addView(time)
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(32), 0, 0)
                addView(button("Обновить") { StatusWorker.now(this@MainActivity) }, LinearLayout.LayoutParams(-1, dp(52)))
                addView(button("Добавить виджет на экран") {
                    val mgr = AppWidgetManager.getInstance(this@MainActivity)
                    if (mgr.isRequestPinAppWidgetSupported) mgr.requestPinAppWidget(ComponentName(this@MainActivity, ChargeWidget::class.java), null, null)
                }, LinearLayout.LayoutParams(-1, dp(52)).apply { topMargin = dp(12) })
            })
            addView(text(12f, alpha = 0.6f).apply {
                text = "Нажатие на виджет обновляет его. Само обновление — примерно раз в 15 минут.\n\nДанные: Via Lietuva, открытые данные о зарядных станциях (CC BY 4.0)."
                setPadding(0, dp(24), 0, 0)
                gravity = Gravity.START
            })
            // App updates from GitHub
            addView(text(14f, alpha = 0.8f).apply { text = "Версия " + Updater.installedName(context); setPadding(0, dp(28), 0, 0) })
            updateInfo = text(13f, alpha = 0.75f)
            addView(updateInfo)
            updateButton = button("Проверить обновления") {
                if (Updater.available != null) Updater.downloadAndInstall(this@MainActivity) else Updater.check(this@MainActivity)
            }
            addView(updateButton, LinearLayout.LayoutParams(-1, dp(52)).apply { topMargin = dp(10) })
        }
        setContentView(ScrollView(this).apply { isFillViewport = true; addView(root) })
        StatusWorker.schedule(this)
        StatusWorker.now(this)
        Updater.onChange = { showUpdate() }
        Updater.check(this, force = false)
        showUpdate()
    }

    private lateinit var updateInfo: TextView
    private lateinit var updateButton: Button

    private fun showUpdate() {
        val u = Updater.available
        val p = Updater.progress
        updateButton.text = when {
            p != null -> "Скачиваю… ${(p * 100).toInt()}%"
            u != null -> "Обновить до ${u.name}"
            Updater.checking -> "Проверяю…"
            else -> "Проверить обновления"
        }
        updateInfo.text = when {
            u != null -> "Есть новая версия.\n" + u.notes.take(600)
            Updater.failed -> "Не удалось проверить или скачать. Попробуйте ещё раз."
            Updater.checked -> "Установлена последняя версия."
            else -> ""
        }
    }

    override fun onDestroy() {
        Updater.onChange = null
        super.onDestroy()
    }

    override fun onStart() {
        super.onStart()
        Station.prefs(this).registerOnSharedPreferenceChangeListener(listener)
        show()
    }

    override fun onStop() {
        Station.prefs(this).unregisterOnSharedPreferenceChangeListener(listener)
        super.onStop()
    }

    private fun show() {
        val s = Station.load(this)
        title.text = when {
            !s.known && s.loading -> "Обновляю…"
            !s.known && s.failed -> "Нет связи"
            !s.known -> "Ищу станцию"
            s.free > 0 -> "Свободна"
            s.plugs.all { it.state == 2 } -> "Не работает"
            else -> "Занята"
        }
        plugs.text = s.plugs.joinToString("   ") { p ->
            p.name + " — " + when (p.state) { 0 -> "свободен"; 1 -> "занят"; 2 -> "сломан"; else -> "нет данных" }
        }
        time.text = when {
            s.loading -> "обновляю…"
            s.at > 0 -> "обновлено в " + SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(s.at)) + if (s.failed) " · сейчас нет связи" else ""
            else -> ""
        }
        // When it fails: the exact reason, and the stations close by (so the right one can be picked)
        val p = Station.prefs(this)
        val error = p.getString("error", null)
        // Which layout each widget on the screen uses, and the size the launcher gives it
        val ids = AppWidgetManager.getInstance(this).getAppWidgetIds(ComponentName(this, ChargeWidget::class.java))
        val sizes = ArrayList<String>()
        for (id in ids) { val v = p.getString("size_" + id, null); if (v != null) sizes.add(v) }
        if (sizes.isNotEmpty()) time.text = time.text.toString() + "\nВиджеты: " + sizes.joinToString(", ")
        if (s.failed && !s.loading && error != null) {
            time.text = (if (time.text.isNotEmpty()) time.text.toString() + "\n\n" else "") + "Причина: " + error
        }
    }
}
