package dev.locofake

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.OpenableColumns
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val BG = 0xFFF4F1EA.toInt()      // warm off-white
private val RUST = 0xFF8C4A32.toInt()    // rusty brown
private val OLIVE = 0xFF4F5D46.toInt()   // olive green
private val SLATE = 0xFF2C3E50.toInt()   // deep slate-blue
private val CARD = 0xFFEAE4D6.toInt()
private val LINE = 0xFFD2CAB6.toInt()
private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

/** Everything is built in code: no XML layouts, no Compose, no Material library. */
class MainActivity : Activity() {

    private val ui = Handler(Looper.getMainLooper())
    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.US)
    private var cur = Params()
    private var lastMock: Boolean? = null
    private var tickN = 0

    private lateinit var content: FrameLayout
    private lateinit var controlV: View
    private lateinit var libraryV: View
    private lateinit var diagV: View
    private val navBtns = ArrayList<Button>()

    private lateinit var tvState: TextView
    private lateinit var tvCoord: TextView
    private lateinit var tvTimes: TextView
    private lateinit var tvFix: TextView
    private lateinit var etLat: EditText
    private lateinit var etLon: EditText
    private lateinit var etAlt: EditText
    private lateinit var etAcc: EditText
    private lateinit var etHours: EditText
    private lateinit var etSpeed: EditText
    private lateinit var tvJit: TextView
    private lateinit var sbJit: SeekBar
    private lateinit var bInterval: Button
    private lateinit var bSource: Button
    private lateinit var bAuto: Button
    private lateinit var checkBox: LinearLayout
    private lateinit var libBox: LinearLayout
    private lateinit var tvFacts: TextView
    private lateinit var tvLog: TextView

    // ---------------------------------------------------------------- lifecycle

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        Store.init(this)
        Notifs.ensureChannels(this)
        cleanStaleSession()
        seedPresets()
        cur = Store.params

        WindowCompat.setDecorFitsSystemWindows(window, false)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(BG) }
        content = FrameLayout(this)
        root.addView(content, LinearLayout.LayoutParams(MATCH, 0, 1f))
        root.addView(buildNav())
        setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, ins ->
            val b = ins.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime()
            )
            v.setPadding(b.left, b.top, b.right, b.bottom)
            WindowInsetsCompat.CONSUMED
        }
        WindowCompat.getInsetsController(window, root).apply {
            isAppearanceLightStatusBars = true
            isAppearanceLightNavigationBars = true
        }

        controlV = buildControl()
        libraryV = buildLibrary()
        diagV = buildDiag()
        show(0)
        loadForm(cur)
    }

    override fun onResume() {
        super.onResume()
        tickN = 0
        ui.removeCallbacks(ticker)
        ui.post(ticker)
    }

    override fun onPause() {
        ui.removeCallbacks(ticker)
        super.onPause()
    }

    private val ticker = object : Runnable {
        override fun run() {
            refreshLive()
            if (tickN++ % 5 == 0) refreshChecklist()
            ui.postDelayed(this, 1000)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refreshChecklist()
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        super.onActivityResult(req, res, data)
        if (req == 7 && res == RESULT_OK) data?.data?.let { importGpx(it) }
    }

    /** Flag says "active" but nothing is running => process was killed. Never leave stale providers. */
    private fun cleanStaleSession() {
        if (Store.sessionActive && !EngineState.running) {
            Providers.clear(this)
            Store.sessionActive = false
            DiagLog.log("Stale session flag at launch (process was killed). Test providers cleared.")
        }
    }

    private fun seedPresets() {
        if (Store.seeded) return
        Store.presets = listOf(
            Preset("8 h stationary, 0 m drift", Params()),
            Preset("8 h stationary, 3 m drift", Params(jitterM = 3f))
        )
        Store.seeded = true
    }

    // ---------------------------------------------------------------- UI helpers

    private fun dp(x: Int) = (x * resources.displayMetrics.density).toInt()
    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_LONG).show()
    private fun f(d: Double, n: Int = 6) = String.format(Locale.US, "%.${n}f", d)

    private fun rect(fill: Int, r: Int, stroke: Int? = null) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(r).toFloat()
        if (stroke != null) setStroke(dp(1), stroke)
    }

    private fun tv(t: String, sp: Float = 14f, color: Int = SLATE, bold: Boolean = false, mono: Boolean = false) =
        TextView(this).apply {
            text = t
            textSize = sp
            setTextColor(color)
            typeface = Typeface.create(
                if (mono) Typeface.MONOSPACE else Typeface.DEFAULT,
                if (bold) Typeface.BOLD else Typeface.NORMAL
            )
        }

    private fun btn(t: String, fill: Int, onClick: () -> Unit) = Button(this).apply {
        text = t
        isAllCaps = false
        stateListAnimator = null
        setTextColor(BG)
        textSize = 14f
        background = RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), rect(fill, 10), null)
        setOnClickListener { onClick() }
    }

    private fun et(decimal: Boolean = true, signed: Boolean = true, text: Boolean = false) = EditText(this).apply {
        inputType = if (text) InputType.TYPE_CLASS_TEXT else (
            InputType.TYPE_CLASS_NUMBER or
                (if (decimal) InputType.TYPE_NUMBER_FLAG_DECIMAL else 0) or
                (if (signed) InputType.TYPE_NUMBER_FLAG_SIGNED else 0))
        setTextColor(SLATE)
        setHintTextColor(0x802C3E50.toInt())
        textSize = 15f
        typeface = Typeface.MONOSPACE
        background = rect(BG, 8, LINE)
        setPadding(dp(10), dp(8), dp(10), dp(8))
        setSingleLine()
    }

    private fun card(vararg v: View) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = rect(CARD, 14, LINE)
        setPadding(dp(14), dp(12), dp(14), dp(14))
        v.forEach { addView(it) }
        layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(12) }
    }

    private fun row(vararg v: View) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        setPadding(0, dp(4), 0, dp(4))
        v.forEachIndexed { i, c ->
            addView(c, LinearLayout.LayoutParams(0, WRAP, 1f).apply { if (i > 0) leftMargin = dp(8) })
        }
    }

    private fun field(label: String, e: EditText) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(tv(label, 11f, OLIVE))
        addView(e)
    }

    private fun page(vararg v: View) = ScrollView(this).apply {
        val col = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(16))
            v.forEach { addView(it) }
        }
        addView(col)
    }

    private fun itemRow(label: String, vararg acts: Pair<String, () -> Unit>) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(6), 0, dp(6))
        addView(tv(label, 13f, SLATE, mono = true), LinearLayout.LayoutParams(0, WRAP, 1f))
        acts.forEach { (t, fn) ->
            val b = btn(t, if (t == "Del") RUST else OLIVE, fn)
            b.minWidth = dp(56)
            addView(b, LinearLayout.LayoutParams(WRAP, dp(44)).apply { leftMargin = dp(6) })
        }
    }

    // ---------------------------------------------------------------- navigation

    private fun buildNav(): View {
        val l = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = rect(CARD, 0, LINE)
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        listOf("Control", "Library", "Diagnostics").forEachIndexed { i, t ->
            val b = Button(this).apply {
                text = t
                isAllCaps = false
                stateListAnimator = null
                setOnClickListener { show(i) }
            }
            navBtns.add(b)
            l.addView(b, LinearLayout.LayoutParams(0, WRAP, 1f).apply { setMargins(dp(4), 0, dp(4), 0) })
        }
        return l
    }

    private fun show(i: Int) {
        content.removeAllViews()
        content.addView(listOf(controlV, libraryV, diagV)[i])
        navBtns.forEachIndexed { k, b ->
            b.background = rect(if (k == i) SLATE else Color.TRANSPARENT, 10)
            b.setTextColor(if (k == i) BG else SLATE)
        }
        if (i == 1) renderLibrary()
        refreshLive()
    }

    // ---------------------------------------------------------------- Control tab

    private fun buildControl(): View {
        tvState = tv("IDLE", 22f, SLATE, bold = true)
        tvCoord = tv("-", 14f, SLATE, mono = true)
        tvTimes = tv("", 13f, SLATE, mono = true)
        tvFix = tv("", 12f, OLIVE, mono = true)
        val status = card(tv("SESSION", 11f, OLIVE, bold = true), tvState, tvCoord, tvTimes, tvFix)

        etLat = et(); etLon = et(); etAlt = et()
        etAcc = et(signed = false); etHours = et(signed = false); etSpeed = et(signed = false)
        tvJit = tv("Micro-jitter: 0.0 m (stationary drift)", 12f, OLIVE)
        sbJit = SeekBar(this).apply {
            max = 50 // 0.0 .. 5.0 m in 0.1 m steps
            progressTintList = ColorStateList.valueOf(RUST)
            thumbTintList = ColorStateList.valueOf(RUST)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) {
                    tvJit.text = "Micro-jitter: ${f(p / 10.0, 1)} m (stationary drift)"
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }
        bInterval = btn("", SLATE) {
            cur = cur.copy(intervalMs = if (cur.intervalMs == 1000L) 2000L else 1000L); refreshToggles()
        }
        bAuto = btn("", SLATE) { cur = cur.copy(autoStop = !cur.autoStop); refreshToggles() }
        bSource = btn("", SLATE) {
            val opts = listOf<String?>(null) + Store.routes.map { it.name }
            val next = (opts.indexOf(cur.routeName) + 1) % opts.size
            cur = cur.copy(routeName = opts[next]); refreshToggles()
        }

        val form = card(
            tv("TARGET", 11f, OLIVE, bold = true),
            row(field("Latitude", etLat), field("Longitude", etLon)),
            row(field("Altitude (m)", etAlt), field("Accuracy (m)", etAcc)),
            tvJit, sbJit,
            row(bInterval, bAuto),
            row(field("Target (hours)", etHours), field("Route speed (m/s)", etSpeed)),
            bSource,
            row(btn("Start", OLIVE) { startSession() }, btn("Stop & Clear", RUST) { MockService.stop(this) })
        )

        checkBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val pre = card(
            tv("PRE-FLIGHT", 11f, OLIVE, bold = true), checkBox,
            row(btn("Grant permissions", OLIVE) { requestPerms() }, btn("Developer options", SLATE) { Readiness.launch(this, Readiness.devOptions()) }),
            row(btn("Location settings", SLATE) { Readiness.launch(this, Readiness.locationSettings()) },
                btn("Battery settings", SLATE) { Readiness.launch(this, Readiness.batterySettings(this)) })
        )

        val limits = card(
            tv("KNOWN OS LIMITS", 11f, OLIVE, bold = true),
            tv(
                "- Mock app must be selected by hand in Developer options; Android has no API for it.\n" +
                    "- Every fix carries Location.isMock() = true. It is visible to apps and not hidden.\n" +
                    "- WhatsApp Live Location can rubber-band between mock and real fixes (Fused blends Wi-Fi/cell/BLE). " +
                    "Turn off Wi-Fi/Bluetooth scanning; if it still snaps back, fall back to a static location pin.\n" +
                    "- Swiping the app from Recents stops the session by design.",
                12f, SLATE
            )
        )
        return page(tv("LocoFake", 26f, SLATE, bold = true), tv("QA mock-location utility. Sideload only.", 12f, OLIVE).apply { setPadding(0, 0, 0, dp(12)) },
            status, form, pre, limits)
    }

    private fun refreshToggles() {
        bInterval.text = "Interval: ${cur.intervalMs / 1000} s"
        bAuto.text = "Auto-stop: ${if (cur.autoStop) "ON" else "OFF"}"
        bSource.text = "Source: " + (cur.routeName?.let { "Route - $it" } ?: "Fixed pin")
    }

    private fun loadForm(p: Params) {
        cur = p
        etLat.setText(f(p.lat)); etLon.setText(f(p.lon))
        etAlt.setText(f(p.alt, 1)); etAcc.setText(f(p.accuracy.toDouble(), 1))
        etHours.setText(f(p.targetHours, 1)); etSpeed.setText(f(p.speedMps, 1))
        sbJit.progress = (p.jitterM * 10).toInt()
        refreshToggles()
    }

    private fun err(m: String): Params? { toast(m); return null }

    private fun readForm(): Params? {
        fun d(e: EditText) = e.text.toString().trim().replace(',', '.').toDoubleOrNull()
        val lat = d(etLat)
        val lon = d(etLon)
        if (lat == null || lat !in -90.0..90.0) return err("Latitude must be between -90 and 90")
        if (lon == null || lon !in -180.0..180.0) return err("Longitude must be between -180 and 180")
        cur = cur.copy(
            lat = lat, lon = lon,
            alt = d(etAlt) ?: 0.0,
            accuracy = (d(etAcc)?.takeIf { it > 0 } ?: 5.0).toFloat(),
            jitterM = sbJit.progress / 10f,
            targetHours = d(etHours)?.takeIf { it > 0 } ?: 8.0,
            speedMps = d(etSpeed)?.takeIf { it > 0 } ?: 1.4
        )
        Store.params = cur // "last used parameters"
        return cur
    }

    private fun startSession() {
        val p = readForm() ?: return
        if (!Readiness.hasFine(this)) { requestPerms(); return }
        if (lastMock == false) {
            toast("Select LocoFake as the mock location app in Developer options first")
            return
        }
        Store.params = p
        MockService.start(this)
        toast("Starting…")
    }

    private fun requestPerms() {
        val need = ArrayList<String>()
        if (!Readiness.hasFine(this)) {
            need += Manifest.permission.ACCESS_FINE_LOCATION
            need += Manifest.permission.ACCESS_COARSE_LOCATION
        }
        if (Build.VERSION.SDK_INT >= 33 && !Readiness.hasNotif(this)) need += Manifest.permission.POST_NOTIFICATIONS
        // Background location is NOT needed: the foreground service is started while the app is visible.
        if (need.isEmpty()) toast("Permissions already granted") else requestPermissions(need.toTypedArray(), 1)
    }

    private fun refreshChecklist() {
        val mock = Readiness.isMockApp(this)
        lastMock = mock
        checkBox.removeAllViews()
        Readiness.all(this, mock).forEach { c ->
            val tag = when (c.ok) { true -> "[ OK ]"; false -> "[FAIL]"; null -> "[ !! ]" }
            val col = when (c.ok) { true -> OLIVE; false -> RUST; null -> SLATE }
            checkBox.addView(tv("$tag ${c.label}", 12f, col, bold = true, mono = true))
            if (c.detail.isNotEmpty()) {
                checkBox.addView(tv(c.detail, 12f, SLATE).apply { setPadding(dp(44), 0, 0, dp(6)) })
            }
        }
    }

    // ---------------------------------------------------------------- Library tab

    private fun buildLibrary(): View {
        libBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        return page(libBox)
    }

    private fun renderLibrary() {
        libBox.removeAllViews()

        val pinName = et(text = true).apply { hint = "Pin name" }
        val pins = card(
            tv("SAVED PINS", 11f, OLIVE, bold = true), pinName,
            btn("Save current coordinates", OLIVE) {
                val p = readForm() ?: return@btn
                val n = pinName.text.toString().trim().ifEmpty { "${f(p.lat, 4)}, ${f(p.lon, 4)}" }
                Store.pins = Store.pins + Pin(n, p.lat, p.lon, p.alt)
                renderLibrary()
            }
        )
        Store.pins.forEach { pin ->
            pins.addView(itemRow(
                "${pin.name}\n${f(pin.lat, 5)}, ${f(pin.lon, 5)}",
                "Use" to { loadForm(cur.copy(lat = pin.lat, lon = pin.lon, alt = pin.alt, routeName = null)); show(0) },
                "Del" to { Store.pins = Store.pins.filter { it != pin }; renderLibrary() }
            ))
        }

        val routes = card(
            tv("GPX ROUTES", 11f, OLIVE, bold = true),
            btn("Import GPX file", OLIVE) {
                @Suppress("DEPRECATION")
                startActivityForResult(
                    Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), 7
                )
            }
        )
        Store.routes.forEach { r ->
            val km = Path(r.pts).total / 1000.0
            routes.addView(itemRow(
                "${r.name}\n${r.pts.size} pts - ${f(km, 2)} km",
                "Use" to { loadForm(cur.copy(routeName = r.name)); show(0) },
                "Del" to { Store.routes = Store.routes.filter { it.name != r.name }; renderLibrary() }
            ))
        }

        val presetName = et(text = true).apply { hint = "Preset name" }
        val presets = card(
            tv("SESSION PRESETS", 11f, OLIVE, bold = true), presetName,
            btn("Save preset from Control", OLIVE) {
                val p = readForm() ?: return@btn
                val n = presetName.text.toString().trim().ifEmpty { "${f(p.targetHours, 1)} h preset" }
                Store.presets = Store.presets.filter { it.name != n } + Preset(n, p)
                renderLibrary()
            }
        )
        Store.presets.forEach { pr ->
            val p = pr.params
            presets.addView(itemRow(
                "${pr.name}\n${f(p.targetHours, 1)} h - drift ${f(p.jitterM.toDouble(), 1)} m - ${p.intervalMs / 1000} s",
                "Load" to { loadForm(pr.params); show(0) },
                "Del" to { Store.presets = Store.presets.filter { it.name != pr.name }; renderLibrary() }
            ))
        }

        libBox.addView(pins); libBox.addView(routes); libBox.addView(presets)
    }

    private fun importGpx(uri: Uri) {
        try {
            val txt = contentResolver.openInputStream(uri)!!.bufferedReader().use { it.readText() }
            val pts = Gpx.parse(txt)
            require(pts.isNotEmpty()) { "no trkpt/rtept/wpt found" }
            var name = uri.lastPathSegment ?: "route"
            contentResolver.query(uri, null, null, null, null)?.use {
                if (it.moveToFirst()) {
                    val i = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (i >= 0) name = it.getString(i)
                }
            }
            Store.routes = Store.routes.filter { it.name != name } + Route(name, pts)
            DiagLog.log("Imported GPX '$name' (${pts.size} points)")
            renderLibrary()
        } catch (e: Exception) {
            toast("GPX import failed: ${e.message}")
        }
    }

    // ---------------------------------------------------------------- Diagnostics tab

    private fun buildDiag(): View {
        tvFacts = tv("", 12f, SLATE, mono = true)
        tvLog = tv("", 11f, SLATE, mono = true).apply { setTextIsSelectable(true) }
        return page(
            card(tv("LIVE", 11f, OLIVE, bold = true), tvFacts),
            card(tv("EVENT LOG (newest first)", 11f, OLIVE, bold = true), tvLog, btn("Clear log", SLATE) { DiagLog.clear(); refreshLive() })
        )
    }

    // ---------------------------------------------------------------- live refresh

    private fun refreshLive() {
        val s = EngineState
        val now = SystemClock.elapsedRealtime()
        val fixAge = if (s.lastFixWallMs == 0L) -1L else (System.currentTimeMillis() - s.lastFixWallMs) / 1000
        if (s.running) {
            val el = now - s.startElapsedMs
            val rem = s.targetMs - el
            tvState.text = "RUNNING"
            tvState.setTextColor(OLIVE)
            tvCoord.text = "${f(s.lat)}, ${f(s.lon)}"
            tvTimes.text = "Runtime   ${Fmt.hms(el)}\nRemaining ${Fmt.hms(rem)}  (target ${f(s.targetMs / 3_600_000.0, 1)} h)"
            tvFix.text = "last fix ${fixAge}s ago - ${s.fixCount} fixes"
        } else {
            tvState.text = "IDLE"
            tvState.setTextColor(SLATE)
            tvCoord.text = "-"
            tvTimes.text = ""
            tvFix.text = s.providerStatus
        }

        val pm = getSystemService(android.os.PowerManager::class.java)
        val sb = StringBuilder()
        sb.append("Provider:        ${s.providerStatus}\n")
        sb.append("Last injected:   ").append(if (s.lastFixWallMs == 0L) "never" else "${timeFmt.format(Date(s.lastFixWallMs))} (${fixAge}s ago)").append('\n')
        sb.append("Fixes (session): ${s.fixCount}\n")
        sb.append("Restarts/kills:  ${Store.restarts}\n")
        sb.append("Mock app set:    ${lastMock ?: "unknown"}\n")
        sb.append("Battery exempt:  ${Readiness.batteryUnrestricted(this)}\n")
        sb.append("Doze (idle):     ${pm.isDeviceIdleMode}\n")
        sb.append("Battery saver:   ${pm.isPowerSaveMode}\n")
        if (s.running && fixAge > 5) sb.append("WARN: no fix for ${fixAge}s - service may be throttled or killed\n")
        if (!Readiness.batteryUnrestricted(this)) sb.append("WARN: not battery-exempt; Doze can stall long sessions\n")
        if (pm.isPowerSaveMode) sb.append("WARN: Battery saver ON; background work may be restricted\n")
        tvFacts.text = sb.toString().trimEnd()
        tvLog.text = DiagLog.text()
    }
}
