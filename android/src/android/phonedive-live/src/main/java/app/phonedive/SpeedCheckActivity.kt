package app.phonedive

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil

/**
 * On-device local control & speed benchmark (inspired by Mobile Dive `SpeedCheck.swift`).
 * Touches ONLY its own views, makes zero network/AI calls, and reports real device latency,
 * scroll distance + 800ms post-release drift, carousel drag, bilingual typing accuracy, and frame capture speed.
 */
class SpeedCheckActivity : Activity() {
    private val uncaught = CoroutineExceptionHandler { _, e -> L.w(AgentService.TAG, "speedcheck error: ${e.message}") }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + uncaught)

    private lateinit var stage: FrameLayout
    private lateinit var statusView: TextView
    private lateinit var reportView: TextView
    private lateinit var runBtn: Button
    private lateinit var copyBtn: Button
    private val reportLines = mutableListOf<String>()

    private val d get() = resources.displayMetrics.density
    private fun dp(v: Float) = (v * d).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applyLightEdgeToEdge(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = DiveSkyDrawable(calm = true)
            setPadding(dp(18f), dp(48f), dp(18f), dp(24f))
        }
        root.setOnApplyWindowInsetsListener { v, insets ->
            val bars = insets.getInsets(android.view.WindowInsets.Type.systemBars())
            v.setPadding(dp(18f), bars.top + dp(14f), dp(18f), bars.bottom + dp(20f))
            insets
        }
        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        header.addView(TextView(this).apply {
            text = getString(R.string.speedcheck_title)
            textSize = 21f; setTypeface(typeface, Typeface.BOLD); setTextColor(DivePalette.INK)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        header.addView(TextView(this).apply {
            text = getString(R.string.action_done)
            textSize = 14f; setTypeface(typeface, Typeface.BOLD); setTextColor(DivePalette.SKY_DEEP)
            setPadding(dp(12f), dp(7f), dp(12f), dp(7f))
            background = diveQuietPill(d)
            setOnClickListener { finish() }
        })
        root.addView(header)

        statusView = TextView(this).apply {
            text = getString(R.string.speedcheck_ready)
            textSize = 13f; setTextColor(DivePalette.DETAIL)
            setPadding(dp(2f), dp(8f), 0, dp(12f))
        }
        root.addView(statusView)

        stage = FrameLayout(this).apply {
            background = diveCardDrawable(d, 22f)
            applySkyElevation(4f)
        }
        root.addView(stage, LinearLayout.LayoutParams(-1, dp(260f)).apply { bottomMargin = dp(14f) })

        val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        runBtn = Button(this).apply {
            text = getString(R.string.speedcheck_run)
            isAllCaps = false
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
            background = diveGradientPill(d, DivePalette.SKY_START, DivePalette.SKY_DEEP)
            applySkyElevation(5f, 0x45218DFA)
            setOnClickListener { startBenchmark() }
        }
        copyBtn = Button(this).apply {
            text = getString(R.string.help_copy)
            isAllCaps = false
            setTextColor(DivePalette.INK)
            setTypeface(typeface, Typeface.BOLD)
            background = diveQuietPill(d)
            setPadding(dp(18f), 0, dp(18f), 0)
            isEnabled = false
            setOnClickListener {
                getSystemService(ClipboardManager::class.java)
                    ?.setPrimaryClip(ClipData.newPlainText("PhoneDive Speed Check", reportView.text))
                Toast.makeText(this@SpeedCheckActivity, R.string.help_copy, Toast.LENGTH_SHORT).show()
            }
        }
        btnRow.addView(runBtn, LinearLayout.LayoutParams(0, dp(48f), 1f).apply { marginEnd = dp(10f) })
        btnRow.addView(copyBtn, LinearLayout.LayoutParams(-2, dp(48f)))
        root.addView(btnRow, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(14f) })

        reportView = TextView(this).apply {
            textSize = 11.5f; typeface = Typeface.MONOSPACE; setTextColor(DivePalette.INK)
            setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
        }
        val reportScroll = ScrollView(this).apply {
            background = diveCardDrawable(d, 20f)
            applySkyElevation(3f)
            addView(reportView)
        }
        root.addView(reportScroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun record(line: String) {
        reportLines += line
        reportView.text = reportLines.joinToString("\n")
    }

    private fun spread(ms: List<Long>): String {
        if (ms.isEmpty()) return "none"
        val s = ms.sorted()
        val med = s[s.size / 2]
        val p95 = s[(ceil(0.95 * s.size).toInt() - 1).coerceIn(0, s.lastIndex)]
        return "median ${med}ms · p95 ${p95}ms · max ${s.last()}ms (n=${s.size})"
    }

    private fun screenCenter(v: View): Pair<Float, Float> {
        val loc = IntArray(2).also { v.getLocationOnScreen(it) }
        return (loc[0] + v.width / 2f) to (loc[1] + v.height / 2f)
    }

    private fun startBenchmark() {
        val svc = AgentService.instance
        if (svc == null) {
            Toast.makeText(this, R.string.toast_enable_controls_first, Toast.LENGTH_LONG).show()
            return
        }
        if (svc.sessionOn) {
            Toast.makeText(this, R.string.btn_stop_session, Toast.LENGTH_SHORT).show()
            return
        }
        runBtn.isEnabled = false
        copyBtn.isEnabled = false
        reportLines.clear()
        record("PhoneDive ${BuildConfig.VERSION_NAME} · Android API ${android.os.Build.VERSION.SDK_INT} · ${android.os.Build.MODEL}")
        scope.launch {
            try {
                runTaps(svc)
                runScrolls(svc)
                runCarousel(svc)
                runTyping(svc)
                runCapture(svc)
                statusView.text = getString(R.string.speedcheck_done)
            } catch (e: Exception) {
                record("error: ${e.message}")
                statusView.text = e.message ?: "error"
            } finally {
                stage.removeAllViews()
                runBtn.isEnabled = true
                copyBtn.isEnabled = reportLines.size > 1
            }
        }
    }

    private suspend fun runTaps(svc: AgentService) {
        statusView.text = "1/5 · Taps & burst…"
        stage.removeAllViews()
        val hits = mutableListOf<Long>()
        val btn = Button(this).apply {
            text = "Tap target"
            isAllCaps = false
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
            background = diveGradientPill(d, DivePalette.SKY_START, DivePalette.SKY_DEEP)
            setOnClickListener { hits += SystemClock.uptimeMillis() }
        }
        stage.addView(btn, FrameLayout.LayoutParams(dp(200f), dp(64f), Gravity.CENTER))
        delay(250)
        val (x, y) = screenCenter(btn)
        val landed = mutableListOf<Long>()
        var missed = 0
        for (i in 0 until 8) {
            hits.clear()
            val t0 = SystemClock.uptimeMillis()
            val ok = svc.executor.testTap(x, y)
            val limit = SystemClock.uptimeMillis() + 500
            while (hits.isEmpty() && SystemClock.uptimeMillis() < limit) delay(5)
            val hitAt = hits.firstOrNull()
            if (ok && hitAt != null) {
                val ms = hitAt - t0
                landed += ms
                L.i(AgentService.TAG, "PD_METRIC test_tap_ms=$ms ok=1")
            } else {
                missed++
                L.i(AgentService.TAG, "PD_METRIC test_tap_ms=${SystemClock.uptimeMillis() - t0} ok=0")
            }
            delay(80)
        }
        record("tap: ${spread(landed)}, missed=$missed")

        hits.clear()
        val burstStart = SystemClock.uptimeMillis()
        repeat(8) { svc.executor.testTap(x, y) }
        val burstMs = SystemClock.uptimeMillis() - burstStart
        delay(250)
        record("tapBurst: ${hits.size}/8 in ${burstMs}ms")
    }

    private suspend fun runScrolls(svc: AgentService) {
        statusView.text = "2/5 · Vertical scrolls & drift…"
        stage.removeAllViews()
        val scroll = ScrollView(this)
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12f), dp(8f), dp(12f), dp(8f)) }
        for (i in 1..220) {
            list.addView(TextView(this).apply {
                text = "Row $i · PhoneDive speed check"
                textSize = 15f; setTextColor(DivePalette.INK); setPadding(0, dp(6f), 0, dp(6f))
            })
        }
        scroll.addView(list)
        stage.addView(scroll, FrameLayout.LayoutParams(-1, -1))
        delay(250)
        val loc = IntArray(2).also { scroll.getLocationOnScreen(it) }
        val cx = loc[0] + scroll.width / 2f
        val top = loc[1].toFloat()
        val h = scroll.height.toFloat()
        for ((name, frac) in listOf("Small" to 0.25f, "Medium" to 0.50f, "Large" to 0.78f)) {
            scroll.scrollTo(0, 1200)
            delay(150)
            val y1 = top + h * (0.5f + frac / 2f)
            val y2 = top + h * (0.5f - frac / 2f)
            val before = scroll.scrollY
            val t0 = SystemClock.uptimeMillis()
            svc.executor.testDrag(cx, y1, cx, y2, 160)
            val callMs = SystemClock.uptimeMillis() - t0
            delay(60)
            val atLift = scroll.scrollY
            delay(800)
            val settled = scroll.scrollY
            record("scroll$name: dispatch=${callMs}ms · moved=${abs(settled - before)}px · drift=${abs(settled - atLift)}px")
        }
    }

    private suspend fun runCarousel(svc: AgentService) {
        statusView.text = "3/5 · Horizontal carousel…"
        stage.removeAllViews()
        val hScroll = HorizontalScrollView(this)
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(12f), dp(24f), dp(12f), dp(24f)) }
        for (i in 1..30) {
            row.addView(TextView(this).apply {
                text = "Card $i"
                textSize = 14f; setTextColor(Color.WHITE); setTypeface(typeface, Typeface.BOLD); gravity = Gravity.CENTER
                background = diveGradientPill(d, DivePalette.SKY_START, DivePalette.SKY_DEEP, radiusDp = 14f)
            }, LinearLayout.LayoutParams(dp(110f), dp(80f)).apply { marginEnd = dp(10f) })
        }
        hScroll.addView(row)
        stage.addView(hScroll, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
        delay(250)
        val loc = IntArray(2).also { hScroll.getLocationOnScreen(it) }
        val cy = loc[1] + hScroll.height / 2f
        val x1 = loc[0] + hScroll.width * 0.80f
        val x2 = loc[0] + hScroll.width * 0.20f
        val before = hScroll.scrollX
        val t0 = SystemClock.uptimeMillis()
        svc.executor.testDrag(x1, cy, x2, cy, 160)
        val callMs = SystemClock.uptimeMillis() - t0
        delay(450)
        record("carousel: dispatch=${callMs}ms · moved=${abs(hScroll.scrollX - before)}px")
    }

    private suspend fun runTyping(svc: AgentService) {
        statusView.text = "4/5 · Bilingual typing…"
        stage.removeAllViews()
        val field = EditText(this).apply {
            hint = "Speed check input"
            setTextColor(DivePalette.INK); setHintTextColor(DivePalette.MUTED); textSize = 15f
            setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
            background = diveFieldDrawable(d, 14f)
        }
        stage.addView(field, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
        field.requestFocus()
        delay(350)
        val sample = "Best pizza 24/7 مرحبا 123"
        val obs = svc.screen.tree(forceFresh = true)
        val t0 = SystemClock.uptimeMillis()
        val out = svc.executor.run(Cmd("type", text = sample, raw = "type \"$sample\""), obs)
        val ms = SystemClock.uptimeMillis() - t0
        delay(200)
        val exact = field.text?.toString() == sample
        record("typing: ${ms}ms · exact=$exact · note=${out.note}")
    }

    private suspend fun runCapture(svc: AgentService) {
        statusView.text = "5/5 · Tree & frame capture…"
        val treeTimes = mutableListOf<Long>()
        val shotTimes = mutableListOf<Long>()
        repeat(5) {
            val t0 = SystemClock.uptimeMillis()
            val obs = svc.screen.tree(forceFresh = true)
            treeTimes += SystemClock.uptimeMillis() - t0
            val t1 = SystemClock.uptimeMillis()
            val img = svc.screen.captureClean(maxDim = 960, quality = 78, somFor = obs)
            if (img != null) shotTimes += SystemClock.uptimeMillis() - t1
            delay(80)
        }
        record("tree: ${spread(treeTimes)}")
        record("capture960: ${spread(shotTimes)}")
    }
}
