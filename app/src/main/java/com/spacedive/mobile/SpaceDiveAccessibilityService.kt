package com.spacedive.mobile

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class SpaceDiveAccessibilityService : AccessibilityService() {

    companion object { @Volatile var instance: SpaceDiveAccessibilityService? = null }

    lateinit var overlay: SkydiveOverlay
        private set

    private val handler = CoroutineExceptionHandler { _, _ -> }
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default + handler)
    private var currentTaskJob: Job? = null
    private val sessionHistory = mutableListOf<String>()
    @Volatile var isExecuting: Boolean = false
        private set

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        overlay = SkydiveOverlay(this)
        overlay.attach()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onDestroy() {
        currentTaskJob?.cancel(); serviceScope.cancel()
        if (::overlay.isInitialized) overlay.detach()
        if (instance === this) instance = null
        super.onDestroy()
    }

    fun clearHistory() { sessionHistory.clear() }

    fun executeCommand(rawCmd: String, speaker: VoiceSpeaker?) {
        val cmd = rawCmd.trim().trimEnd('.', '!', '?', ',')
        if (cmd.isEmpty()) return
        currentTaskJob?.cancel()
        currentTaskJob = serviceScope.launch {
            isExecuting = true
            try {
                val engine = VisionAgentEngine(this@SpaceDiveAccessibilityService)
                if (engine.isWebQuestion(cmd)) {
                    overlay.showCursorWithBubble("Searching…", autoHideBubbleMs = 4000L)
                    val answer = engine.answerWebQuestion(cmd)
                    overlay.showCursorWithBubble(answer, autoHideBubbleMs = 5500L)
                    speaker?.speak(answer)
                    sessionHistory.add(cmd)
                    return@launch
                }
                if (tryFastLocalCommand(cmd)) { sessionHistory.add(cmd); return@launch }
                runVisionLoop(cmd, engine, speaker)
                sessionHistory.add(cmd)
            } finally {
                isExecuting = false
                if (VoiceSessionController.isRunning) overlay.showCursorIdle()
            }
        }
    }

    private suspend fun tryFastLocalCommand(cmd: String): Boolean {
        val lower = cmd.lowercase().trim().trimEnd('.', '!', '?', ',')
        val dm = resources.displayMetrics
        val cx = dm.widthPixels / 2f
        when {
            lower == "go home" || lower == "home" || lower == "close it" || lower == "close this" -> {
                performGlobalAction(GLOBAL_ACTION_HOME); return true
            }
            lower == "go back" || lower == "back" -> {
                performGlobalAction(GLOBAL_ACTION_BACK); return true
            }
            lower.contains("scroll down") || lower.contains("swipe up") -> {
                performCursorDrag(cx, dm.heightPixels * 0.72f, cx, dm.heightPixels * 0.25f, 340L); return true
            }
            lower.contains("scroll up") || lower.contains("swipe down") -> {
                performCursorDrag(cx, dm.heightPixels * 0.28f, cx, dm.heightPixels * 0.75f, 340L); return true
            }
        }
        val openMatch = Regex("""^(?:please\s+)?open\s+(?:the\s+)?([a-zA-Z0-9 ]+)$""").find(lower)
        if (openMatch != null && !lower.contains(" and ")) {
            val appName = openMatch.groupValues[1].trim()
            if (tapVisibleIconByName(appName)) return true
            if (launchAppByName(appName)) return true
        }
        val m = Regex("""(?:search|find|play)\s+(.+?)\s+(?:on|in)\s+([a-zA-Z0-9 ]+)""").find(lower)
        if (m != null) {
            val appName = m.groupValues[2].trim()
            if (tapVisibleIconByName(appName) || launchAppByName(appName)) {
                delay(1500)
                if (quickLocalSearch(m.groupValues[1].trim())) return true
            }
            return false
        }
        return false
    }

    private suspend fun tapVisibleIconByName(name: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val q = name.lowercase().trim()
        val node = findNode(root) { n ->
            val t = (n.text?.toString() ?: "").lowercase().trim()
            val d = (n.contentDescription?.toString() ?: "").lowercase().trim()
            t == q || d == q || (q.length >= 4 && (t.contains(q) || d.contains(q)))
        } ?: return false
        val r = Rect(); node.getBoundsInScreen(r)
        if (r.width() <= 10 || r.height() <= 10) return false
        performCursorTap(r.exactCenterX(), r.exactCenterY())
        return true
    }

    private suspend fun quickLocalSearch(query: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val searchNode = findNode(root) { node ->
            val desc = (node.contentDescription?.toString() ?: "").lowercase()
            val txt = (node.text?.toString() ?: "").lowercase()
            val id = (node.viewIdResourceName ?: "").lowercase()
            val isMic = desc.contains("voice") || desc.contains("mic") || id.contains("voice") || id.contains("mic")
            !isMic && (desc.contains("search") || txt.contains("search") || id.contains("search"))
        } ?: return false
        val rect = Rect(); searchNode.getBoundsInScreen(rect)
        if (rect.width() <= 0 || rect.height() <= 0) return false
        performCursorTap(rect.exactCenterX(), rect.exactCenterY()); delay(550)

        val root2 = rootInActiveWindow ?: return false
        val edit = findNode(root2) { it.isEditable || (it.className?.toString()?.contains("EditText") == true) } ?: return false
        val er = Rect(); edit.getBoundsInScreen(er)
        performCursorTap(er.exactCenterX(), er.exactCenterY()); delay(220)
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, query) }
        edit.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args); delay(250)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            edit.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        }
        return true
    }

    private suspend fun runVisionLoop(goal: String, engine: VisionAgentEngine, speaker: VoiceSpeaker?) {
        val dm = resources.displayMetrics
        val stepHistory = mutableListOf<String>()
        for (stepIdx in 1..6) {
            val uiTree = dumpUiTree()
            val shot = captureScreenSafe()
            val step = withContext(Dispatchers.IO) {
                engine.decideNextStep(goal, dm.widthPixels, dm.heightPixels, uiTree, shot, stepHistory, sessionHistory)
            }
            shot?.recycle()
            when (step.action) {
                "open_app" -> {
                    if (step.app.isNotBlank()) { if (!tapVisibleIconByName(step.app)) launchAppByName(step.app) }
                    stepHistory.add("open(${step.app})"); delay(1200)
                }
                "tap" -> { performCursorTap(step.x.toFloat(), step.y.toFloat()); stepHistory.add("tap(${step.x},${step.y})"); delay(850) }
                "type" -> { performCursorTap(step.x.toFloat(), step.y.toFloat()); delay(400); typeIntoFocusedField(step.text); stepHistory.add("type(${step.text})"); delay(900) }
                "drag" -> { performCursorDrag(step.x.toFloat(), step.y.toFloat(), step.x2.toFloat(), step.y2.toFloat(), 650L); stepHistory.add("drag"); delay(800) }
                "swipe" -> { performCursorDrag(step.x.toFloat(), step.y.toFloat(), step.x2.toFloat(), step.y2.toFloat(), 320L); stepHistory.add("swipe"); delay(750) }
                "back" -> { performGlobalAction(GLOBAL_ACTION_BACK); stepHistory.add("back"); delay(650) }
                "home" -> { performGlobalAction(GLOBAL_ACTION_HOME); stepHistory.add("home"); delay(650) }
                "wait" -> delay(900)
                else -> {
                    if (step.say.isNotBlank()) {
                        overlay.showCursorWithBubble(step.say, autoHideBubbleMs = 2600L)
                        speaker?.speak(step.say)
                    }
                    return
                }
            }
        }
    }

    private fun typeIntoFocusedField(text: String) {
        val root = rootInActiveWindow ?: return
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: findNode(root) { it.isEditable || (it.className?.toString()?.contains("EditText") == true) } ?: return
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            focused.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        }
    }

    private suspend fun performCursorTap(x: Float, y: Float) {
        val dm = resources.displayMetrics
        val sx = x.coerceIn(10f, dm.widthPixels - 10f); val sy = y.coerceIn(10f, dm.heightPixels - 10f)
        overlay.glideAndTap(sx, sy); delay(240)
        val stroke = GestureDescription.StrokeDescription(Path().apply { moveTo(sx, sy) }, 0L, 60L)
        dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }

    private suspend fun performCursorDrag(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long) {
        val dm = resources.displayMetrics
        val sx1 = x1.coerceIn(10f, dm.widthPixels - 10f); val sy1 = y1.coerceIn(10f, dm.heightPixels - 10f)
        val sx2 = x2.coerceIn(10f, dm.widthPixels - 10f); val sy2 = y2.coerceIn(10f, dm.heightPixels - 10f)
        overlay.glideDrag(sx1, sy1, sx2, sy2, durationMs); delay(220)
        val path = Path().apply { moveTo(sx1, sy1); lineTo(sx2, sy2) }
        dispatchGesture(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0L, durationMs)).build(), null, null)
    }

    private suspend fun captureScreenSafe(): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val deferred = CompletableDeferred<Bitmap?>()
        try {
            takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
                override fun onSuccess(screenshot: ScreenshotResult) {
                    try {
                        val bmp = Bitmap.wrapHardwareBuffer(screenshot.hardwareBuffer, screenshot.colorSpace)
                        val copy = bmp?.copy(Bitmap.Config.ARGB_8888, false)
                        screenshot.hardwareBuffer.close()
                        deferred.complete(copy)
                    } catch (_: Throwable) { deferred.complete(null) }
                }
                override fun onFailure(errorCode: Int) { deferred.complete(null) }
            })
        } catch (_: Throwable) { deferred.complete(null) }
        return withTimeoutOrNull(2500L) { deferred.await() }
    }

    private fun dumpUiTree(): String {
        val root = rootInActiveWindow ?: return "(empty)"
        val sb = StringBuilder(); var count = 0
        fun walk(node: AccessibilityNodeInfo?) {
            if (node == null || count >= 65) return
            val txt = node.text?.toString()?.trim() ?: ""
            val desc = node.contentDescription?.toString()?.trim() ?: ""
            val id = node.viewIdResourceName?.substringAfterLast("/") ?: ""
            if (txt.isNotEmpty() || desc.isNotEmpty() || node.isClickable || node.isEditable) {
                val r = Rect(); node.getBoundsInScreen(r)
                if (r.width() > 8 && r.height() > 8) {
                    val lower = "$txt $desc $id".lowercase()
                    val micTag = if (lower.contains("voice") || lower.contains("mic")) " [MIC-DO-NOT-TAP]" else ""
                    val label = txt.ifEmpty { desc.ifEmpty { id.ifEmpty { "btn" } } }.take(40)
                    sb.append("• $label$micTag @(${r.centerX()},${r.centerY()})\n"); count++
                }
            }
            for (i in 0 until node.childCount) walk(node.getChild(i))
        }
        walk(root); return sb.toString()
    }

    private fun findNode(root: AccessibilityNodeInfo, pred: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        if (pred(root)) return root
        for (i in 0 until root.childCount) {
            val child = root.getChild(i) ?: continue
            findNode(child, pred)?.let { return it }
        }
        return null
    }

    private fun launchAppByName(name: String): Boolean {
        return try {
            val pm = packageManager; val query = name.lowercase().trim()
            val apps = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN, null).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            val match = apps.firstOrNull {
                val label = it.loadLabel(pm).toString().lowercase()
                label == query || label.contains(query) || query.contains(label)
            } ?: return false
            val launch = pm.getLaunchIntentForPackage(match.activityInfo.packageName) ?: return false
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); startActivity(launch); true
        } catch (_: Throwable) { false }
    }
}
