package com.spacedive.mobile

import android.content.Context
import android.content.Intent
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.*
import android.widget.*

/**
 * Draws the SpaceDive-style floating pill bar at the top of any Android app,
 * plus live tap-circle highlights, big on-screen text callouts, and safety dialogs.
 */
class FloatingOverlayManager(
    private val service: SpaceDiveAccessibilityService,
    private val agent: VisionAgentEngine
) {
    private val wm = service.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var barView: View? = null
    private var statusText: TextView? = null
    private var promptInput: EditText? = null
    private var guideBtn: TextView? = null
    private var micBtn: TextView? = null
    private var highlightView: HighlightOverlayView? = null
    private var safetyView: View? = null
    private var speechRecognizer: SpeechRecognizer? = null

    fun show() {
        if (barView != null) return
        val container = LinearLayout(service).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 18, 24, 18)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#EE111827"))
                cornerRadius = 40f
                setStroke(2, Color.parseColor("#3B82F6"))
            }
        }

        // Top row: Mic | Prompt Input | Send | Guide | Stop
        val row = LinearLayout(service).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        micBtn = pillButton("🎙", "#2563EB") { startVoiceInput() }
        promptInput = EditText(service).apply {
            hint = "Tell SpaceDive..."
            textSize = 14f
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#9CA3AF"))
            setBackgroundColor(Color.TRANSPARENT)
            setSingleLine(true)
            setPadding(16, 8, 16, 8)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val goBtn = pillButton("▶", "#10B981") {
            val cmd = promptInput?.text?.toString()?.trim().orEmpty()
            if (cmd.isNotEmpty()) {
                promptInput?.setText("")
                agent.submitUserPrompt(cmd)
            }
        }
        guideBtn = pillButton(if (Prefs.isGuideMode(service)) "👁" else "⚡", "#374151") {
            val next = !Prefs.isGuideMode(service)
            Prefs.setGuideMode(service, next)
            guideBtn?.text = if (next) "👁" else "⚡"
            setStatus(if (next) "Guide Mode ON (highlights only)" else "Action Mode ON")
        }
        val stopBtn = pillButton("■", "#DC2626") {
            agent.stopCurrentTask("Stopped by user")
        }

        row.addView(micBtn)
        row.addView(promptInput)
        row.addView(goBtn)
        row.addView(guideBtn)
        row.addView(stopBtn)

        statusText = TextView(service).apply {
            text = "SpaceDive ready — tap 🎙 or type"
            textSize = 12f
            setTextColor(Color.parseColor("#D1D5DB"))
            setPadding(8, 8, 8, 0)
        }

        container.addView(row)
        container.addView(statusText)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = 90
        }

        // Allow dragging vertically by statusText
        var startY = 0
        var touchY = 0f
        statusText?.setOnTouchListener { _, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> { startY = params.y; touchY = ev.rawY; true }
                MotionEvent.ACTION_MOVE -> {
                    params.y = (startY + (ev.rawY - touchY)).toInt().coerceAtLeast(40)
                    wm.updateViewLayout(container, params)
                    true
                }
                else -> false
            }
        }

        wm.addView(container, params)
        barView = container
    }

    fun hide() {
        barView?.let { runCatching { wm.removeView(it) } }
        barView = null
        highlightView?.let { runCatching { wm.removeView(it) } }
        highlightView = null
        safetyView?.let { runCatching { wm.removeView(it) } }
        safetyView = null
        speechRecognizer?.destroy()
        speechRecognizer = null
    }

    fun setStatus(text: String) {
        mainHandler.post { statusText?.text = text }
    }

    fun showHighlightCircle(xPx: Float, yPx: Float, label: String = "") {
        mainHandler.post {
            highlightView?.let { runCatching { wm.removeView(it) } }
            val hv = HighlightOverlayView(service, xPx, yPx, label)
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                PixelFormat.TRANSLUCENT
            )
            wm.addView(hv, params)
            highlightView = hv
            mainHandler.postDelayed({
                if (highlightView == hv) {
                    runCatching { wm.removeView(hv) }
                    highlightView = null
                }
            }, 1200)
        }
    }

    fun showSafetyDialog(reason: String, detail: String, onResult: (Boolean, String?) -> Unit) {
        mainHandler.post {
            safetyView?.let { runCatching { wm.removeView(it) } }
            val box = LinearLayout(service).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(40, 36, 40, 36)
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#F5111827"))
                    cornerRadius = 36f
                    setStroke(3, Color.parseColor("#F59E0B"))
                }
            }
            box.addView(TextView(service).apply {
                text = "Confirm Sensitive Action"
                textSize = 18f
                setTextColor(Color.parseColor("#FBBF24"))
            })
            box.addView(TextView(service).apply {
                text = "$reason\n\n$detail"
                textSize = 14f
                setTextColor(Color.WHITE)
                setPadding(0, 16, 0, 24)
            })
            val btnRow = LinearLayout(service).apply { orientation = LinearLayout.HORIZONTAL }
            val allow = pillButton("Allow", "#10B981") {
                runCatching { wm.removeView(box) }
                safetyView = null
                onResult(true, null)
            }
            val cancel = pillButton("Cancel", "#DC2626") {
                runCatching { wm.removeView(box) }
                safetyView = null
                onResult(false, null)
            }
            btnRow.addView(allow)
            btnRow.addView(cancel)
            box.addView(btnRow)

            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT
            ).apply { gravity = Gravity.CENTER }

            wm.addView(box, params)
            safetyView = box
        }
    }

    private fun startVoiceInput() {
        mainHandler.post {
            if (!SpeechRecognizer.isRecognitionAvailable(service)) {
                setStatus("Speech recognizer unavailable — type instead")
                return@post
            }
            speechRecognizer?.destroy()
            val sr = SpeechRecognizer.createSpeechRecognizer(service)
            speechRecognizer = sr
            sr.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) { setStatus("Listening (${Prefs.getVoiceLang(service)})...") }
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() { setStatus("Processing voice...") }
                override fun onError(error: Int) { setStatus("Voice error ($error) — tap 🎙 to retry") }
                override fun onResults(results: Bundle?) {
                    val spoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim()
                    if (!spoken.isNullOrEmpty()) {
                        setStatus("Heard: $spoken")
                        agent.submitUserPrompt(spoken)
                    }
                }
                override fun onPartialResults(partialResults: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, Prefs.getVoiceLang(service))
            }
            sr.startListening(intent)
        }
    }

    private fun pillButton(label: String, bgHex: String, onClick: () -> Unit) = TextView(service).apply {
        text = label
        textSize = 15f
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        setPadding(24, 14, 24, 14)
        background = GradientDrawable().apply {
            setColor(Color.parseColor(bgHex))
            cornerRadius = 28f
        }
        val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lp.setMargins(6, 0, 6, 0)
        layoutParams = lp
        setOnClickListener { onClick() }
    }

    private class HighlightOverlayView(
        ctx: Context,
        private val cx: Float,
        private val cy: Float,
        private val label: String
    ) : View(ctx) {
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#3B82F6")
            style = Paint.Style.STROKE
            strokeWidth = 8f
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#443B82F6")
            style = Paint.Style.FILL
        }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 36f
            setShadowLayer(8f, 0f, 2f, Color.BLACK)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            canvas.drawCircle(cx, cy, 42f, fillPaint)
            canvas.drawCircle(cx, cy, 42f, ringPaint)
            if (label.isNotEmpty()) {
                canvas.drawText(label, (cx - 120f).coerceAtLeast(32f), (cy - 60f).coerceAtLeast(80f), textPaint)
            }
        }
    }
}
