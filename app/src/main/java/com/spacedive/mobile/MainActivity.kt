package com.spacedive.mobile

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import java.util.Locale
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {

    private lateinit var groqKeyInput: EditText
    private lateinit var apiKeyInput: EditText
    private lateinit var providerSpinner: Spinner
    private lateinit var speedSpinner: Spinner
    private lateinit var langSpinner: Spinner
    private lateinit var voiceSpinner: Spinner
    private lateinit var presetSpinner: Spinner
    private lateinit var wakeWordInput: EditText
    private lateinit var instructionsInput: EditText
    private lateinit var groqVoiceCheck: CheckBox
    private lateinit var handsFreeCheck: CheckBox
    private lateinit var ignoreMediaCheck: CheckBox
    private lateinit var voiceMatchCheck: CheckBox
    private lateinit var statusView: TextView
    private lateinit var enrollStatus: TextView

    private var previewTts: TextToSpeech? = null
    private var availableVoices: List<Voice> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val bgDark = Color.parseColor("#05070B")
        val cardBg = Color.parseColor("#0D131F")
        val cyan = Color.parseColor("#00D8FF")
        val green = Color.parseColor("#00FF9D")

        val scroll = ScrollView(this).apply { setBackgroundColor(bgDark) }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(44, 52, 44, 72)
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val logo = ImageView(this).apply {
            setImageResource(R.drawable.ic_launcher_foreground)
            layoutParams = LinearLayout.LayoutParams(132, 132)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.BLACK)
                setStroke(4, cyan)
            }
            setPadding(12, 12, 12, 12)
        }
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(28, 0, 0, 0)
        }
        titleCol.addView(TextView(this).apply {
            text = "SPACEDIVE v3.1"
            setTextColor(Color.WHITE)
            textSize = 23f
            paint.isFakeBoldText = true
        })
        titleCol.addView(TextView(this).apply {
            text = "Groq Whisper Voice + Live Search + Vision"
            setTextColor(cyan)
            textSize = 12.5f
        })
        header.addView(logo)
        header.addView(titleCol)
        root.addView(header)

        statusView = TextView(this).apply {
            setTextColor(green)
            textSize = 13f
            setPadding(0, 22, 0, 20)
        }
        root.addView(statusView)

        val aiCard = card(cardBg, cyan)
        aiCard.addView(label("Groq API Key (gsk_... for Whisper Voice + Web Search + Vision)"))
        groqKeyInput = editBox("Paste gsk_... key from console.groq.com", true).apply {
            setText(Prefs.getGroqApiKey(this@MainActivity))
        }
        aiCard.addView(groqKeyInput)

        groqVoiceCheck = check("Use Groq Whisper AI for Voice Recognition", Prefs.isGroqVoiceEnabled(this))
        aiCard.addView(groqVoiceCheck)

        aiCard.addView(label("Vision Provider (Screen Control)"))
        providerSpinner = spinner(listOf("groq", "gemini", "openai"), Prefs.getProvider(this))
        aiCard.addView(providerSpinner)

        aiCard.addView(label("Optional Backup Key (Gemini / OpenAI)"))
        apiKeyInput = editBox("Optional Gemini or OpenAI key", true).apply {
            setText(Prefs.getApiKey(this@MainActivity))
        }
        aiCard.addView(apiKeyInput)

        aiCard.addView(label("Action Speed"))
        speedSpinner = spinner(listOf("fast", "balanced", "deliberate"), Prefs.getSpeed(this))
        aiCard.addView(speedSpinner)

        aiCard.addView(label("Voice Recognition Language"))
        langSpinner = spinner(listOf("en-IN", "te-IN", "hi-IN", "en-US"), Prefs.getVoiceLang(this))
        aiCard.addView(langSpinner)

        aiCard.addView(label("Standing Instructions (e.g. respond in telugu)"))
        instructionsInput = editBox("respond in telugu", false).apply {
            setText(Prefs.getCustomInstructions(this@MainActivity))
        }
        aiCard.addView(instructionsInput)
        root.addView(aiCard)

        val voiceCard = card(cardBg, green)
        voiceCard.addView(label("Assistant Voice"))
        voiceSpinner = spinner(listOf("Loading voices..."), "Loading voices...")
        voiceCard.addView(voiceSpinner)

        voiceCard.addView(label("Voice Tone / Speed"))
        presetSpinner = spinner(listOf("Normal", "Deep", "Bright", "Fast"), Prefs.getVoicePreset(this))
        voiceCard.addView(presetSpinner)

        voiceCard.addView(actionBtn("Test Voice", Color.parseColor("#162338"), cyan) {
            saveAll()
            speakPreview()
        })

        handsFreeCheck = check("Hands-Free Long-Distance Mode", Prefs.isHandsFreeEnabled(this))
        voiceCard.addView(handsFreeCheck)

        voiceCard.addView(label("Wake Word"))
        wakeWordInput = editBox("spacedive", false).apply { setText(Prefs.getWakeWord(this@MainActivity)) }
        voiceCard.addView(wakeWordInput)

        ignoreMediaCheck = check("Ignore YouTube / Videos / Music Audio", Prefs.isIgnoreMediaAudio(this))
        voiceCard.addView(ignoreMediaCheck)

        voiceMatchCheck = check("Respond ONLY to My Voice (Voice Match)", Prefs.isVoiceMatchEnabled(this))
        voiceCard.addView(voiceMatchCheck)

        enrollStatus = TextView(this).apply {
            text = if (VoicePrintMatcher.hasEnrollment(this@MainActivity)) "Voice Print: Enrolled" else "Voice Print: Not enrolled yet"
            setTextColor(Color.parseColor("#9DB5C8"))
            textSize = 12.5f
            setPadding(4, 6, 4, 10)
        }
        voiceCard.addView(enrollStatus)

        voiceCard.addView(actionBtn("Enroll My Voice (Speak 3s)", Color.parseColor("#112B26"), green) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.RECORD_AUDIO), 101)
                return@actionBtn
            }
            enrollStatus.text = "Listening 3s... Say: Hey SpaceDive open YouTube"
            thread {
                val (ok, msg) = VoicePrintMatcher.enrollFromMic(this, 3000)
                runOnUiThread {
                    enrollStatus.text = msg
                    if (ok) voiceMatchCheck.isChecked = true
                    Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                }
            }
        })
        root.addView(voiceCard)

        root.addView(actionBtn("Save & Launch Dynamic Island", cyan, Color.BLACK) {
            saveAll()
            val svc = SpaceDiveAccessibilityService.instance
            if (svc != null) {
                svc.reloadVoiceSettings()
                if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) { MicForegroundService.start(this) }
                svc.showFloatingBar()
                Toast.makeText(this, "SpaceDive v3.1 (Groq) Active!", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "Enable SpaceDive Accessibility Service first", Toast.LENGTH_LONG).show()
            }
        })

        root.addView(actionBtn("1. Grant Overlay Permission", Color.parseColor("#141E30"), Color.WHITE) {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        })
        root.addView(actionBtn("2. Enable Accessibility Service", Color.parseColor("#141E30"), Color.WHITE) {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })
        root.addView(actionBtn("3. Grant Microphone Permission", Color.parseColor("#141E30"), Color.WHITE) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.RECORD_AUDIO), 101)
        })

        scroll.addView(root)
        setContentView(scroll)

        initPreviewTts()
        refreshStatus()
    }

    override fun onResume() { super.onResume(); if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED && Prefs.isHandsFreeEnabled(this)) { MicForegroundService.start(this) }; refreshStatus() }
    override fun onDestroy() { try { previewTts?.shutdown() } catch (_: Throwable) {}; super.onDestroy() }

    private fun darkAdapter(items: List<String>): ArrayAdapter<String> =
        object : ArrayAdapter<String>(this, android.R.layout.simple_spinner_dropdown_item, items) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val v = super.getView(position, convertView, parent) as TextView
                v.setTextColor(Color.WHITE)
                v.setPadding(24, 18, 24, 18)
                return v
            }
            override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup): View {
                val v = super.getDropDownView(position, convertView, parent) as TextView
                v.setTextColor(Color.WHITE)
                v.setBackgroundColor(Color.parseColor("#131C2B"))
                v.setPadding(28, 22, 28, 22)
                return v
            }
        }

    private fun initPreviewTts() {
        previewTts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val all = try { previewTts?.voices?.toList().orEmpty() } catch (_: Throwable) { emptyList() }
                val sorted = all.sortedWith(compareBy(
                    { !(it.locale.language == "te") },
                    { !(it.locale.language == "en" && it.locale.country == "IN") },
                    { it.name }
                )).take(35)
                availableVoices = sorted
                val labels = sorted.map { "${it.locale.displayLanguage} (${it.locale.country}) - ${it.name.takeLast(14)}" }
                runOnUiThread {
                    if (labels.isNotEmpty()) {
                        val saved = Prefs.getTtsVoiceName(this)
                        val idx = sorted.indexOfFirst { it.name == saved }.coerceAtLeast(0)
                        voiceSpinner.adapter = darkAdapter(labels)
                        voiceSpinner.setSelection(idx)
                    }
                }
            }
        }
    }

    private fun speakPreview() {
        val tts = previewTts ?: return
        val idx = voiceSpinner.selectedItemPosition
        if (idx in availableVoices.indices) {
            try { tts.voice = availableVoices[idx] } catch (_: Throwable) {}
        } else {
            try { tts.language = Locale("en", "IN") } catch (_: Throwable) {}
        }
        when (presetSpinner.selectedItem.toString()) {
            "Deep" -> { tts.setPitch(0.82f); tts.setSpeechRate(0.98f) }
            "Bright" -> { tts.setPitch(1.18f); tts.setSpeechRate(1.06f) }
            "Fast" -> { tts.setPitch(1.02f); tts.setSpeechRate(1.28f) }
            else -> { tts.setPitch(1.0f); tts.setSpeechRate(1.05f) }
        }
        tts.speak("SpaceDive Groq edition is online and ready.", TextToSpeech.QUEUE_FLUSH, null, "test")
    }

    private fun saveAll() {
        Prefs.setGroqApiKey(this, groqKeyInput.text.toString())
        Prefs.setGroqVoiceEnabled(this, groqVoiceCheck.isChecked)
        Prefs.setApiKey(this, apiKeyInput.text.toString())
        Prefs.setProvider(this, providerSpinner.selectedItem.toString())
        Prefs.setSpeed(this, speedSpinner.selectedItem.toString())
        Prefs.setVoiceLang(this, langSpinner.selectedItem.toString())
        Prefs.setCustomInstructions(this, instructionsInput.text.toString())
        Prefs.setVoicePreset(this, presetSpinner.selectedItem.toString())
        val vIdx = voiceSpinner.selectedItemPosition
        if (vIdx in availableVoices.indices) Prefs.setTtsVoiceName(this, availableVoices[vIdx].name)
        Prefs.setHandsFreeEnabled(this, handsFreeCheck.isChecked)
        Prefs.setWakeWord(this, wakeWordInput.text.toString().ifBlank { "spacedive" })
        Prefs.setIgnoreMediaAudio(this, ignoreMediaCheck.isChecked)
        Prefs.setVoiceMatchEnabled(this, voiceMatchCheck.isChecked)
        SpaceDiveAccessibilityService.instance?.reloadVoiceSettings()
        SpaceDiveAccessibilityService.instance?.refreshHandsFreeState()
    }

    private fun refreshStatus() {
        val ov = Settings.canDrawOverlays(this)
        val acc = SpaceDiveAccessibilityService.instance != null
        val mic = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        statusView.text = "Overlay: ${if (ov) "ON" else "OFF"}  |  Accessibility: ${if (acc) "ON" else "OFF"}  |  Mic: ${if (mic) "ON" else "OFF"}"
    }

    private fun card(bg: Int, stroke: Int): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(34, 28, 34, 30)
        background = GradientDrawable().apply {
            cornerRadius = 36f
            setColor(bg)
            setStroke(2, Color.argb(90, Color.red(stroke), Color.green(stroke), Color.blue(stroke)))
        }
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = 28 }
    }

    private fun label(text: String): TextView = TextView(this).apply {
        this.text = text
        setTextColor(Color.parseColor("#8FA8BF"))
        textSize = 12.5f
        setPadding(4, 14, 4, 6)
    }

    private fun editBox(hintText: String, password: Boolean): EditText = EditText(this).apply {
        hint = hintText
        setHintTextColor(Color.parseColor("#54687A"))
        setTextColor(Color.WHITE)
        textSize = 14f
        setPadding(24, 20, 24, 20)
        background = GradientDrawable().apply {
            cornerRadius = 22f
            setColor(Color.parseColor("#131C2B"))
            setStroke(2, Color.parseColor("#22324A"))
        }
        if (password) inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
    }

    private fun spinner(items: List<String>, selected: String): Spinner = Spinner(this).apply {
        adapter = darkAdapter(items)
        setSelection(items.indexOf(selected).coerceAtLeast(0))
        background = GradientDrawable().apply {
            cornerRadius = 22f
            setColor(Color.parseColor("#131C2B"))
            setStroke(2, Color.parseColor("#22324A"))
        }
    }

    private fun check(text: String, checked: Boolean): CheckBox = CheckBox(this).apply {
        this.text = text
        isChecked = checked
        setTextColor(Color.WHITE)
        textSize = 13.5f
        setPadding(8, 12, 8, 12)
    }

    private fun actionBtn(text: String, bg: Int, fg: Int, onClick: () -> Unit): Button = Button(this).apply {
        this.text = text
        setTextColor(fg)
        isAllCaps = false
        textSize = 14.5f
        background = GradientDrawable().apply { cornerRadius = 26f; setColor(bg) }
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = 16 }
        setOnClickListener { onClick() }
    }
}
