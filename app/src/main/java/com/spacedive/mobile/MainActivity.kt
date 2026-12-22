package com.spacedive.mobile

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var statusView: TextView
    private lateinit var apiKeyInput: EditText
    private lateinit var instructionsInput: EditText
    private lateinit var providerSpinner: Spinner
    private lateinit var speedSpinner: Spinner
    private lateinit var langSpinner: Spinner

    private val permLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { refreshStatus() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#0B0F17"))
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 72, 48, 72)
        }
        scroll.addView(root)

        val title = TextView(this).apply {
            text = "SpaceDive"
            textSize = 28f
            setTextColor(Color.WHITE)
            setPadding(0, 0, 0, 8)
        }
        val subtitle = TextView(this).apply {
            text = "Voice & Vision Android Agent — works on 5G/mobile data & Wi-Fi with zero ADB."
            textSize = 14f
            setTextColor(Color.parseColor("#9CA3AF"))
            setPadding(0, 0, 0, 32)
        }
        statusView = TextView(this).apply {
            textSize = 14f
            setTextColor(Color.parseColor("#E5E7EB"))
            setPadding(32, 28, 32, 28)
            background = cardBg("#161E2E")
        }

        root.addView(title)
        root.addView(subtitle)
        root.addView(statusView)
        root.addView(spacer(24))

        // API Key
        root.addView(label("API Key (Gemini or OpenAI)"))
        apiKeyInput = EditText(this).apply {
            hint = "Paste GEMINI_API_KEY or OPENAI_API_KEY"
            setText(Prefs.getApiKey(this@MainActivity))
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#6B7280"))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setPadding(32, 28, 32, 28)
            background = cardBg("#161E2E")
        }
        root.addView(apiKeyInput)
        root.addView(spacer(16))

        // Provider
        root.addView(label("Vision Provider"))
        providerSpinner = spinner(listOf("gemini", "openai"), Prefs.getProvider(this))
        root.addView(providerSpinner)
        root.addView(spacer(16))

        // Action Speed
        root.addView(label("Action Speed"))
        speedSpinner = spinner(listOf("fast", "balanced", "deliberate"), Prefs.getSpeed(this))
        root.addView(speedSpinner)
        root.addView(spacer(16))

        // Voice Language (English India / Telugu / Hindi)
        root.addView(label("Voice Recognition Language"))
        langSpinner = spinner(listOf("en-IN", "te-IN", "hi-IN", "en-US"), Prefs.getVoiceLang(this))
        root.addView(langSpinner)
        root.addView(spacer(16))

        // Custom Instructions
        root.addView(label("Custom Standing Instructions"))
        instructionsInput = EditText(this).apply {
            hint = "e.g. Prefer Blinkit for groceries, WhatsApp over SMS, respond in Telugu/English"
            setText(Prefs.getCustomInstructions(this@MainActivity))
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#6B7280"))
            setPadding(32, 28, 32, 28)
            background = cardBg("#161E2E")
        }
        root.addView(instructionsInput)
        root.addView(spacer(24))

        // Permission & Action Buttons
        root.addView(actionButton("1. Grant Mic & Camera Permissions", "#1F2937") {
            permLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA))
        })
        root.addView(spacer(12))

        root.addView(actionButton("2. Allow Floating Overlay Permission", "#1F2937") {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        })
        root.addView(spacer(12))

        root.addView(actionButton("3. Enable SpaceDive Accessibility Service", "#1F2937") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })
        root.addView(spacer(20))

        root.addView(actionButton("Save & Launch Floating SpaceDive Bar", "#2563EB") {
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
                Toast.makeText(this, "Paste your Gemini or OpenAI API key first", Toast.LENGTH_LONG).show()
                return@actionButton
            }
            svc.showFloatingBar()
            Toast.makeText(this, "SpaceDive floating bar is live!", Toast.LENGTH_SHORT).show()
            moveTaskToBack(true)
        })

        setContentView(scroll)
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    private fun saveAll() {
        Prefs.setApiKey(this, apiKeyInput.text.toString())
        Prefs.setProvider(this, providerSpinner.selectedItem.toString())
        Prefs.setSpeed(this, speedSpinner.selectedItem.toString())
        Prefs.setVoiceLang(this, langSpinner.selectedItem.toString())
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
        setPadding(32, 30, 32, 30)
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
