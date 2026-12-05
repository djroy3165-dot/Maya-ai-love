# MAYA AI (মায়া) — Native Android App (Kotlin + Jetpack Compose)

This folder contains the standalone Native Android app (`minSdk 26`, `targetSdk 35`) built with **Kotlin** and **Jetpack Compose**, paired with the secure Node.js + Gemini backend server.

## Security Architecture
- **No Gemini API key is ever stored in the Android APK.**
- All Gemini chat, Google Search grounding, and Gemini TTS requests go through your backend server (`BuildConfig.API_BASE_URL`, editable in the app's Settings dialog).
- Sensitive actions (opening apps/websites, saving or deleting reminders) always ask for explicit confirmation first.

## Build the Installable APK Using ONLY an Android Phone (No PC Required)
1. **Download the Complete ZIP Backup** from inside the web app (`সেটিংস` or `অ্যাপস` tab -> **"প্রজেক্ট ZIP ডাউনলোড করুন"**).
2. **Create a free GitHub repository** from Chrome on your Android phone (`https://github.com/new`).
3. **Upload the extracted project** (including `android-app/` and `.github/workflows/build-android-apk.yml`) to your GitHub repository (via GitHub mobile/browser or Termux `git push`).
4. Open the **Actions** tab in your GitHub repository on Chrome.
5. Select **"Build Android APK (MAYA AI)"** and tap **Run workflow** (optionally enter your deployed backend HTTPS URL).
6. Wait ~2–3 minutes for the cloud build to finish, then tap **Artifacts -> `maya-ai-bengali-debug-apk`** to download the ZIP containing `app-debug.apk`.
7. Extract `app-debug.apk` on your Android phone and tap it to install (allow "Install unknown apps" for your Files/Browser app when prompted).

## Build Locally with Android Studio (Optional)
1. Open the `android-app/` folder in Android Studio (Ladybug or newer, JDK 17).
2. Sync Gradle and run **Build > Build Bundle(s) / APK(s) > Build APK(s)**.
3. Find the output at `android-app/app/build/outputs/apk/debug/app-debug.apk`.
