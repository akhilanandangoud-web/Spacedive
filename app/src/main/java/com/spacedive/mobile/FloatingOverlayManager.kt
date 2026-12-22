package com.spacedive.mobile

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.concurrent.thread
import kotlin.math.abs

class FloatingOverlayManager(
    private val context: Context,
    private val onRunCommand: (String) -> Unit,
    private val onStopCommand: () -> Unit
) {
    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var rootView: LinearLayout? = null
    private var rootParams: WindowManager.LayoutParams? = null
    private var collapsedWrap: FrameLayout? = null
    private var expandedRow: LinearLayout? = null
    private var liveCaptionPill: TextView? = null
    private var statusText: TextView? = null
    private var commandInput: EditText? = null
    private var logoBadge: FrameLayout? = null
    private var expandedLogoBadge: FrameLayout? = null
    private var miniDot: View? = null
    private var expandedDot: View? = null

    private var pulseAnim: ObjectAnimator? = null
    private var isExpanded = false
    @Volatile private var isWorking = false
    @Volatile private var isListening = false
    @Volatile private var singleShotListen = false
    @Volatile private var groqLoopRunning = false
    private var groqLoopThread: Thread? = null
    private var speechRecognizer: SpeechRecognizer? = null
    private var lastHeardPartial = ""

    private val COLOR_GREEN = Color.parseColor("#00FF9D")
    private val COLOR_CYAN = Color.parseColor("#00D8FF")
    private val COLOR_RED = Color.parseColor("#FF3B5C")
    private val COLOR_BG = Color.parseColor("#F006080D")

    private val hideCaptionRunnable = Runnable {
        try { liveCaptionPill?.visibility = View.GONE } catch (_: Throwable) {}
    }

    private val watchdogRunnable = object : Runnable {
        override fun run() {
            try {
                if (rootView != null) {
                    val handsFree = Prefs.isHandsFreeEnabled(context)
                    if (handsFree && !isWorking && !singleShotListen) {
                        if (isMediaOrCallBlocking()) {
                            setIndicatorState(State.PAUSED)
                        } else if (!isListening && !groqLoopRunning) {
                            scheduleHandsFreeRestart(150L)
                        }
                    } else if (!handsFree && !isWorking && !singleShotListen) {
                        setIndicatorState(State.PAUSED)
                    }
                    mainHandler.postDelayed(this, 2500L)
                }
            } catch (_: Throwable) {}
        }
    }

    private enum class State { LISTENING, WORKING, PAUSED }

    private fun dp(v: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), context.resources.displayMetrics
    ).toInt()

    private fun hasGroqKey(): Boolean {
        val k = Prefs.getGroqApiKey(context)
        if (k.isNotBlank()) return true
        return Prefs.getApiKey(context).startsWith("gsk_")
    }

    private fun useGroqVoice(): Boolean = Prefs.isGroqVoiceEnabled(context) && hasGroqKey()

    private fun isMediaOrCallBlocking(): Boolean {
        return try {
            val mode = audioManager.mode
            if (mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION || mode == AudioManager.MODE_RINGTONE) {
                true
            } else {
                Prefs.isIgnoreMediaAudio(context) && audioManager.isMusicActive
            }
        } catch (_: Throwable) { false }
    }

    fun show() {
        if (rootView != null) return
        if (!Settings.canDrawOverlays(context)) return

        try {
            val container = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
            }

            val badgeSize = dp(42)
            val collapsed = FrameLayout(context).apply {
                layoutParams = LinearLayout.LayoutParams(badgeSize, badgeSize)
                background = circleDrawable(COLOR_BG, COLOR_RED, dp(2))
                elevation = dp(10).toFloat()
            }
            val miniLogo = ImageView(context).apply {
                setImageResource(R.drawable.ic_launcher_foreground)
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                setPadding(dp(4), dp(4), dp(4), dp(4))
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
                )
            }
            val dot = View(context).apply {
                background = circleDrawable(COLOR_RED, Color.BLACK, dp(1))
                layoutParams = FrameLayout.LayoutParams(dp(11), dp(11), Gravity.BOTTOM or Gravity.END).apply {
                    setMargins(0, 0, dp(2), dp(2))
                }
            }
            collapsed.addView(miniLogo)
            collapsed.addView(dot)
            logoBadge = collapsed
            miniDot = dot
            collapsedWrap = collapsed

            val caption = TextView(context).apply {
                setTextColor(Color.parseColor("#E6FFF6"))
                textSize = 11.5f
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setPadding(dp(12), dp(5), dp(12), dp(5))
                background = pillDrawable(Color.parseColor("#EE081018"), COLOR_GREEN, dp(1), dp(14))
                visibility = View.GONE
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(4) }
            }
            liveCaptionPill = caption

            val expanded = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = pillDrawable(COLOR_BG, COLOR_CYAN, dp(2), dp(26))
                setPadding(dp(10), dp(8), dp(10), dp(8))
                elevation = dp(12).toFloat()
                visibility = View.GONE
                layoutParams = LinearLayout.LayoutParams(dp(328), LinearLayout.LayoutParams.WRAP_CONTENT)
            }

            val topRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }

            val expBadge = FrameLayout(context).apply {
                layoutParams = LinearLayout.LayoutParams(dp(34), dp(34))
                background = circleDrawable(Color.BLACK, COLOR_RED, dp(2))
                setOnClickListener { setExpanded(false) }
                setOnLongClickListener { toggleHandsFree(); true }
            }
            val expLogo = ImageView(context).apply {
                setImageResource(R.drawable.ic_launcher_foreground)
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                setPadding(dp(3), dp(3), dp(3), dp(3))
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
                )
            }
            val expDot = View(context).apply {
                background = circleDrawable(COLOR_RED, Color.BLACK, dp(1))
                layoutParams = FrameLayout.LayoutParams(dp(9), dp(9), Gravity.BOTTOM or Gravity.END).apply {
                    setMargins(0, 0, dp(1), dp(1))
                }
            }
            expBadge.addView(expLogo)
            expBadge.addView(expDot)
            expandedLogoBadge = expBadge
            expandedDot = expDot

            val input = EditText(context).apply {
                hint = "Ask SpaceDive..."
                setHintTextColor(Color.parseColor("#7A8FA6"))
                setTextColor(Color.WHITE)
                textSize = 13.5f
                setBackgroundColor(Color.TRANSPARENT)
                setSingleLine(true)
                setPadding(dp(10), dp(4), dp(8), dp(4))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            commandInput = input

            val runBtn = actionCircle("▶", Color.parseColor("#00C875")) {
                val cmd = input.text.toString().trim()
                if (cmd.isNotEmpty()) {
                    input.setText("")
                    setExpanded(false)
                    onRunCommand(cmd)
                }
            }
            val mBtn = actionCircle("🎙", Color.parseColor("#0095FF")) {
                startSingleShotListening()
            }
            val stopBtn = actionCircle("■", Color.parseColor("#E53935")) {
                onStopCommand()
                setWorking(false)
                showLiveCaption("Stopped", COLOR_RED, 1600L)
            }

            topRow.addView(expBadge)
            topRow.addView(input)
            topRow.addView(runBtn)
            topRow.addView(mBtn)
            topRow.addView(stopBtn)

            val st = TextView(context).apply {
                text = if (useGroqVoice()) "SpaceDive v3.2 • Groq Ready" else "SpaceDive v3.2 Ready"
                setTextColor(Color.parseColor("#A5C4D4"))
                textSize = 11.5f
                maxLines = 3
                ellipsize = TextUtils.TruncateAt.END
                setPadding(dp(8), dp(4), dp(8), dp(0))
            }
            statusText = st

            expanded.addView(topRow)
            expanded.addView(st)
            expandedRow = expanded

            container.addView(collapsed)
            container.addView(expanded)
            container.addView(caption)

            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                x = 0
                y = dp(8)
            }

            attachDragAndTap(collapsed, params)
            rootView = container
            rootParams = params
            wm.addView(container, params)

            startPulseAnimation()
            if (Prefs.isHandsFreeEnabled(context)) {
                scheduleHandsFreeRestart(300L)
            } else {
                setIndicatorState(State.PAUSED)
            }
            mainHandler.postDelayed(watchdogRunnable, 2500L)
        } catch (_: Throwable) {
            rootView = null
        }
    }

    private fun actionCircle(label: String, bg: Int, onClick: () -> Unit): TextView =
        TextView(context).apply {
            text = label
            setTextColor(Color.WHITE)
            textSize = 13f
            gravity = Gravity.CENTER
            background = circleDrawable(bg, Color.TRANSPARENT, 0)
            layoutParams = LinearLayout.LayoutParams(dp(32), dp(32)).apply { leftMargin = dp(5) }
            setOnClickListener { try { onClick() } catch (_: Throwable) {} }
        }

    private fun circleDrawable(fill: Int, stroke: Int, strokePx: Int): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(fill)
            if (strokePx > 0) setStroke(strokePx, stroke)
        }

    private fun pillDrawable(fill: Int, stroke: Int, strokePx: Int, radiusPx: Int): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx.toFloat()
            setColor(fill)
            if (strokePx > 0) setStroke(strokePx, stroke)
        }

    private fun startPulseAnimation() {
        try {
            pulseAnim?.cancel()
            val dot = miniDot ?: return
            pulseAnim = ObjectAnimator.ofFloat(dot, View.ALPHA, 1f, 0.35f, 1f).apply {
                duration = 1100L
                repeatCount = ValueAnimator.INFINITE
                interpolator = AccelerateDecelerateInterpolator()
                start()
            }
        } catch (_: Throwable) {}
    }

    private fun setIndicatorState(state: State) {
        val color = when (state) {
            State.LISTENING -> COLOR_GREEN
            State.WORKING -> COLOR_CYAN
            State.PAUSED -> COLOR_RED
        }
        mainHandler.post {
            try {
                logoBadge?.background = circleDrawable(COLOR_BG, color, dp(2))
                expandedLogoBadge?.background = circleDrawable(Color.BLACK, color, dp(2))
                expandedRow?.background = pillDrawable(COLOR_BG, color, dp(2), dp(26))
                miniDot?.background = circleDrawable(color, Color.BLACK, dp(1))
                expandedDot?.background = circleDrawable(color, Color.BLACK, dp(1))
                pulseAnim?.duration = when (state) {
                    State.WORKING -> 500L
                    State.LISTENING -> 1100L
                    State.PAUSED -> 2200L
                }
            } catch (_: Throwable) {}
        }
    }

    private fun attachDragAndTap(target: View, params: WindowManager.LayoutParams) {
        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0
        var moved = false; var longPressed = false
        val lpRunnable = Runnable { longPressed = true; toggleHandsFree() }
        target.setOnTouchListener { _, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.rawX; downY = ev.rawY
                    startX = params.x; startY = params.y
                    moved = false; longPressed = false
                    mainHandler.postDelayed(lpRunnable, 550L)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (ev.rawX - downX).toInt(); val dy = (ev.rawY - downY).toInt()
                    if (abs(dx) > dp(6) || abs(dy) > dp(6)) {
                        moved = true
                        mainHandler.removeCallbacks(lpRunnable)
                        params.x = startX + dx
                        params.y = (startY + dy).coerceAtLeast(0)
                        try { wm.updateViewLayout(rootView, params) } catch (_: Throwable) {}
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    mainHandler.removeCallbacks(lpRunnable)
                    if (!moved && !longPressed) setExpanded(!isExpanded)
                    true
                }
                else -> false
            }
        }
    }

    fun setExpanded(expand: Boolean) {
        isExpanded = expand
        mainHandler.post {
            try {
                collapsedWrap?.visibility = if (expand) View.GONE else View.VISIBLE
                expandedRow?.visibility = if (expand) View.VISIBLE else View.GONE
                val p = rootParams ?: return@post
                p.flags = if (expand) {
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                } else {
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                }
                wm.updateViewLayout(rootView, p)
            } catch (_: Throwable) {}
        }
    }

    private fun toggleHandsFree() {
        val next = !Prefs.isHandsFreeEnabled(context)
        Prefs.setHandsFreeEnabled(context, next)
        if (next) {
            showLiveCaption("Hands-Free ON", COLOR_GREEN, 1600L)
            scheduleHandsFreeRestart(200L)
        } else {
            stopAllListening()
            setIndicatorState(State.PAUSED)
            showLiveCaption("Hands-Free OFF", COLOR_RED, 1600L)
        }
    }

    fun refreshHandsFreeState() {
        stopAllListening()
        if (Prefs.isHandsFreeEnabled(context) && !isWorking) {
            scheduleHandsFreeRestart(200L)
        } else if (!Prefs.isHandsFreeEnabled(context)) {
            setIndicatorState(State.PAUSED)
        }
    }

    fun setWorking(working: Boolean) {
        isWorking = working
        if (working) {
            stopAllListening()
            setIndicatorState(State.WORKING)
        } else {
            if (Prefs.isHandsFreeEnabled(context)) scheduleHandsFreeRestart(350L)
            else setIndicatorState(State.PAUSED)
        }
    }

    fun updateStatus(text: String) {
        mainHandler.post {
            try {
                statusText?.text = text
                if (!isExpanded && text.isNotBlank()) {
                    val col = when {
                        text.startsWith("Error", true) || text.contains("timeout", true) || text.contains("busy", true) -> COLOR_RED
                        isWorking -> COLOR_CYAN
                        else -> COLOR_GREEN
                    }
                    showLiveCaption(text, col, 3200L)
                }
            } catch (_: Throwable) {}
        }
    }

    private fun showLiveCaption(text: String, borderColor: Int, hideAfterMs: Long) {
        mainHandler.post {
            try {
                val pill = liveCaptionPill ?: return@post
                pill.text = text
                pill.background = pillDrawable(Color.parseColor("#EE081018"), borderColor, dp(1), dp(14))
                pill.visibility = View.VISIBLE
                mainHandler.removeCallbacks(hideCaptionRunnable)
                if (hideAfterMs > 0) mainHandler.postDelayed(hideCaptionRunnable, hideAfterMs)
            } catch (_: Throwable) {}
        }
    }

    fun setBarHiddenForCapture(hidden: Boolean) {
        mainHandler.post { try { rootView?.visibility = if (hidden) View.INVISIBLE else View.VISIBLE } catch (_: Throwable) {} }
    }

    fun startSingleShotListening() {
        singleShotListen = true
        stopAllListening()
        if (useGroqVoice()) {
            startGroqSingleShot()
        } else {
            mainHandler.post { beginAndroidRecognizer(singleShot = true) }
        }
    }

    private fun stopAllListening() {
        groqLoopRunning = false
        try { groqLoopThread?.interrupt() } catch (_: Throwable) {}
        groqLoopThread = null
        stopAndroidSpeechInternal()
    }

    private fun scheduleHandsFreeRestart(delayMs: Long) {
        mainHandler.postDelayed({
            try {
                if (rootView == null || isWorking || singleShotListen) return@postDelayed
                if (!Prefs.isHandsFreeEnabled(context) || isMediaOrCallBlocking()) {
                    setIndicatorState(State.PAUSED)
                    return@postDelayed
                }
                if (useGroqVoice()) startGroqHandsFreeLoop()
                else beginAndroidRecognizer(singleShot = false)
            } catch (_: Throwable) {}
        }, delayMs)
    }

    private fun startGroqSingleShot() {
        setIndicatorState(State.LISTENING)
        showLiveCaption("🎙 Speak now (Groq)...", COLOR_GREEN, 0L)
        thread(start = true, name = "GroqSingleShot") {
            try {
                val pcm = GroqVoiceEngine.recordUtterance(
                    shouldStop = { isWorking || rootView == null },
                    isBlocked = { false },
                    maxWaitForSpeechMs = 6000L,
                    maxUtteranceMs = 6500L,
                    onHearingSpeech = { showLiveCaption("🎙 Hearing you...", COLOR_GREEN, 0L) }
                )
                singleShotListen = false
                if (pcm == null) {
                    showLiveCaption("No speech heard", COLOR_RED, 1400L)
                    if (Prefs.isHandsFreeEnabled(context) && !isWorking) scheduleHandsFreeRestart(300L)
                    else setIndicatorState(State.PAUSED)
                    return@thread
                }
                showLiveCaption("⚡ Transcribing...", COLOR_CYAN, 0L)
                val (text, err) = GroqVoiceEngine.transcribeWithGroq(context, pcm)
                if (!err.isNullOrBlank() || text.isNullOrBlank()) {
                    showLiveCaption(err ?: "Didn't catch that", COLOR_RED, 2000L)
                    if (Prefs.isHandsFreeEnabled(context) && !isWorking) scheduleHandsFreeRestart(300L)
                    else setIndicatorState(State.PAUSED)
                    return@thread
                }
                mainHandler.post {
                    try {
                        if (isExpanded) commandInput?.setText(text)
                        handleRecognizedText(text, singleShot = true)
                    } catch (_: Throwable) {}
                }
            } catch (_: Throwable) {
                singleShotListen = false
            }
        }
    }

    private fun startGroqHandsFreeLoop() {
        if (groqLoopRunning || isWorking || singleShotListen) return
        groqLoopRunning = true
        setIndicatorState(State.LISTENING)
        groqLoopThread = thread(start = true, name = "GroqHandsFreeLoop") {
            try {
                while (groqLoopRunning && !isWorking && !singleShotListen && Prefs.isHandsFreeEnabled(context)) {
                    try {
                        if (isMediaOrCallBlocking()) {
                            setIndicatorState(State.PAUSED)
                            Thread.sleep(600L)
                            continue
                        }
                        setIndicatorState(State.LISTENING)
                        val pcm = GroqVoiceEngine.recordUtterance(
                            shouldStop = { !groqLoopRunning || isWorking || singleShotListen || rootView == null },
                            isBlocked = { isMediaOrCallBlocking() },
                            maxWaitForSpeechMs = 8000L,
                            maxUtteranceMs = 5500L,
                            onHearingSpeech = { showLiveCaption("🎙 Listening...", COLOR_GREEN, 2000L) },
                            onMicMuted = { showLiveCaption("Open SpaceDive & tap Save & Launch", COLOR_RED, 3500L) }
                        ) ?: continue

                        if (!VoicePrintMatcher.matchesEnrolledPcm(context, pcm)) {
                            showLiveCaption("Ignored other voice", COLOR_RED, 1100L)
                            continue
                        }

                        showLiveCaption("⚡ Groq Whisper...", COLOR_CYAN, 2000L)
                        val (text, err) = GroqVoiceEngine.transcribeWithGroq(context, pcm)
                        if (!err.isNullOrBlank()) {
                            showLiveCaption(err, COLOR_RED, 2000L)
                            Thread.sleep(800L)
                            continue
                        }
                        val clean = text?.trim().orEmpty()
                        if (clean.isNotEmpty()) {
                            showLiveCaption("🎙 $clean", COLOR_GREEN, 2200L)
                            val cmd = extractWakeCommand(clean)
                            if (cmd != null) {
                                groqLoopRunning = false
                                mainHandler.post {
                                    try {
                                        if (cmd.isBlank()) {
                                            showLiveCaption("Yes? Speak command...", COLOR_GREEN, 2000L)
                                            startSingleShotListening()
                                        } else {
                                            showLiveCaption("⚡ $cmd", COLOR_CYAN, 2000L)
                                            onRunCommand(cmd)
                                        }
                                    } catch (_: Throwable) {}
                                }
                                return@thread
                            }
                        }
                    } catch (_: InterruptedException) {
                        break
                    } catch (_: Throwable) {
                        try { Thread.sleep(500L) } catch (_: Throwable) { break }
                    }
                }
            } finally {
                groqLoopRunning = false
            }
        }
    }

    private fun stopAndroidSpeechInternal() {
        isListening = false
        mainHandler.post {
            try {
                speechRecognizer?.stopListening()
                speechRecognizer?.cancel()
                speechRecognizer?.destroy()
            } catch (_: Throwable) {}
            speechRecognizer = null
        }
    }

    private fun beginAndroidRecognizer(singleShot: Boolean) {
        if (rootView == null || isWorking) return
        if (!singleShot && isMediaOrCallBlocking()) {
            setIndicatorState(State.PAUSED)
            return
        }
        try { speechRecognizer?.destroy() } catch (_: Throwable) {}
        try {
            val sr = SpeechRecognizer.createSpeechRecognizer(context)
            speechRecognizer = sr
            isListening = true
            lastHeardPartial = ""
            setIndicatorState(State.LISTENING)

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, Prefs.getVoiceLang(context))
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            }

            sr.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    setIndicatorState(State.LISTENING)
                    if (singleShot) showLiveCaption("Listening...", COLOR_GREEN, 0L)
                }
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}

                override fun onPartialResults(partialResults: Bundle?) {
                    val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()?.trim() ?: return
                    if (partial.isNotEmpty()) {
                        lastHeardPartial = partial
                        showLiveCaption("🎙 $partial", COLOR_GREEN, 2500L)
                        if (isExpanded) commandInput?.setText(partial)
                    }
                }

                override fun onResults(results: Bundle?) {
                    isListening = false
                    val spoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()?.trim().orEmpty().ifBlank { lastHeardPartial }
                    val wasSingle = singleShot
                    singleShotListen = false
                    handleRecognizedText(spoken, wasSingle)
                }

                override fun onError(error: Int) {
                    isListening = false
                    val wasSingle = singleShot
                    singleShotListen = false
                    if (lastHeardPartial.length >= 3 && (error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT || error == SpeechRecognizer.ERROR_NO_MATCH)) {
                        handleRecognizedText(lastHeardPartial, wasSingle)
                        return
                    }
                    if (wasSingle) updateStatus("Speech err: $error")
                    if (Prefs.isHandsFreeEnabled(context) && !isWorking) scheduleHandsFreeRestart(500L)
                    else setIndicatorState(State.PAUSED)
                }

                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
            sr.startListening(intent)
        } catch (_: Throwable) {
            isListening = false
            setIndicatorState(State.PAUSED)
        }
    }

    private fun handleRecognizedText(raw: String, singleShot: Boolean) {
        val text = raw.trim()
        if (text.isBlank()) {
            if (Prefs.isHandsFreeEnabled(context) && !isWorking) scheduleHandsFreeRestart(350L)
            return
        }
        if (singleShot) {
            showLiveCaption("⚡ $text", COLOR_CYAN, 2000L)
            setExpanded(false)
            onRunCommand(text)
            return
        }
        val cmd = extractWakeCommand(text)
        if (cmd != null) {
            if (cmd.isBlank()) {
                showLiveCaption("Yes? Speak command...", COLOR_GREEN, 2000L)
                startSingleShotListening()
            } else {
                showLiveCaption("⚡ $cmd", COLOR_CYAN, 2000L)
                onRunCommand(cmd)
            }
        } else if (Prefs.isHandsFreeEnabled(context) && !isWorking) {
            scheduleHandsFreeRestart(250L)
        }
    }

    private fun extractWakeCommand(spoken: String): String? {
        val base = spoken.trim()
        val lower = base.lowercase()
        val custom = Prefs.getWakeWord(context).lowercase().trim()
        val aliases = listOfNotNull(
            custom.ifBlank { null },
            "spacedive", "space dive", "hey spacedive", "hey space dive",
            "ok spacedive", "okay spacedive", "skydive", "sky dive",
            "space drive", "space time", "space die", "spice dive"
        )
        for (alias in aliases) {
            val idx = lower.indexOf(alias)
            if (idx >= 0) {
                val startPos = (idx + alias.length).coerceAtMost(lower.length)
                return lower.substring(startPos)
                    .trimStart(' ', ',', '.', ':', '-', '?', '!')
                    .trim()
            }
        }
        if (Prefs.isVoiceMatchEnabled(context) && VoicePrintMatcher.hasEnrollment(context)) {
            val directStarts = listOf(
                "open ", "search ", "play ", "scroll ", "tap ", "click ",
                "go back", "go home", "stop", "what ", "who ", "when ", "where ", "how ", "weather ", "news "
            )
            if (directStarts.any { lower.startsWith(it) }) return base
        }
        return null
    }

    fun showTapHighlight(xPx: Float, yPx: Float, label: String = "") {
        mainHandler.post {
            try {
                val ringSize = dp(44)
                val v = View(context).apply {
                    background = circleDrawable(Color.parseColor("#3300D8FF"), COLOR_CYAN, dp(3))
                }
                val p = WindowManager.LayoutParams(
                    ringSize, ringSize,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT
                ).apply {
                    gravity = Gravity.TOP or Gravity.START
                    x = (xPx - ringSize / 2f).toInt().coerceAtLeast(0)
                    y = (yPx - ringSize / 2f).toInt().coerceAtLeast(0)
                }
                wm.addView(v, p)
                mainHandler.postDelayed({ try { wm.removeView(v) } catch (_: Throwable) {} }, 420L)
            } catch (_: Throwable) {}
        }
    }

    fun hide() {
        mainHandler.removeCallbacksAndMessages(null)
        stopAllListening()
        try { pulseAnim?.cancel() } catch (_: Throwable) {}
        rootView?.let { try { wm.removeView(it) } catch (_: Throwable) {} }
        rootView = null
    }
}
