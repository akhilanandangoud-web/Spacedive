package com.spacedive.mobile

import android.content.Context
import android.content.Intent
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.view.*
import android.widget.*
import java.util.Locale

class FloatingOverlayManager(
    private val service: SpaceDiveAccessibilityService,
    private val agent: VisionAgentEngine
) {
    private val wm = service.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var islandRoot: LinearLayout? = null
    private var islandBg: GradientDrawable? = null
    private var islandParams: WindowManager.LayoutParams? = null
    private var statusDot: View? = null
    private var statusDotBg: GradientDrawable? = null
    private var controlsRow: LinearLayout? = null
    private var statusText: TextView? = null
    private var miniStopBtn: TextView? = null
    private var promptInput: EditText? = null
    private var highlightView: HighlightOverlayView? = null
    private var safetyView: View? = null

    private var speechRecognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var isSpeaking = false
    private var isListening = false
    private var isPausedByMedia = false
    private var isExpanded = false
    private var isWorking = false
    private var directUntilMs = 0L

    @Volatile
    private var voiceGateRunning = false
    private var voiceGateThread: Thread? = null

    private val restartRunnable = Runnable { startHandsFreeCycle() }
    private val collapseRunnable = Runnable {
        if (!isExpanded && !isWorking && !isListening) {
            statusText?.visibility = View.GONE
            miniStopBtn?.visibility = View.GONE
            updateIslandWindow()
        }
    }

    private fun dp(v: Int): Int = (v * service.resources.displayMetrics.density).toInt()

    fun show() {
        mainHandler.post {
            if (islandRoot != null) {
                reloadSettings()
                return@post
            }
            initTts()

            val bg = GradientDrawable().apply {
                setColor(Color.parseColor("#F5000000"))
                cornerRadius = dp(24).toFloat()
                setStroke(dp(2), Color.parseColor("#EF4444"))
            }
            islandBg = bg

            val root = LinearLayout(service).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                background = bg
                setPadding(dp(4), dp(4), dp(4), dp(4))
            }

            val topRow = LinearLayout(service).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }

            val logoFrame = FrameLayout(service).apply {
                layoutParams = LinearLayout.LayoutParams(dp(34), dp(34))
            }
            val logoView = ImageView(service).apply {
                setImageResource(R.mipmap.ic_launcher_round)
                scaleType = ImageView.ScaleType.CENTER_CROP
                layoutParams = FrameLayout.LayoutParams(dp(34), dp(34))
                setOnClickListener { toggleExpanded() }
                setOnLongClickListener {
                    val next = !Prefs.isHandsFree(service)
                    Prefs.setHandsFree(service, next)
                    if (next) {
                        setStatus("Listening ON")
                        scheduleHandsFreeRestart(300L)
                    } else {
                        stopAllListening()
                        setStatus("Listening OFF")
                    }
                    updateLight()
                    true
                }
            }
            val dotBg = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#EF4444"))
                setStroke(dp(1), Color.BLACK)
            }
            statusDotBg = dotBg
            statusDot = View(service).apply {
                background = dotBg
                layoutParams = FrameLayout.LayoutParams(dp(9), dp(9), Gravity.BOTTOM or Gravity.END)
            }
            logoFrame.addView(logoView)
            logoFrame.addView(statusDot)

            controlsRow = LinearLayout(service).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                visibility = View.GONE
            }

            promptInput = EditText(service).apply {
                hint = "Ask SpaceDive..."
                textSize = 13f
                setTextColor(Color.WHITE)
                setHintTextColor(Color.parseColor("#9CA3AF"))
                setBackgroundColor(Color.TRANSPARENT)
                setSingleLine(true)
                setPadding(dp(8), dp(2), dp(6), dp(2))
                layoutParams = LinearLayout.LayoutParams(dp(145), LinearLayout.LayoutParams.WRAP_CONTENT)
            }

            val goBtn = miniBtn("▶", "#10B981") {
                val cmd = promptInput?.text?.toString()?.trim().orEmpty()
                if (cmd.isNotEmpty()) {
                    promptInput?.setText("")
                    collapse()
                    agent.submitUserPrompt(cmd)
                }
            }
            val micBtn = miniBtn("🎙", "#2563EB") {
                directUntilMs = System.currentTimeMillis() + 10000L
                collapse()
                stopVoiceGate()
                startSpeechRecognizer(forceDirect = true)
            }
            val stopBtn = miniBtn("■", "#DC2626") {
                agent.stopCurrentTask("Stopped")
                collapse()
            }

            controlsRow?.addView(promptInput)
            controlsRow?.addView(goBtn)
            controlsRow?.addView(micBtn)
            controlsRow?.addView(stopBtn)

            miniStopBtn = miniBtn("■", "#DC2626") {
                agent.stopCurrentTask("Stopped")
            }.apply { visibility = View.GONE }

            topRow.addView(logoFrame)
            topRow.addView(controlsRow)
            topRow.addView(miniStopBtn)

            statusText = TextView(service).apply {
                textSize = 11f
                setTextColor(Color.parseColor("#E5E7EB"))
                setPadding(dp(8), dp(2), dp(8), dp(2))
                maxLines = 1
                visibility = View.GONE
            }

            root.addView(topRow)
            root.addView(statusText)

            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                y = dp(6)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }

            islandParams = params
            islandRoot = root
            wm.addView(root, params)
            updateLight()

            if (Prefs.isHandsFree(service)) {
                scheduleHandsFreeRestart(400L)
            }
        }
    }

    fun hide() {
        mainHandler.removeCallbacksAndMessages(null)
        stopAllListening()
        tts?.stop()
        tts?.shutdown()
        tts = null
        islandRoot?.let { runCatching { wm.removeView(it) } }
        islandRoot = null
        highlightView?.let { runCatching { wm.removeView(it) } }
        highlightView = null
        safetyView?.let { runCatching { wm.removeView(it) } }
        safetyView = null
    }

    fun reloadSettings() {
        mainHandler.post {
            applyVoiceSettings()
            stopAllListening()
            if (Prefs.isHandsFree(service)) {
                scheduleHandsFreeRestart(300L)
            }
            updateLight()
        }
    }

    fun setWorking(active: Boolean) {
        mainHandler.post {
            isWorking = active
            if (active) {
                mainHandler.removeCallbacks(collapseRunnable)
                miniStopBtn?.visibility = if (isExpanded) View.GONE else View.VISIBLE
            } else {
                miniStopBtn?.visibility = View.GONE
                mainHandler.postDelayed(collapseRunnable, 1800L)
            }
            updateLight()
            updateIslandWindow()
        }
    }

    fun setStatus(text: String) {
        mainHandler.post {
            statusText?.text = text.take(44)
            statusText?.visibility = View.VISIBLE
            mainHandler.removeCallbacks(collapseRunnable)
            if (!isWorking && !isExpanded) {
                mainHandler.postDelayed(collapseRunnable, 2000L)
            }
            updateIslandWindow()
        }
    }

    fun speak(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        mainHandler.post {
            val engine = tts ?: return@post
            if (!ttsReady) return@post
            stopAllListening()
            isSpeaking = true
            updateLight()
            engine.speak(clean, TextToSpeech.QUEUE_FLUSH, null, "sd_${System.currentTimeMillis()}")
        }
    }

    private fun toggleExpanded() {
        if (isExpanded) collapse() else expand()
    }

    private fun expand() {
        isExpanded = true
        controlsRow?.visibility = View.VISIBLE
        miniStopBtn?.visibility = View.GONE
        statusText?.visibility = View.VISIBLE
        if (statusText?.text.isNullOrEmpty()) {
            statusText?.text = when {
                isPausedByMedia -> "Red: Paused (video playing)"
                isListening || voiceGateRunning -> "Green: Listening..."
                else -> "Red: Mic off (long-press logo)"
            }
        }
        updateIslandWindow()
    }

    private fun collapse() {
        isExpanded = false
        controlsRow?.visibility = View.GONE
        miniStopBtn?.visibility = if (isWorking) View.VISIBLE else View.GONE
        if (!isWorking) statusText?.visibility = View.GONE
        updateIslandWindow()
    }

    private fun updateIslandWindow() {
        val root = islandRoot ?: return
        val params = islandParams ?: return
        params.flags = if (isExpanded) {
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        } else {
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        }
        runCatching { wm.updateViewLayout(root, params) }
    }

    private fun updateLight() {
        val hex = when {
            isWorking -> "#38BDF8"
            isListening || voiceGateRunning -> "#22C55E"
            else -> "#EF4444"
        }
        val c = Color.parseColor(hex)
        islandBg?.setStroke(dp(2), c)
        statusDotBg?.setColor(c)
    }

    private fun initTts() {
        tts = TextToSpeech(service) { status ->
            if (status == TextToSpeech.SUCCESS) {
                ttsReady = true
                applyVoiceSettings()
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) { isSpeaking = true; mainHandler.post { updateLight() } }
                    override fun onDone(utteranceId: String?) {
                        isSpeaking = false
                        mainHandler.post {
                            updateLight()
                            if (Prefs.isHandsFree(service)) scheduleHandsFreeRestart(300L)
                        }
                    }
                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        isSpeaking = false
                        mainHandler.post {
                            updateLight()
                            if (Prefs.isHandsFree(service)) scheduleHandsFreeRestart(500L)
                        }
                    }
                })
            }
        }
    }

    private fun applyVoiceSettings() {
        val engine = tts ?: return
        if (!ttsReady) return
        engine.language = Locale.forLanguageTag(Prefs.getVoiceLang(service))
        val chosen = Prefs.getVoiceName(service)
        if (chosen.isNotEmpty()) {
            engine.voices?.firstOrNull { it.name == chosen }?.let { engine.voice = it }
        }
        when (Prefs.getVoicePreset(service)) {
            "Deep" -> { engine.setPitch(0.75f); engine.setSpeechRate(1.05f) }
            "Bright" -> { engine.setPitch(1.25f); engine.setSpeechRate(1.10f) }
            "Fast" -> { engine.setPitch(1.0f); engine.setSpeechRate(1.35f) }
            else -> { engine.setPitch(1.0f); engine.setSpeechRate(1.10f) }
        }
    }

    private fun isAudioBlocked(): Boolean {
        val am = service.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        if (am.mode == AudioManager.MODE_IN_CALL || am.mode == AudioManager.MODE_IN_COMMUNICATION) return true
        if (Prefs.isPauseOnMedia(service) && am.isMusicActive) return true
        return false
    }

    private fun scheduleHandsFreeRestart(delayMs: Long) {
        mainHandler.removeCallbacks(restartRunnable)
        if (Prefs.isHandsFree(service) && !isSpeaking) {
            mainHandler.postDelayed(restartRunnable, delayMs)
        }
    }

    private fun stopAllListening() {
        mainHandler.removeCallbacks(restartRunnable)
        stopVoiceGate()
        stopSpeechRecognizer()
        updateLight()
    }

    private fun stopVoiceGate() {
        voiceGateRunning = false
        voiceGateThread?.interrupt()
        voiceGateThread = null
    }

    private fun stopSpeechRecognizer() {
        isListening = false
        runCatching { speechRecognizer?.cancel() }
        runCatching { speechRecognizer?.destroy() }
        speechRecognizer = null
    }

    private fun startHandsFreeCycle() {
        if (isSpeaking || !Prefs.isHandsFree(service)) {
            updateLight()
            return
        }
        if (isAudioBlocked()) {
            isPausedByMedia = true
            stopVoiceGate()
            stopSpeechRecognizer()
            updateLight()
            scheduleHandsFreeRestart(1500L)
            return
        }
        isPausedByMedia = false
        val enrolled = if (Prefs.isVoiceMatchOnly(service)) Prefs.getVoicePrint(service) else null
        if (enrolled != null && System.currentTimeMillis() > directUntilMs) {
            startVoiceGate(enrolled)
        } else {
            startSpeechRecognizer(forceDirect = false)
        }
    }

    private fun startVoiceGate(enrolled: FloatArray) {
        stopSpeechRecognizer()
        if (voiceGateRunning) return
        voiceGateRunning = true
        updateLight()
        voiceGateThread = Thread {
            while (voiceGateRunning && !Thread.currentThread().isInterrupted) {
                if (isSpeaking || isWorking || isAudioBlocked()) {
                    isPausedByMedia = isAudioBlocked()
                    mainHandler.post { updateLight() }
                    try { Thread.sleep(1000L) } catch (_: InterruptedException) { break }
                    continue
                }
                isPausedByMedia = false
                val sample = VoicePrintMatcher.recordSample(650)
                if (!voiceGateRunning) break
                if (sample != null) {
                    val fp = VoicePrintMatcher.extractFingerprint(sample)
                    if (fp != null) {
                        val score = VoicePrintMatcher.similarity(enrolled, fp)
                        if (score >= 0.62f) {
                            voiceGateRunning = false
                            mainHandler.post {
                                directUntilMs = System.currentTimeMillis() + 10000L
                                setStatus("🎙 Listening...")
                                startSpeechRecognizer(forceDirect = true)
                            }
                            break
                        }
                    }
                }
            }
            voiceGateRunning = false
            mainHandler.post { updateLight() }
        }.apply { isDaemon = true; start() }
    }

    private fun startSpeechRecognizer(forceDirect: Boolean = false) {
        if (isSpeaking) return
        if (!forceDirect && (!Prefs.isHandsFree(service) || isAudioBlocked())) {
            isPausedByMedia = isAudioBlocked()
            updateLight()
            scheduleHandsFreeRestart(1500L)
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(service)) return

        stopSpeechRecognizer()
        val sr = SpeechRecognizer.createSpeechRecognizer(service)
        speechRecognizer = sr
        sr.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                isListening = true
                updateLight()
                if (forceDirect) setStatus("🎙 Listening...")
            }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() { isListening = false; updateLight() }
            override fun onError(error: Int) {
                isListening = false
                updateLight()
                val backoff = if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY || error == SpeechRecognizer.ERROR_AUDIO) 1800L else 600L
                if (Prefs.isHandsFree(service)) scheduleHandsFreeRestart(backoff)
            }
            override fun onPartialResults(partialResults: Bundle?) {
                val live = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim()
                if (!live.isNullOrEmpty()) {
                    setStatus("🎙 $live")
                }
            }
            override fun onResults(results: Bundle?) {
                isListening = false
                updateLight()
                val spoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim()
                if (!spoken.isNullOrEmpty()) {
                    handleSpokenPhrase(spoken, forceDirect)
                }
                if (Prefs.isHandsFree(service) && !isSpeaking) {
                    scheduleHandsFreeRestart(350L)
                }
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Prefs.getVoiceLang(service))
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 900L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 700L)
        }
        runCatching { sr.startListening(intent) }.onFailure {
            isListening = false
            updateLight()
            if (Prefs.isHandsFree(service)) scheduleHandsFreeRestart(1500L)
        }
    }

    private fun handleSpokenPhrase(spoken: String, forceDirect: Boolean) {
        val now = System.currentTimeMillis()
        val lower = spoken.lowercase()
        if (lower == "stop" || lower == "cancel" || lower == "spacedive stop" || lower == "space dive stop") {
            agent.stopCurrentTask("Stopped")
            speak("Stopped")
            return
        }

        if (forceDirect || now <= directUntilMs) {
            directUntilMs = 0L
            setStatus("⚡ $spoken")
            agent.submitUserPrompt(spoken)
            return
        }

        val wake = Prefs.getWakeWord(service).trim().lowercase()
        val aliases = listOf(
            wake, "spacedive", "space dive", "space drive", "space type",
            "space live", "hey space", "hi space", "ok space", "స్పేస్ డైవ్"
        ).filter { it.length >= 4 }

        for (a in aliases) {
            if (lower.contains(a)) {
                val idx = lower.indexOf(a) + a.length
                val cmd = spoken.substring(idx).trim(' ', ',', '.', '!', '?')
                if (cmd.isNotEmpty()) {
                    setStatus("⚡ $cmd")
                    agent.submitUserPrompt(cmd)
                } else {
                    directUntilMs = now + 10000L
                    setStatus("🎙 Yes?")
                    speak("Yes?")
                }
                return
            }
        }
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
            }, 650)
        }
    }

    fun showSafetyDialog(reason: String, detail: String, onResult: (Boolean, String?) -> Unit) {
        mainHandler.post {
            safetyView?.let { runCatching { wm.removeView(it) } }
            speak("Confirm: $detail")
            val box = LinearLayout(service).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(20), dp(18), dp(20), dp(18))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#F5111827"))
                    cornerRadius = dp(20).toFloat()
                    setStroke(dp(2), Color.parseColor("#F59E0B"))
                }
            }
            box.addView(TextView(service).apply {
                text = "Confirm Action"
                textSize = 16f
                setTextColor(Color.parseColor("#FBBF24"))
            })
            box.addView(TextView(service).apply {
                text = "$reason\n\n$detail"
                textSize = 14f
                setTextColor(Color.WHITE)
                setPadding(0, dp(8), 0, dp(14))
            })
            val btnRow = LinearLayout(service).apply { orientation = LinearLayout.HORIZONTAL }
            btnRow.addView(miniBtn("Allow", "#10B981") {
                runCatching { wm.removeView(box) }
                safetyView = null
                onResult(true, null)
            })
            btnRow.addView(miniBtn("Cancel", "#DC2626") {
                runCatching { wm.removeView(box) }
                safetyView = null
                onResult(false, null)
            })
            box.addView(btnRow)

            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT
            ).apply { gravity = Gravity.CENTER }

            wm.addView(box, params)
            safetyView = box
        }
    }

    private fun miniBtn(label: String, bgHex: String, onClick: () -> Unit) = TextView(service).apply {
        text = label
        textSize = 12f
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        setPadding(dp(9), dp(5), dp(9), dp(5))
        background = GradientDrawable().apply {
            setColor(Color.parseColor(bgHex))
            cornerRadius = dp(16).toFloat()
        }
        val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lp.setMargins(dp(3), 0, dp(3), 0)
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
            color = Color.parseColor("#38BDF8")
            style = Paint.Style.STROKE
            strokeWidth = 7f
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#3338BDF8")
            style = Paint.Style.FILL
        }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 32f
            setShadowLayer(6f, 0f, 2f, Color.BLACK)
        }
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            canvas.drawCircle(cx, cy, 38f, fillPaint)
            canvas.drawCircle(cx, cy, 38f, ringPaint)
            if (label.isNotEmpty()) {
                canvas.drawText(label, (cx - 100f).coerceAtLeast(24f), (cy - 54f).coerceAtLeast(70f), textPaint)
            }
        }
    }
}
