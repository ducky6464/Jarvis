# JARVIS Android v0.10.0

JARVIS is a Kotlin + Jetpack Compose Android assistant with a lightweight chat app, a futuristic home dashboard, local phone commands, on-device memory, speech input, and optional spoken replies.

GitHub Actions builds a debug APK on pushes to `main`. The Android app is pure Kotlin/Java and does not bundle a native LLM runtime, so it does not depend on the phone's CPU being able to run a large language model.

## AI chat

- **Provider:** Cloudflare Workers AI through the existing `jarvis-assistant-api` Worker.
- **Model:** `@cf/ibm-granite/granite-4.0-h-micro`.
- **API key:** no provider API key is stored in the APK; the Worker uses its Cloudflare AI binding.
- **Free allowance:** Cloudflare currently includes 10,000 AI Neurons per day. On the Workers Free plan, requests stop after the free daily allowance is used and resume after the reset. Do not upgrade the account or add paid billing for JARVIS.
- **Network:** internet is required for AI chat. Local phone commands and saved on-device memory remain available without the AI service.
- **Guardrails:** the Worker validates request sizes, limits requests per IP, keeps only a short recent conversation window, and has no paid-provider fallback.

The free allowance is limited and may change if Cloudflare changes its pricing or terms. It is not unlimited usage.

## App experience

- Futuristic JARVIS home dashboard with a rotating cyan core.
- Dark navy chat screen with blue message bubbles and a cloud-AI status label.
- Separate microphone input and manual speaker buttons. Typed replies are not spoken automatically.
- Settings panel with AI provider status, app-connection information, Android assistant options, and privacy notes.
- ChatGPT account/subscription linking is not implemented. A ChatGPT subscription is separate from OpenAI API access.
- YouTube can be opened and searched through supported Android commands. Gmail, Calendar, and Spotify account linking are not implemented yet.

## Android assistant features

- Push-to-talk speech recognition and manual text-to-speech.
- Open Android Settings, installed apps, and YouTube.
- Search the web or YouTube in the browser/app.
- Set alarms, timers, and reminders.
- Adjust media volume and brightness (with Android permission).
- Open the Android file picker.
- Confirm sensitive supported actions before they run. SMS opens the messaging composer for review; it is never sent automatically.
- Persistent on-device memory: `remember that ...`, `what do you remember`, `what do you remember about ...`, `forget memory ...`, and `forget all memories`.
- User-taught workflow notes and safe phrase shortcuts. These are saved notes and mappings, not autonomous skill execution.

## Privacy

Messages and the recent conversation context are sent over HTTPS to Cloudflare Workers AI to generate cloud replies. JARVIS does not save a cloud chat history. Saved facts and workflow notes are stored locally on the device. Microphone recognition may be handled by Android's selected speech-recognition provider and is subject to that provider's privacy policy. Notification access is optional and requires explicit Android permission.

## Install the debug APK

1. Open the repository's **Releases** page.
2. Open the newest JARVIS prerelease.
3. Download `app-debug.apk`.

The repository is private, so sign in to GitHub with an account that has repository access. This is an automated debug/test APK, not a production-signed release.

## Verification notes

- Backend unit tests run in GitHub Actions.
- A successful Android CI build proves compilation in GitHub Actions, not correct behavior on the Moto G Pure.
- The latest cloud chat build still needs a real-device installation and chat test.
- Android assistant role, wake-word behavior, and background reminder delivery depend on Android permissions and have not all been physically tested.
