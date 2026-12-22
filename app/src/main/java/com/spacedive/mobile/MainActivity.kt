package com.spacedive.mobile

import android.Manifest
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var goCircle: LinearLayout
    private lateinit var tvGoLabel: TextView
    private lateinit var tvBottomHint: TextView
    private var speaker: VoiceSpeaker? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        speaker = VoiceSpeaker(this)
        setContentView(buildMinimalGoScreen())
        VoiceSessionController.setStateListener { running -> runOnUiThread { updateGoUi(running) } }
    }

    override fun onResume() { super.onResume(); updateGoUi(VoiceSessionController.isRunning) }

    override fun onDestroy() {
        VoiceSessionController.setStateListener(null)
        speaker?.shutdown(); super.onDestroy()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
    private fun circleBg(hex: String) = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.parseColor(hex)) }

    private fun buildMinimalGoScreen(): View {
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }

        val menuBtn = TextView(this).apply {
            text = "•••"; setTextColor(Color.parseColor("#CBD5E1")); textSize = 20f
            setPadding(dp(20), dp(44), dp(22), dp(16))
            setOnClickListener { openSettingsDialog() }
        }
        root.addView(menuBtn, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END
        ))

        val circleSize = dp(176)
        goCircle = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            background = circleBg("#2563EB"); elevation = dp(16).toFloat()
            setOnClickListener { handleGoTap() }
        }
        goCircle.addView(ImageView(this).apply { setImageResource(R.drawable.ic_skydive_cursor) },
            LinearLayout.LayoutParams(dp(64), dp(64)).apply { bottomMargin = dp(8) })
        tvGoLabel = TextView(this).apply {
            text = "Go"; setTextColor(Color.WHITE); textSize = 20f; paint.isFakeBoldText = true; gravity = Gravity.CENTER
        }
        goCircle.addView(tvGoLabel)
        root.addView(goCircle, FrameLayout.LayoutParams(circleSize, circleSize, Gravity.CENTER))

        tvBottomHint = TextView(this).apply {
            setTextColor(Color.parseColor("#94A3B8")); textSize = 13f; gravity = Gravity.CENTER
            setPadding(dp(28), dp(12), dp(28), dp(48))
            setOnClickListener { openSettingsDialog() }
        }
        root.addView(tvBottomHint, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        ))
        return root
    }

    private fun handleGoTap() {
        if (VoiceSessionController.isRunning) { VoiceSessionController.stop(this); updateGoUi(false); return }
        if (SpaceDiveAccessibilityService.instance == null) {
            Toast.makeText(this, "Turn ON 'SpaceDive Control' in Accessibility", Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)); return
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            val perms = mutableListOf(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= 33) perms.add(Manifest.permission.POST_NOTIFICATIONS)
            ActivityCompat.requestPermissions(this, perms.toTypedArray(), 1001); return
        }
        if (!Prefs.hasAnyKey(this)) {
            Toast.makeText(this, "Paste your free Groq & Gemini keys in Settings (•••)", Toast.LENGTH_LONG).show()
            openSettingsDialog(); return
        }
        VoiceSessionController.start(this)
        updateGoUi(true)
        mainHandler.postDelayed({ moveTaskToBack(true) }, 450L)
    }

    private fun updateGoUi(running: Boolean) {
        val accOk = SpaceDiveAccessibilityService.instance != null
        val micOk = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        goCircle.background = circleBg(if (running) "#DC2626" else "#2563EB")
        tvGoLabel.text = if (running) "Stop" else "Go"
        tvBottomHint.text = when {
            running -> "SpaceDive is live • Say 'Stop SpaceDive' or tap Stop"
            !accOk -> "Tap Go to enable SpaceDive Control (Accessibility)"
            !micOk -> "Tap Go to allow Microphone"
            !Prefs.hasAnyKey(this) -> "Tap ••• top-right to paste your free Groq & Gemini keys"
            else -> "SpaceDive • Dual Groq + Gemini Engine\nTap ••• for Settings & HyperOS Setup"
        }
    }

    private fun openSettingsDialog() {
        val scroll = ScrollView(this).apply { setBackgroundColor(Color.parseColor("#0B0D14")) }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(20), dp(20), dp(20)) }

        fun heading(t: String) = TextView(this).apply {
            text = t; setTextColor(Color.WHITE); textSize = 15f; paint.isFakeBoldText = true; setPadding(0, dp(12), 0, dp(6))
        }
        fun btn(label: String, hex: String, click: () -> Unit) = Button(this).apply {
            text = label; isAllCaps = false; setTextColor(Color.WHITE)
            background = GradientDrawable().apply { shape = GradientDrawable.RECTANGLE; cornerRadius = dp(12).toFloat(); setColor(Color.parseColor(hex)) }
            setOnClickListener { click() }
        }

        box.addView(heading("Free API Keys (Dual Engine)"))
        val etGroq = EditText(this).apply {
            hint = "Groq Key (gsk_...) — Fastest Voice + Vision"
            setText(Prefs.getGroqKey(this@MainActivity)); setHintTextColor(Color.parseColor("#64748B"))
            setTextColor(Color.WHITE); setBackgroundColor(Color.parseColor("#141824")); setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        box.addView(etGroq, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) })

        val etGemini = EditText(this).apply {
            hint = "Gemini Key (AIza...) — Automatic Backup Vision"
            setText(Prefs.getGeminiKey(this@MainActivity)); setHintTextColor(Color.parseColor("#64748B"))
            setTextColor(Color.WHITE); setBackgroundColor(Color.parseColor("#141824")); setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        box.addView(etGemini, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) })

        val spProv = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                listOf("Primary: Groq (Gemini auto-backup)", "Primary: Gemini (Groq auto-backup)"))
            setSelection(if (Prefs.getProvider(this@MainActivity) == "groq") 0 else 1)
        }
        box.addView(spProv)

        box.addView(btn("Save Both Keys", "#2563EB") {
            Prefs.setGroqKey(this, etGroq.text.toString()); Prefs.setGeminiKey(this, etGemini.text.toString())
            Prefs.setProvider(this, if (spProv.selectedItemPosition == 0) "groq" else "gemini")
            updateGoUi(VoiceSessionController.isRunning); Toast.makeText(this, "Saved!", Toast.LENGTH_SHORT).show()
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })

        box.addView(heading("HyperOS Setup (Required Once)"))
        box.addView(btn("1. Enable SpaceDive Control (Accessibility)", "#1E293B") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(6) })
        box.addView(btn("2. HyperOS App Info (Autostart + No Restrictions)", "#1E293B") {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply { data = Uri.fromParts("package", packageName, null) })
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(6) })

        box.addView(heading("Voice & Controls"))
        fun toggle(label: String, initVal: Boolean, set: (Boolean) -> Unit): View = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(4), 0, dp(4))
            addView(TextView(this@MainActivity).apply { text = label; setTextColor(Color.parseColor("#E2E8F0")); textSize = 14f },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(Switch(this@MainActivity).apply { isChecked = initVal; setOnCheckedChangeListener { _, c -> set(c) } })
        }
        box.addView(toggle("Direct Listening (no wake word)", Prefs.isDirectListen(this)) { Prefs.setDirectListen(this, it) })
        box.addView(toggle("Spoken Voice Replies", Prefs.isSpokenReplies(this)) { Prefs.setSpokenReplies(this, it) })
        box.addView(toggle("YouTube / Media Audio Shield", Prefs.isYoutubeShield(this)) { Prefs.setYoutubeShield(this, it) })
        box.addView(toggle("Voice Match (Only my voice)", Prefs.isVoiceMatch(this)) { Prefs.setVoiceMatch(this, it) })

        box.addView(btn("🎙 Enroll My Voice (3s)", "#1E293B") {
            Toast.makeText(this, "Speak clearly for 3 seconds…", Toast.LENGTH_SHORT).show()
            Thread {
                val ok = VoicePrintMatcher.enrollThreeSeconds(this)
                runOnUiThread { Toast.makeText(this, if (ok) "Voice Match enrolled!" else "Check mic permission", Toast.LENGTH_SHORT).show() }
            }.start()
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6); bottomMargin = dp(8) })

        val voices = speaker?.getPrioritizedVoices() ?: emptyList()
        if (voices.isNotEmpty()) {
            box.addView(Spinner(this).apply {
                adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                    voices.map { "${it.locale.displayName} (${it.name.takeLast(14)})" })
                setSelection(voices.indexOfFirst { it.name == Prefs.getVoiceName(this@MainActivity) }.coerceAtLeast(0))
                onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                    override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) { Prefs.setVoiceName(this@MainActivity, voices[pos].name) }
                    override fun onNothingSelected(p: AdapterView<*>?) {}
                }
            })
        }

        val tones = listOf("Normal", "Deep", "Bright", "Fast")
        box.addView(Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, tones)
            setSelection(tones.indexOf(Prefs.getTonePreset(this@MainActivity)).coerceAtLeast(0))
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) { Prefs.setTonePreset(this@MainActivity, tones[pos]) }
                override fun onNothingSelected(p: AdapterView<*>?) {}
            }
        })

        box.addView(btn("🔊 Test Voice", "#0EA5E9") {
            speaker?.speak("Let's ride! SpaceDive is ready.", force = true)
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })

        scroll.addView(box)
        AlertDialog.Builder(this).setTitle("SpaceDive Settings").setView(scroll).setPositiveButton("Close", null).show()
    }
}
