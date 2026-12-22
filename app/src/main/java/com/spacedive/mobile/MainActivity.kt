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
import android.text.InputType
import android.view.Gravity
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var statusView: TextView
    private lateinit var voicePrintStatus: TextView
    private lateinit var apiKeyInput: EditText
    private lateinit var wakeWordInput: EditText
    private lateinit var instructionsInput: EditText
    private lateinit var providerSpinner: Spinner
    private lateinit var speedSpinner: Spinner
    private lateinit var langSpinner: Spinner
    private lateinit var voiceSpinner: Spinner
    private lateinit var voicePresetSpinner: Spinner
    private lateinit var handsFreeCheck: CheckBox
    private lateinit var pauseOnMediaCheck: CheckBox
    private lateinit var voiceMatchCheck: CheckBox

    private var tts: TextToSpeech? = null
    private var voiceNames: List<String> = listOf("")

    private val permLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { refreshStatus() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val scroll = ScrollView(this).apply { setBackgroundColor(Color.parseColor("#0B0F17")) }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 72, 48, 72)
        }
        scroll.addView(root)

        root.addView(TextView(this).apply {
            text = "SpaceDive"
            textSize = 28f
            setTextColor(Color.WHITE)
            setPadding(0, 0, 0, 8)
        })
        root.addView(TextView(this).apply {
            text = "Dynamic Island Voice-Matched Action Agent — works on 5G & Wi-Fi."
            textSize = 14f
            setTextColor(Color.parseColor("#9CA3AF"))
            setPadding(0, 0, 0, 24)
        })

        statusView = TextView(this).apply {
            textSize = 14f
            setTextColor(Color.parseColor("#E5E7EB"))
            setPadding(32, 24, 32, 24)
            background = cardBg("#161E2E")
        }
        root.addView(statusView)
        root.addView(spacer(18))

        root.addView(label("API Key (Gemini or OpenAI)"))
        apiKeyInput = EditText(this).apply {
            hint = "Paste GEMINI_API_KEY or OPENAI_API_KEY"
            setText(Prefs.getApiKey(this@MainActivity))
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#6B7280"))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setPadding(32, 26, 32, 26)
            background = cardBg("#161E2E")
        }
        root.addView(apiKeyInput)
        root.addView(spacer(14))

        root.addView(label("Vision Provider"))
        providerSpinner = spinner(listOf("gemini", "openai"), Prefs.getProvider(this))
        root.addView(providerSpinner)
        root.addView(spacer(14))

        root.addView(label("Action Speed"))
        speedSpinner = spinner(listOf("fast", "balanced", "deliberate"), Prefs.getSpeed(this))
        root.addView(speedSpinner)
        root.addView(spacer(14))

        root.addView(label("Voice Recognition Language"))
        langSpinner = spinner(listOf("en-IN", "te-IN", "hi-IN", "en-US"), Prefs.getVoiceLang(this))
        root.addView(langSpinner)
        root.addView(spacer(14))

        root.addView(label("Assistant Voice"))
        voiceSpinner = spinner(listOf("System Default"), "System Default")
        root.addView(voiceSpinner)
        root.addView(spacer(14))

        root.addView(label("Voice Tone / Speed"))
        voicePresetSpinner = spinner(listOf("Normal", "Deep", "Bright", "Fast"), Prefs.getVoicePreset(this))
        root.addView(voicePresetSpinner)
        root.addView(spacer(12))

        root.addView(actionButton("🔊 Test Voice", "#1F2937") {
            saveAll()
            testVoice()
        })
        root.addView(spacer(18))

        handsFreeCheck = CheckBox(this).apply {
            text = "Hands-Free Always Listening (Long-Distance)"
            isChecked = Prefs.isHandsFree(this@MainActivity)
            setTextColor(Color.WHITE)
            textSize = 14f
        }
        root.addView(handsFreeCheck)

        pauseOnMediaCheck = CheckBox(this).apply {
            text = "Ignore YouTube / Videos / Music Audio"
            isChecked = Prefs.isPauseOnMedia(this@MainActivity)
            setTextColor(Color.WHITE)
            textSize = 14f
        }
        root.addView(pauseOnMediaCheck)

        voiceMatchCheck = CheckBox(this).apply {
            text = "Only Respond to My Voice (Voice Match)"
            isChecked = Prefs.isVoiceMatchOnly(this@MainActivity)
            setTextColor(Color.WHITE)
            textSize = 14f
        }
        root.addView(voiceMatchCheck)
        root.addView(spacer(8))

        voicePrintStatus = TextView(this).apply {
            textSize = 13f
            setTextColor(Color.parseColor("#93C5FD"))
            setPadding(8, 4, 8, 8)
        }
        root.addView(voicePrintStatus)

        root.addView(actionButton("🎙 Enroll My Voice (Speak for 3 sec)", "#0F766E") {
            enrollVoice()
        })
        root.addView(spacer(10))

        root.addView(label("Wake Word (strict — prevents random triggers)"))
        wakeWordInput = EditText(this).apply {
            hint = "spacedive"
            setText(Prefs.getWakeWord(this@MainActivity))
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#6B7280"))
            setPadding(32, 24, 32, 24)
            background = cardBg("#161E2E")
        }
        root.addView(wakeWordInput)
        root.addView(spacer(14))

        root.addView(label("Custom Standing Instructions"))
        instructionsInput = EditText(this).apply {
            hint = "e.g. respond in telugu, prefer Blinkit for groceries"
            setText(Prefs.getCustomInstructions(this@MainActivity))
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#6B7280"))
            setPadding(32, 24, 32, 24)
            background = cardBg("#161E2E")
        }
        root.addView(instructionsInput)
        root.addView(spacer(20))

        root.addView(actionButton("1. Grant Mic & Camera Permissions", "#1F2937") {
            permLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA))
        })
        root.addView(spacer(10))

        root.addView(actionButton("2. Allow Floating Overlay Permission", "#1F2937") {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        })
        root.addView(spacer(10))

        root.addView(actionButton("3. Enable SpaceDive Accessibility Service", "#1F2937") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })
        root.addView(spacer(18))

        root.addView(actionButton("Save & Launch Dynamic Island", "#2563EB") {
            saveAll()
            val svc = SpaceDiveAccessibilityService.instance
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "Enable Floating Overlay permission first (Step 2)", Toast.LENGTH_LONG).show()
                return@actionButton
            }
            if (svc == null) {
                Toast.makeText(this, "Enable SpaceDive Accessibility Service first (Step 3)", Toast.LENGTH_LONG).show()
                return@actionButton
            }
            if (Prefs.getApiKey(this).isBlank()) {
                Toast.makeText(this, "Paste your API key first", Toast.LENGTH_LONG).show()
                return@actionButton
            }
            svc.showFloatingBar()
            svc.reloadVoiceSettings()
            Toast.makeText(this, "SpaceDive Dynamic Island is live!", Toast.LENGTH_SHORT).show()
            moveTaskToBack(true)
        })

        setContentView(scroll)
        loadAvailableVoices()
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    override fun onDestroy() {
        super.onDestroy()
        tts?.shutdown()
    }

    private fun enrollVoice() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(this, "Grant Microphone permission first (Step 1)", Toast.LENGTH_LONG).show()
            return
        }
        val wasHandsFree = Prefs.isHandsFree(this)
        Prefs.setHandsFree(this, false)
        SpaceDiveAccessibilityService.instance?.reloadVoiceSettings()
        voicePrintStatus.text = "Recording (3 sec)... Say: 'Hey SpaceDive, open YouTube'"
        Thread {
            try { Thread.sleep(300L) } catch (_: Exception) {}
            val sample = VoicePrintMatcher.recordSample(3000)
            val fp = sample?.let { VoicePrintMatcher.extractFingerprint(it) }
            runOnUiThread {
                Prefs.setHandsFree(this, wasHandsFree || handsFreeCheck.isChecked)
                if (fp != null) {
                    Prefs.setVoicePrint(this, fp)
                    Prefs.setVoiceMatchOnly(this, true)
                    voiceMatchCheck.isChecked = true
                    Toast.makeText(this, "Your voiceprint is saved!", Toast.LENGTH_LONG).show()
                } else {
                    voicePrintStatus.text = "Voice too quiet — tap Enroll and speak clearly for 3 sec."
                }
                SpaceDiveAccessibilityService.instance?.reloadVoiceSettings()
                refreshStatus()
            }
        }.start()
    }

    private fun loadAvailableVoices() {
        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val all = tts?.voices.orEmpty()
                    .filter { !it.isNetworkConnectionRequired }
                    .sortedWith(compareBy<android.speech.tts.Voice>(
                        { val tag = it.locale.toLanguageTag(); if (tag.startsWith("te") || tag == "en-IN" || tag.startsWith("hi")) 0 else 1 },
                        { it.locale.toLanguageTag() },
                        { it.name }
                    ))
                    .take(25)
                val labels = mutableListOf("System Default")
                val names = mutableListOf("")
                for (v in all) {
                    labels.add("${v.locale.toLanguageTag()} • ${v.name.takeLast(14)}")
                    names.add(v.name)
                }
                voiceNames = names
                runOnUiThread {
                    voiceSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, labels)
                    val saved = Prefs.getVoiceName(this)
                    val idx = names.indexOf(saved)
                    if (idx >= 0) voiceSpinner.setSelection(idx)
                }
            }
        }
    }

    private fun testVoice() {
        val engine = tts ?: return
        engine.language = Locale.forLanguageTag(Prefs.getVoiceLang(this))
        val chosen = Prefs.getVoiceName(this)
        if (chosen.isNotEmpty()) {
            engine.voices?.firstOrNull { it.name == chosen }?.let { engine.voice = it }
        }
        when (Prefs.getVoicePreset(this)) {
            "Deep" -> { engine.setPitch(0.75f); engine.setSpeechRate(0.95f) }
            "Bright" -> { engine.setPitch(1.25f); engine.setSpeechRate(1.05f) }
            "Fast" -> { engine.setPitch(1.0f); engine.setSpeechRate(1.30f) }
            else -> { engine.setPitch(1.0f); engine.setSpeechRate(1.0f) }
        }
        engine.speak("SpaceDive is ready for your command.", TextToSpeech.QUEUE_FLUSH, null, "test")
    }

    private fun saveAll() {
        Prefs.setApiKey(this, apiKeyInput.text.toString())
        Prefs.setProvider(this, providerSpinner.selectedItem.toString())
        Prefs.setSpeed(this, speedSpinner.selectedItem.toString())
        Prefs.setVoiceLang(this, langSpinner.selectedItem.toString())
        val vIdx = voiceSpinner.selectedItemPosition
        if (vIdx in voiceNames.indices) Prefs.setVoiceName(this, voiceNames[vIdx])
        Prefs.setVoicePreset(this, voicePresetSpinner.selectedItem.toString())
        Prefs.setHandsFree(this, handsFreeCheck.isChecked)
        Prefs.setPauseOnMedia(this, pauseOnMediaCheck.isChecked)
        Prefs.setVoiceMatchOnly(this, voiceMatchCheck.isChecked)
        Prefs.setWakeWord(this, wakeWordInput.text.toString())
        Prefs.setCustomInstructions(this, instructionsInput.text.toString())
    }

    private fun refreshStatus() {
        val mic = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val cam = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        val overlay = Settings.canDrawOverlays(this)
        val access = SpaceDiveAccessibilityService.instance != null
        statusView.text = buildString {
            appendLine("Setup Checklist:")
            appendLine("• Microphone & Camera: ${if (mic && cam) "READY" else "Tap Step 1"}")
            appendLine("• Floating Overlay: ${if (overlay) "READY" else "Tap Step 2"}")
            append("• Accessibility Control: ${if (access) "READY" else "Tap Step 3"}")
        }
        val enrolled = Prefs.getVoicePrint(this) != null
        voicePrintStatus.text = if (enrolled) "Voiceprint: ENROLLED (responds only to your voice)" else "Voiceprint: Not enrolled yet"
    }

    private fun label(text: String) = TextView(this).apply {
        this.text = text
        textSize = 13f
        setTextColor(Color.parseColor("#9CA3AF"))
        setPadding(4, 0, 0, 8)
    }

    private fun spinner(items: List<String>, current: String) = Spinner(this).apply {
        adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, items)
        val idx = items.indexOf(current)
        if (idx >= 0) setSelection(idx)
        setBackgroundColor(Color.parseColor("#161E2E"))
        setPadding(24, 16, 24, 16)
    }

    private fun actionButton(text: String, hex: String, onClick: () -> Unit) = Button(this).apply {
        this.text = text
        isAllCaps = false
        textSize = 15f
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        setPadding(32, 28, 32, 28)
        background = cardBg(hex)
        setOnClickListener { onClick() }
    }

    private fun cardBg(hex: String) = GradientDrawable().apply {
        setColor(Color.parseColor(hex))
        cornerRadius = 28f
    }

    private fun spacer(dp: Int) = Space(this).apply {
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp)
    }
}
