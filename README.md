# SpaceDive — Native Android App (Kotlin)

A native Android clone of OpenAI SpaceDive that runs **100% on mobile data (5G/4G) or Wi-Fi with zero ADB and zero Termux**, inspired by the workflows in Prasadtechintelugu's SpaceDive demo (Blinkit shopping, Instagram reels/likes/comments, YouTube, Gmail & Calendar, Notes, and multi-app voice control in Telugu & English).

## Key Features
- **Floating SpaceDive Bar** over every app (Mic, Text input, Guide Mode `👁`, Instant Stop `■`, draggable).
- **Zero-ADB Screen Vision + UI Tree**: Uses Android 11+ `AccessibilityService.takeScreenshot()` + live Accessibility UI nodes for pinpoint taps and fast ~1s Gemini 2.5 Flash (`thinkingBudget: 0`) steps.
- **Opens Every Installed App**: Dynamically indexes every launcher app on your phone via `PackageManager`.
- **Live Mid-Task Steering**: Talk or type a correction while SpaceDive is running without stopping.
- **On-Screen Tap Highlights & Guide Mode**: Draws blue rings where it taps (or points without tapping in Guide Mode).
- **Safety Confirmation Dialog**: Pauses and asks before sending messages, posting comments, deleting, or checking out/paying.
- **Telugu & English Voice**: Built-in `SpeechRecognizer` selectable between `en-IN`, `te-IN`, `hi-IN`, and `en-US`.

## How to Build the APK (2 Ways)

### Option 1: Build APK in the Cloud from Your Phone (No PC Needed!)
1. Create a free GitHub repository and upload all files from this zip.
2. Open the **Actions** tab → **Build SpaceDive APK** → **Run workflow**.
3. Wait ~2 minutes, tap the finished run, and download **`SpaceDive-debug-apk`**.
4. Unzip and install `app-debug.apk` on your Android phone!

### Option 2: Open in Android Studio (PC)
1. Unzip `SpaceDiveApp.zip` and open the folder in **Android Studio**.
2. Click **Build → Build Bundle(s) / APK(s) → Build APK(s)**.
3. Install `app/build/outputs/apk/debug/app-debug.apk` on your phone.

## First-Time Setup on Phone
1. Open **SpaceDive**, paste your `GEMINI_API_KEY` (or `OPENAI_API_KEY`), and choose your voice language (`te-IN` or `en-IN`).
2. Complete the 3 permission buttons (**Mic/Camera**, **Floating Overlay**, **Accessibility Service**).
3. Tap **Save & Launch Floating SpaceDive Bar** — it stays floating over all your apps on 5G+ mobile data!
