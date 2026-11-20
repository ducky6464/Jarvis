# JARVIS Android v0.5.0

Native Android Kotlin + Jetpack Compose assistant. GitHub Actions builds a debug APK on every push to `main`.

## Implemented in v0.5

- Dark chat UI, text chat, push-to-talk speech recognition, and spoken replies.
- AI command planning through the OpenAI Responses API, with the API key kept server-side.
- Open Android Settings, YouTube, installed apps by exact display name, and web searches.
- Prepare alarms and timers through the Android Clock app, with confirmation.
- Create scheduled reminders using Android AlarmManager and local notifications. Reminder notifications require the user to grant notification permission.
- Adjust media volume directly.
- Adjust screen brightness after the user grants Android's special Modify system settings permission.
- Send SMS by opening the messaging app with recipient and text filled in. The user must review and press Send; JARVIS never sends automatically.
- Open Android's system file picker. The user selects the file and grants access.
- Optional notification listener. Notification summaries remain in app memory and are not sent to the AI backend.
- Android VoiceInteractionService and session metadata so JARVIS can be offered as the default assistant. The user must select it in Android settings. Device/OEM behavior still needs testing.
- HTTPS-only backend URL validation.

## Build APK

The GitHub Actions workflow builds a debug APK on each push to `main`.

1. Open the **Actions** tab.
2. Select **Build JARVIS Android APK**.
3. Wait for a successful run.
4. Download the `JARVIS-v0.5-debug-apk` artifact.

## Backend

1. In `backend/`, run `npm install`.
2. Set `OPENAI_API_KEY` as a server environment variable.
3. Run `npm start`.
4. Deploy the backend over HTTPS.
5. Enter its base URL in JARVIS > Settings.

OpenAI API usage is billed separately from a ChatGPT subscription. Never put the API key in the Android app, GitHub source, or chat.

## Not yet implemented / limitations

- A genuine offline "Hey JARVIS" wake-word engine is not included. Android does not let a normal app silently keep the microphone open in the background. A dedicated wake-word model, foreground microphone service, visible notification, explicit user start, and battery/device testing are still required. Push-to-talk is available now.
- The default assistant implementation is present, but the Home-button/lock-screen handoff must be tested on the target phone and may vary by Android version and manufacturer.
- AI features require a deployed HTTPS backend and an API key configured privately on that server.
- SMS is never sent automatically. Purchases, payments, deleting files, security changes, and other sensitive operations are not enabled.
- Reminder delivery depends on Android notification permission and the phone's power-management behavior.
- No physical-device test has been performed yet. The build workflow must succeed before an installable APK is available.
