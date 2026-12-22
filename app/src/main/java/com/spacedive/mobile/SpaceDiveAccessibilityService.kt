package com.spacedive.mobile

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.util.DisplayMetrics
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.ByteArrayOutputStream
import java.util.Locale
import kotlin.coroutines.resume

class SpaceDiveAccessibilityService : AccessibilityService() {

    companion object {
        var instance: SpaceDiveAccessibilityService? = null
    }

    private val errHandler = CoroutineExceptionHandler { _, t ->
        overlay?.setWorking(false)
        overlay?.updateStatus("Error: ${t.message?.take(36) ?: "retry"}")
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main + errHandler)
    private var overlay: FloatingOverlayManager? = null
    private var agent: VisionAgentEngine? = null
    private var activeJob: Job? = null
    private var appIndex: Map<String, String> = emptyMap()
    private var tts: TextToSpeech? = null
    private var ttsReady = false

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        try { refreshAppIndex() } catch (_: Throwable) {}
        try { initTts() } catch (_: Throwable) {}
        agent = VisionAgentEngine(this, this)
        overlay = FloatingOverlayManager(
            context = this,
            onRunCommand = { cmd -> runGoal(cmd) },
            onStopCommand = { stopGoal() }
        )
        overlay?.show()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onDestroy() {
        activeJob?.cancel()
        agent?.cancel()
        overlay?.hide()
        try { tts?.stop(); tts?.shutdown() } catch (_: Throwable) {}
        scope.cancel()
        if (instance === this) instance = null
        super.onDestroy()
    }

    private fun initTts() {
        tts = TextToSpeech(this) { status ->
            ttsReady = (status == TextToSpeech.SUCCESS)
            if (ttsReady) reloadVoiceSettings()
        }
    }

    fun reloadVoiceSettings() {
        val engine = tts ?: return
        if (!ttsReady) return
        try {
            val savedName = Prefs.getTtsVoiceName(this)
            val voices = try { engine.voices } catch (_: Throwable) { null }
            val chosen = if (savedName.isNotBlank()) {
                voices?.firstOrNull { it.name == savedName }
            } else {
                voices?.firstOrNull { it.locale.language == "te" }
                    ?: voices?.firstOrNull { it.locale.language == "en" && it.locale.country == "IN" }
            }
            if (chosen != null) engine.voice = chosen else engine.language = Locale("en", "IN")
            when (Prefs.getVoicePreset(this)) {
                "Deep" -> { engine.setPitch(0.82f); engine.setSpeechRate(0.98f) }
                "Bright" -> { engine.setPitch(1.18f); engine.setSpeechRate(1.06f) }
                "Fast" -> { engine.setPitch(1.02f); engine.setSpeechRate(1.28f) }
                else -> { engine.setPitch(1.0f); engine.setSpeechRate(1.05f) }
            }
        } catch (_: Throwable) {}
    }

    fun speak(text: String) {
        if (!ttsReady || text.isBlank()) return
        try { tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "spacedive_tts") } catch (_: Throwable) {}
    }

    fun showFloatingBar() { overlay?.show(); overlay?.refreshHandsFreeState() }
    fun refreshHandsFreeState() { overlay?.refreshHandsFreeState() }
    fun setWorking(working: Boolean) { overlay?.setWorking(working) }
    fun updateStatus(text: String) { overlay?.updateStatus(text) }
    fun showTapHighlight(xPx: Float, yPx: Float, label: String = "") { overlay?.showTapHighlight(xPx, yPx, label) }

    fun runGoal(goal: String) {
        activeJob?.cancel()
        agent?.cancel()
        activeJob = scope.launch {
            try { agent?.runGoal(goal) } catch (t: Throwable) {
                setWorking(false)
                updateStatus("Error: ${t.message?.take(36) ?: "retry"}")
            }
        }
    }

    fun stopGoal() {
        agent?.cancel()
        activeJob?.cancel()
        setWorking(false)
    }

    fun getScreenSize(): Pair<Int, Int> {
        return try {
            val wm = getSystemService(WINDOW_SERVICE) as WindowManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val b = wm.currentWindowMetrics.bounds
                b.width().coerceAtLeast(1) to b.height().coerceAtLeast(1)
            } else {
                @Suppress("DEPRECATION")
                val dm = DisplayMetrics()
                @Suppress("DEPRECATION")
                wm.defaultDisplay.getRealMetrics(dm)
                dm.widthPixels.coerceAtLeast(1) to dm.heightPixels.coerceAtLeast(1)
            }
        } catch (_: Throwable) { 1080 to 2400 }
    }

    fun normToPx(nx: Double, ny: Double): Pair<Float, Float> {
        val (w, h) = getScreenSize()
        return ((nx.coerceIn(0.0, 1000.0) / 1000.0 * w).toFloat()) to ((ny.coerceIn(0.0, 1000.0) / 1000.0 * h).toFloat())
    }

    fun refreshAppIndex() {
        val pm = packageManager
        val intent = Intent(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) }
        val resolved = pm.queryIntentActivities(intent, PackageManager.MATCH_ALL)
        val map = LinkedHashMap<String, String>()
        for (ri in resolved) {
            val label = ri.loadLabel(pm)?.toString()?.trim()?.lowercase() ?: continue
            val pkg = ri.activityInfo?.packageName ?: continue
            map[label] = pkg
        }
        appIndex = map
    }

    fun openAppByName(query: String): String {
        return try {
            val q = query.trim().lowercase()
            if (q.isEmpty()) return "Empty app name"
            if (appIndex.isEmpty()) refreshAppIndex()
            val pkg = appIndex[q]
                ?: appIndex.entries.firstOrNull { it.key.startsWith(q) }?.value
                ?: appIndex.entries.firstOrNull { it.key.contains(q) }?.value
                ?: return "App not found: $query"
            val launch = packageManager.getLaunchIntentForPackage(pkg) ?: return "Cannot launch $query"
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(launch)
            "Opened $query"
        } catch (_: Throwable) { "Could not open $query" }
    }

    fun performBack() { try { performGlobalAction(GLOBAL_ACTION_BACK) } catch (_: Throwable) {} }
    fun performHome() { try { performGlobalAction(GLOBAL_ACTION_HOME) } catch (_: Throwable) {} }
    fun performRecents() { try { performGlobalAction(GLOBAL_ACTION_RECENTS) } catch (_: Throwable) {} }

    fun tapPx(x: Float, y: Float) {
        try {
            val (w, h) = getScreenSize()
            val cx = x.coerceIn(1f, (w - 1).toFloat())
            val cy = y.coerceIn(1f, (h - 1).toFloat())
            val path = Path().apply { moveTo(cx, cy) }
            val stroke = GestureDescription.StrokeDescription(path, 0L, 55L)
            dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
        } catch (_: Throwable) {}
    }

    fun swipeNormalized(x1: Double, y1: Double, x2: Double, y2: Double, durationMs: Long = 260L) {
        try {
            val (sx, sy) = normToPx(x1, y1)
            val (ex, ey) = normToPx(x2, y2)
            val path = Path().apply { moveTo(sx.coerceAtLeast(1f), sy.coerceAtLeast(1f)); lineTo(ex.coerceAtLeast(1f), ey.coerceAtLeast(1f)) }
            val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs.coerceIn(120L, 900L))
            dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
        } catch (_: Throwable) {}
    }

    private fun isVoiceOrMicNode(node: AccessibilityNodeInfo): Boolean {
        return try {
            val label = ((node.text?.toString() ?: "") + " " + (node.contentDescription?.toString() ?: "") + " " + (node.viewIdResourceName ?: "")).lowercase()
            label.contains("voice") || label.contains("mic") || label.contains("speak") || label.contains("assistant")
        } catch (_: Throwable) { false }
    }

    fun tapNodeByText(target: String): Boolean {
        return try {
            val root = rootInActiveWindow ?: return false
            val q = target.trim().lowercase()
            if (q.isEmpty()) return false
            var best: AccessibilityNodeInfo? = null
            fun walk(n: AccessibilityNodeInfo?) {
                if (n == null || best != null) return
                if (!isVoiceOrMicNode(n)) {
                    val txt = (n.text?.toString() ?: "").lowercase()
                    val desc = (n.contentDescription?.toString() ?: "").lowercase()
                    if (txt.contains(q) || desc.contains(q)) { best = n; return }
                }
                for (i in 0 until n.childCount) walk(n.getChild(i))
            }
            walk(root)
            val found = best ?: return false
            var cur: AccessibilityNodeInfo? = found
            while (cur != null) {
                if (cur.isClickable) { cur.performAction(AccessibilityNodeInfo.ACTION_CLICK); return true }
                cur = cur.parent
            }
            val r = Rect()
            found.getBoundsInScreen(r)
            if (!r.isEmpty) {
                showTapHighlight(r.exactCenterX(), r.exactCenterY())
                tapPx(r.exactCenterX(), r.exactCenterY())
                return true
            }
            false
        } catch (_: Throwable) { false }
    }

    suspend fun quickLocalSearch(query: String): Boolean {
        return try {
            val q = query.trim()
            if (q.isEmpty()) return false
            val root = rootInActiveWindow ?: return false

            var editNode = findFirstEditable(root)
            if (editNode == null) {
                val trigger = findSearchTrigger(root) ?: return false
                val r = Rect()
                trigger.getBoundsInScreen(r)
                if (trigger.isClickable) trigger.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                else if (!r.isEmpty) tapPx(r.exactCenterX(), r.exactCenterY())
                delay(450L)
                editNode = rootInActiveWindow?.let { findFirstEditable(it) }
            }
            if (editNode == null) return false
            setNodeTextAndSubmit(editNode, q, true)
            true
        } catch (_: Throwable) { false }
    }

    fun typeTextInFocusedOrSearch(text: String, submit: Boolean): String {
        return try {
            val root = rootInActiveWindow ?: return "No active window"
            val target = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: findFirstEditable(root)
                ?: return "No text input found"
            setNodeTextAndSubmit(target, text, submit)
            "Typed $text"
        } catch (_: Throwable) { "Typing failed" }
    }

    private fun setNodeTextAndSubmit(node: AccessibilityNodeInfo, text: String, submit: Boolean) {
        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        if (submit) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
            } else {
                val (w, h) = getScreenSize()
                tapPx(w * 0.91f, h * 0.93f)
            }
        }
    }

    private fun findFirstEditable(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (root.isEditable && !isVoiceOrMicNode(root)) return root
        for (i in 0 until root.childCount) {
            val res = findFirstEditable(root.getChild(i) ?: continue)
            if (res != null) return res
        }
        return null
    }

    private fun findSearchTrigger(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var candidate: AccessibilityNodeInfo? = null
        fun walk(n: AccessibilityNodeInfo?) {
            if (n == null || candidate != null) return
            if (!isVoiceOrMicNode(n)) {
                val txt = (n.text?.toString() ?: "").lowercase()
                val desc = (n.contentDescription?.toString() ?: "").lowercase()
                val id = (n.viewIdResourceName ?: "").lowercase()
                if (txt.contains("search") || desc.contains("search") || id.contains("search")) {
                    val r = Rect()
                    n.getBoundsInScreen(r)
                    if (!r.isEmpty) { candidate = n; return }
                }
            }
            for (i in 0 until n.childCount) walk(n.getChild(i))
        }
        walk(root)
        return candidate
    }

    suspend fun captureScreenJpeg(maxWidth: Int = 480, quality: Int = 48): ByteArray? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        overlay?.setBarHiddenForCapture(true)
        delay(60L)
        return try {
            suspendCancellableCoroutine { cont ->
                takeScreenshot(
                    Display.DEFAULT_DISPLAY,
                    mainExecutor,
                    object : TakeScreenshotCallback {
                        override fun onSuccess(screenshot: ScreenshotResult) {
                            try {
                                val hw = Bitmap.wrapHardwareBuffer(screenshot.hardwareBuffer, screenshot.colorSpace)
                                val soft = hw?.copy(Bitmap.Config.ARGB_8888, false)
                                screenshot.hardwareBuffer.close()
                                if (soft == null) { if (cont.isActive) cont.resume(null); return }
                                val scaled = if (soft.width > maxWidth) {
                                    val newH = (soft.height.toFloat() * maxWidth / soft.width).toInt().coerceAtLeast(1)
                                    Bitmap.createScaledBitmap(soft, maxWidth, newH, true)
                                } else soft
                                val out = ByteArrayOutputStream()
                                scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)
                                if (scaled !== soft) scaled.recycle()
                                soft.recycle()
                                if (cont.isActive) cont.resume(out.toByteArray())
                            } catch (_: Throwable) {
                                if (cont.isActive) cont.resume(null)
                            }
                        }
                        override fun onFailure(errorCode: Int) {
                            if (cont.isActive) cont.resume(null)
                        }
                    }
                )
            }
        } catch (_: Throwable) {
            null
        } finally {
            overlay?.setBarHiddenForCapture(false)
        }
    }

    fun dumpCompactUiTree(maxItems: Int = 35): String {
        return try {
            val root = rootInActiveWindow ?: return ""
            val (w, h) = getScreenSize()
            val lines = mutableListOf<String>()
            fun walk(node: AccessibilityNodeInfo?) {
                if (node == null || lines.size >= maxItems) return
                val label = (node.text?.toString() ?: node.contentDescription?.toString() ?: "").trim()
                if (label.isNotEmpty() && (node.isClickable || node.isEditable || node.isVisibleToUser)) {
                    val r = Rect()
                    node.getBoundsInScreen(r)
                    if (!r.isEmpty) {
                        val cx = ((r.centerX().toDouble() / w) * 1000).toInt().coerceIn(0, 1000)
                        val cy = ((r.centerY().toDouble() / h) * 1000).toInt().coerceAtLeast(0).coerceAtMost(1000)
                        val tag = when {
                            isVoiceOrMicNode(node) -> "[MIC-DO-NOT-TAP]"
                            node.isEditable -> "[INPUT]"
                            node.isClickable -> "[BTN]"
                            else -> "[TXT]"
                        }
                        lines.add("$tag \"${label.take(45)}\" @($cx,$cy)")
                    }
                }
                for (i in 0 until node.childCount) walk(node.getChild(i))
            }
            walk(root)
            lines.joinToString("\n")
        } catch (_: Throwable) { "" }
    }
}
