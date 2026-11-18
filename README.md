# JARVIS Android v0.4.0

Native Android Kotlin + Jetpack Compose assistant starter. GitHub Actions builds a debug APK on every push to `main`.

## v0.4
- Replaces the temporary “Thinking…” chat message with the completed response.
- Adds alarm setup through the Android clock app. Alarm requests require confirmation in JARVIS and then open the system clock UI for final review.
- Text chat, push-to-talk speech recognition, and spoken replies.
- Backend URL settings saved locally on the device.
- Node.js backend using the OpenAI Responses API with strict JSON-schema output, input limits, useful health status, and server-side API-key handling. Keep `OPENAI_API_KEY` in the server environment, never in Android source.
- JSON command planning with an Android-side action allowlist.
- Confirm/Cancel UI for actions the backend marks as requiring approval.
- Supported actions: open Android Settings, open YouTube, web search, and open an installed app by its exact displayed app name, and prepare an alarm using an explicit time. Android package visibility is declared for launchable apps.
- Optional notification access. The app keeps up to 50 notification summaries in process memory and displays the latest 8. Notification contents are not sent to the AI backend.
- Android default-assistant role request entry point.

## Build and download
The GitHub Actions workflow is configured to build a debug APK on each push to `main` and can also be started manually.

1. Open the **Actions** tab.
2. Select **Build JARVIS Android APK**.
3. Wait for the workflow to finish successfully.
4. Open the completed workflow run and download the `JARVIS-v0.4-debug-apk` artifact.

## Backend setup
1. In `backend/`, run `npm install`.
2. Set `OPENAI_API_KEY` as a server environment variable.
3. Run `npm start`.
4. Deploy the backend over HTTPS.
5. Enter its base URL in JARVIS > Settings.

OpenAI API usage is billed separately from a ChatGPT subscription.

## Limitations and privacy
- This repository contains source code; the APK is produced by GitHub Actions. A successful workflow and uploaded artifact are required before an APK is available.
- Always-on "Hey JARVIS" is not implemented. Android background microphone restrictions require a user-started foreground microphone service, visible notification, a wake-word engine, permission, and battery testing.
- The default-assistant button only requests Android's assistant role. This starter is not a complete VoiceInteractionService, so holding Home is not guaranteed.
- AI backend requests require HTTPS. The app uses Android intents and APIs; it cannot control every app or setting.
- Sending messages, deleting files, purchases, payments, and security changes are not enabled.
- Notification access is optional and sensitive. Enable it manually in Android Settings. Captured notification summaries stay on-device in memory and are not uploaded.
- Microphone permission is requested only when the user taps push-to-talk.
- No API keys or account passwords belong in this repository.
