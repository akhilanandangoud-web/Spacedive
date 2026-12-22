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
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.*
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume

class SpaceDiveAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: SpaceDiveAccessibilityService? = null
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var overlay: FloatingOverlayManager? = null
    private var agent: VisionAgentEngine? = null
    private var appIndex: Map<String, String> = emptyMap()

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        refreshAppIndex()
        agent = VisionAgentEngine(this, scope)
        overlay = FloatingOverlayManager(this, agent!!)
        if (Settings.canDrawOverlays(this)) {
            overlay?.show()
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {
        agent?.stopCurrentTask("Interrupted")
    }

    override fun onDestroy() {
        super.onDestroy()
        agent?.stopCurrentTask("Service stopped")
        overlay?.hide()
        scope.cancel()
        instance = null
    }

    fun showFloatingBar() { overlay?.show() }
    fun reloadVoiceSettings() { overlay?.reloadSettings() }
    fun updateStatus(text: String) { overlay?.setStatus(text) }
    fun speak(text: String) { overlay?.speak(text) }
    fun setWorking(active: Boolean) { overlay?.setWorking(active) }
    fun showTapHighlight(xPx: Float, yPx: Float, label: String = "") { overlay?.showHighlightCircle(xPx, yPx, label) }
    fun askUserConfirmation(reason: String, detail: String, onResult: (Boolean, String?) -> Unit) {
        overlay?.showSafetyDialog(reason, detail, onResult)
    }

    fun getScreenSize(): Pair<Int, Int> {
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val b = wm.currentWindowMetrics.bounds
            b.width() to b.height()
        } else {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(dm)
            dm.widthPixels to dm.heightPixels
        }
    }

    fun normToPx(nx: Double, ny: Double): Pair<Float, Float> {
        val (w, h) = getScreenSize()
        val x = (nx.coerceIn(0.0, 1000.0) / 1000.0 * w).toFloat()
        val y = (ny.coerceIn(0.0, 1000.0) / 1000.0 * h).toFloat()
        return x to y
    }

    fun refreshAppIndex() {
        val pm = packageManager
        val intent = Intent(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) }
        val resolved = pm.queryIntentActivities(intent, PackageManager.MATCH_ALL)
        val map = LinkedHashMap<String, String>()
        for (ri in resolved) {
            val label = ri.loadLabel(pm)?.toString()?.trim()?.lowercase() ?: continue
            val pkg = ri.activityInfo?.packageName ?: continue
            if (label.isNotEmpty()) map[label] = pkg
        }
        appIndex = map
    }

    fun openAppByName(query: String): String {
        if (appIndex.isEmpty()) refreshAppIndex()
        val q = query.trim().lowercase()
        val pkg = appIndex[q]
            ?: appIndex.entries.firstOrNull { it.key.contains(q) || q.contains(it.key) }?.value
            ?: appIndex.values.firstOrNull { it.lowercase().contains(q.replace(" ", "")) }
            ?: query.trim()

        val launch = packageManager.getLaunchIntentForPackage(pkg)
            ?: return "App not found: $query"
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(launch)
        return "Opened $query"
    }

    suspend fun captureScreenJpeg(maxWidth: Int = 540, quality: Int = 55): ByteArray? =
        suspendCancellableCoroutine { cont ->
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                cont.resume(null)
                return@suspendCancellableCoroutine
            }
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                mainExecutor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(screenshot: ScreenshotResult) {
                        try {
                            val hw = Bitmap.wrapHardwareBuffer(screenshot.hardwareBuffer, screenshot.colorSpace)
                            screenshot.hardwareBuffer.close()
                            if (hw == null) { cont.resume(null); return }
                            val soft = hw.copy(Bitmap.Config.ARGB_8888, false)
                            hw.recycle()
                            val scaled = if (soft.width > maxWidth) {
                                val newH = (soft.height.toFloat() * maxWidth / soft.width).toInt().coerceAtLeast(1)
                                Bitmap.createScaledBitmap(soft, maxWidth, newH, true).also { soft.recycle() }
                            } else soft
                            val out = ByteArrayOutputStream()
                            scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)
                            scaled.recycle()
                            cont.resume(out.toByteArray())
                        } catch (_: Exception) {
                            cont.resume(null)
                        }
                    }
                    override fun onFailure(errorCode: Int) { cont.resume(null) }
                }
            )
        }

    fun dumpCompactUiTree(maxItems: Int = 35): String {
        val root = rootInActiveWindow ?: return ""
        val (w, h) = getScreenSize()
        val lines = mutableListOf<String>()
        fun walk(node: AccessibilityNodeInfo?) {
            if (node == null || lines.size >= maxItems) return
            val label = (node.text?.toString() ?: node.contentDescription?.toString() ?: "").trim()
            if (label.isNotEmpty() && (node.isClickable || node.isEditable || label.length <= 40)) {
                val r = Rect()
                node.getBoundsInScreen(r)
                val cx = ((r.centerX().toDouble() / w) * 1000).toInt().coerceIn(0, 1000)
                val cy = ((r.centerY().toDouble() / h) * 1000).toInt().coerceIn(0, 1000)
                val low = label.lowercase()
                val isMic = low.contains("voice search") || low.contains("search by voice") ||
                    low.contains("microphone") || low == "mic" || low.contains("voice input")
                val tag = when {
                    isMic -> "MIC-DO-NOT-TAP"
                    node.isEditable -> "INPUT"
                    node.isClickable -> "BTN"
                    else -> "TXT"
                }
                lines.add("[$tag ($cx,$cy)] ${label.take(36)}")
            }
            for (i in 0 until node.childCount) {
                walk(node.getChild(i))
                if (lines.size >= maxItems) break
            }
        }
        walk(root)
        return lines.joinToString("\n")
    }

    suspend fun performTap(nx: Double, ny: Double, durationMs: Long = 60L): String {
        val (x, y) = normToPx(nx, ny)
        showTapHighlight(x, y)
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0, durationMs)
        dispatchGestureAwait(GestureDescription.Builder().addStroke(stroke).build())
        return "tap(${x.toInt()},${y.toInt()})"
    }

    suspend fun performSwipe(x1: Double, y1: Double, x2: Double, y2: Double, durationMs: Long = 260L): String {
        val (px1, py1) = normToPx(x1, y1)
        val (px2, py2) = normToPx(x2, y2)
        val path = Path().apply { moveTo(px1, py1); lineTo(px2, py2) }
        val stroke = GestureDescription.StrokeDescription(path, 0, durationMs.coerceIn(100L, 1500L))
        dispatchGestureAwait(GestureDescription.Builder().addStroke(stroke).build())
        return "swipe(${px1.toInt()},${py1.toInt()}->${px2.toInt()},${py2.toInt()})"
    }

    fun performType(text: String, pressEnter: Boolean = false): String {
        val root = rootInActiveWindow ?: return "type_failed(no_window)"
        val target = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: findFirstEditable(root)
        if (target != null) {
            target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            if (pressEnter && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                target.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
            }
            return "type('$text')"
        }
        return "type_failed(no_editable_field)"
    }

    fun performSystemKey(key: String): String {
        val action = when (key.trim().uppercase()) {
            "HOME" -> GLOBAL_ACTION_HOME
            "BACK" -> GLOBAL_ACTION_BACK
            "RECENTS" -> GLOBAL_ACTION_RECENTS
            "NOTIFICATIONS" -> GLOBAL_ACTION_NOTIFICATIONS
            else -> GLOBAL_ACTION_BACK
        }
        performGlobalAction(action)
        return "key($key)"
    }

    suspend fun tapNodeByText(query: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val q = query.trim().lowercase()
        if (q.isEmpty()) return false
        val (w, h) = getScreenSize()
        var best: Rect? = null
        fun walk(node: AccessibilityNodeInfo?) {
            if (node == null || best != null) return
            val label = (node.text?.toString() ?: node.contentDescription?.toString() ?: "").trim().lowercase()
            if (label.isNotEmpty() && label.contains(q) &&
                !label.contains("voice search") && !label.contains("microphone")) {
                val r = Rect()
                node.getBoundsInScreen(r)
                if (r.width() > 10 && r.height() > 10) best = r
            }
            for (i in 0 until node.childCount) {
                walk(node.getChild(i))
                if (best != null) break
            }
        }
        walk(root)
        val r = best ?: return false
        performTap((r.centerX().toDouble() / w) * 1000.0, (r.centerY().toDouble() / h) * 1000.0)
        return true
    }

    suspend fun quickLocalSearch(query: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val edit = findFirstEditable(root)
        if (edit != null) {
            performType(query, true)
            return true
        }
        if (tapNodeByText("search")) {
            delay(280L)
            val res = performType(query, true)
            return !res.startsWith("type_failed")
        }
        return false
    }

    private fun findFirstEditable(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.isEditable) return node
        for (i in 0 until node.childCount) {
            val found = findFirstEditable(node.getChild(i))
            if (found != null) return found
        }
        return null
    }

    private suspend fun dispatchGestureAwait(gesture: GestureDescription): Boolean =
        suspendCancellableCoroutine { cont ->
            dispatchGesture(gesture, object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    if (cont.isActive) cont.resume(true)
                }
                override fun onCancelled(gestureDescription: GestureDescription?) {
                    if (cont.isActive) cont.resume(false)
                }
            }, null)
        }
}
