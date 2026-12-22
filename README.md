# JARVIS Android v0.31.0

JARVIS is a Kotlin + Jetpack Compose Android assistant with a lightweight chat app, a futuristic home dashboard, local phone commands, on-device memory, speech input, and optional spoken replies.

GitHub Actions builds a debug APK on pushes to `main`. The Android app is pure Kotlin/Java and does not bundle a native LLM runtime, so it does not depend on the phone's CPU being able to run a large language model.

## AI routing

JARVIS uses different AI systems for different jobs rather than forcing one model to do everything.

- **Chat and image understanding:** xKiro with `qwen/qwen3.8-omni-flash:free`.
- **Speech-to-text:** Cloudflare Workers AI Whisper large v3 turbo.
- **Text-to-speech:** xKiro's dedicated `xkiro-voice` model through the Worker. The API key stays on the server and is never shipped in the APK.
- **Image generation and editing:** the existing Cloudflare Workers AI FLUX models.
- **Translation:** handled by the multilingual Qwen chat model; a separate translation model can be evaluated later against real test phrases before changing this route.

The Worker is a secure proxy and keeps provider keys out of the Android app. The online xKiro voice falls back to Android's installed text-to-speech engine if it is unavailable. xKiro's current pricing documentation lists text-to-speech as having no extra charge, with input characters counted against the daily free-model allowance. No paid-model fallback is enabled.

Internet is required for cloud AI features. Local phone commands and saved on-device memory remain available without the AI services.

## App experience

- Futuristic JARVIS home dashboard with a rotating cyan core.
- Dark navy chat screen with blue message bubbles and a cloud-AI status label.
- Separate microphone input and manual speaker buttons. Typed replies are not spoken automatically.
- Settings panel with AI provider status, app-connection information, Android assistant options, voice speed/pitch controls, and privacy notes.
- ChatGPT account/subscription linking is not implemented. A ChatGPT subscription is separate from OpenAI API access.
- YouTube can be opened and searched through supported Android commands. Local Android calendar events can be read after permission is granted; Gmail and Spotify account linking are not implemented.

## Hey JARVIS wake-word engine (v0.31.0)

- Runs an English Zipformer keyword-spotting model locally on the phone. Standby microphone audio is not uploaded.
- Uses the documented per-keyword boosting score and trigger threshold for the exact "HEY JARVIS" phrase. CI verifies those values survive tokenization.
- Resets the streaming keyword detector immediately after each recognized phrase, as required by the Sherpa-ONNX streaming KWS API.
- Holds a partial CPU wake lock while the foreground wake-listener service is active so screen-off listening is less likely to be suspended. This uses additional battery; Android still controls microphone access and foreground-service behavior.
- A successful build verifies compilation and packaging, not recognition accuracy on every voice or physical phone. The wake phrase still requires real-device testing in quiet and noisy conditions.

## Android assistant features

- Push-to-talk speech recognition and manual text-to-speech.
- Predictive Assistant learns broad command categories and approximate time patterns locally. It does not store full command text or location.
- Multilingual AI replies follow the language of the user's message when possible. Set voice language with `set speech language to Farsi` or a BCP-47 tag such as `fa-IR`; speech input uses Whisper and spoken replies use xKiro's dedicated voice model, with Android TTS as backup.
- AI App Builder drafts an Android project outline and compact Kotlin + Jetpack Compose starter code in chat. It does not compile, install, or publish APKs.
- Music Intelligence searches music, drafts playlists, and can read song titles from supported media notifications when Notification Access is enabled. It does not continuously listen to music or identify songs acoustically.
- Detailed local self-diagnostics: `run diagnostics` checks app version, Android/device details, network capability, speech recognition, microphone permission, Android TTS fallback, Accessibility, Notification Access, camera, calendar, and modify-system-settings access. Each check reports PASS, PROBLEM, or OPTIONAL OFF with the exact finding and a suggested fix. The latest recorded app error is saved locally with its feature, stage, error type, sanitized message, and troubleshooting guidance, then shown in the next diagnostic report. Common DNS, timeout, TLS, permission, authentication, route, quota, and server errors receive more specific guidance. Cloud AI, Whisper, xKiro voice, image generation, and external connections are clearly marked as not tested by the local scan; run a real task to test those services. Diagnostics do not automatically change Android settings.
- Open Android Settings, installed apps, YouTube, and Snapchat profile links when a username is supplied.
- Optional Android Accessibility Service: tap visible text/buttons, enter text in the focused field, scroll up/down, go Back/Home/Recents, open notifications and quick settings, lock the phone, and open the system power menu.
- Accessibility control is opt-in and must be enabled manually in Android Settings. While enabled, it temporarily keeps visible text and a recent screenshot of the current non-JARVIS app in app memory so JARVIS can answer screen questions. Password and editable text fields are excluded from extracted text. This context is sent to the AI only when the user explicitly asks JARVIS about the screen; screenshots are not automatically saved to the gallery. It does not autonomously control apps.
- Lock and power-menu actions require confirmation. Android does not let a normal third-party app force a complete shutdown or reboot.
- Search YouTube or request an AI summary of live Wikipedia search snippets.
- Open Google Maps directions for a spoken or typed destination.
- Read clipboard text only when explicitly requested while JARVIS is open.
- Read recent notifications collected through optional Android Notification Access.
- Find the phone by playing its ringtone for up to 20 seconds while JARVIS is running.
- Daily briefing with date, time, recent notifications, and the next 24 hours of local calendar events after permission is granted.
- Live weather by city name through Open-Meteo.
- Create and run local routines with up to five safe app-opening/search steps; multi-step commands support the same restricted actions.
- Spoken replies use xKiro's `xkiro-voice` text-to-speech API through the existing Worker. The API key stays on the server, never in the APK.
- Android's installed text-to-speech engine remains as a backup if online speech is unavailable. Speech speed applies to xKiro; pitch applies to the Android backup.
- Set alarms, timers, and reminders.
- Adjust media volume and brightness (with Android permission).
- Summarize text, Markdown, CSV, JSON, HTML, XML, and DOCX files up to 24,000 characters.
- Confirm sensitive supported actions before they run. SMS opens the messaging composer for review; it is never sent automatically.
- Persistent on-device memory: `remember that ...`, `what do you remember`, `what do you remember about ...`, `forget memory ...`, and `forget all memories`.
- User-taught custom skills and routines can execute up to five safe app-opening and search steps. Sensitive and connected-device actions are blocked from automatic execution.
- Home Assistant control supports light and switch on/off actions after the user saves a local server URL and long-lived token in Settings. The token is encrypted with Android Keystore.
- PC control supports lock, volume up/down, mute/unmute, and status through the optional desktop companion in `desktop-companion/`. It accepts only an allow-list of commands and requires a shared secret.
- Daily briefing can read the next 24 hours of local Android calendar events after the user grants Calendar permission. Live weather works by city name through Open-Meteo. Live topic search uses Wikipedia search snippets and asks JARVIS AI to summarize them; it is not a general-purpose web crawler.
- File summarization supports up to 24,000 characters from plain text, Markdown, CSV, JSON, HTML, XML, and DOCX. PDF extraction and other binary office formats are not included.
- Emergency shortcuts open the dialer for 911 or a saved trusted contact. JARVIS never places calls automatically.
- Voice presets (Standard, Calm, Energetic) adjust speech speed and Android backup-voice pitch. They do not identify individual speakers. Automatic speaker identification is not supported by the standard Android speech-recognition API.
- User-taught custom skills can execute up to five safe app-opening and search steps. Sensitive actions and connected-device commands are not allowed inside automatic routines or skills.


## AI Developer Studio (v0.26.4)

- GitHub and Cloudflare API tokens can be connected from Settings -> Connections -> Open Developer Studio.
- Provider tokens are stored encrypted with Android Keystore. They are sent only to the matching provider API and are never put into xKiro prompts.
- GitHub integration can verify the account, list accessible repositories, create private repositories (subject to token permissions), inspect selected project files, and commit AI-generated text files to a new `jarvis/*` branch.
- Generated changes are shown in a review screen. JARVIS never writes these changes directly to the repository's default branch and does not merge them.
- Code generation uses the existing free xKiro Qwen model. It is limited to five text files per request and does not run shell commands, install packages, or execute generated code.
- Cloudflare integration requires an account-scoped API token and the 32-character Account ID. It verifies the token using the account token verification endpoint and lists Pages projects and Worker names in that account. Pages listing uses Cloudflare's default page size of 10.

- Direct Cloudflare Worker deployment, automatic Pages project creation, shell/build execution, and automatic pull-request merging are not included in this version.
- Recommended GitHub token permissions for an existing repository: Contents read/write and Metadata read-only, restricted to the repository. Repository creation can require additional account permissions.
- Recommended Cloudflare account-token permissions for the current resource browser: Pages Metadata Read (or Pages Read) and Workers Scripts Read (or Workers Content Read-Only). No write/deploy permissions are needed for the current Cloudflare read-only browser.
- Repository source selected for code generation (up to about 12,000 characters) and the user task are sent to xKiro through the JARVIS backend. GitHub and Cloudflare tokens remain local to the app and are sent only to their corresponding provider APIs.

## Optional PC companion

1. On the computer, install Python 3 if it is not already installed.
2. Create a random secret at least 20 characters long.
3. Run the companion from the repository:
   - Windows PowerShell: `$env:JARVIS_TOKEN = "your-random-secret"; python desktop-companion/jarvis_companion.py`
   - macOS/Linux: `JARVIS_TOKEN="your-random-secret" python3 desktop-companion/jarvis_companion.py`
4. Find the computer's private Wi-Fi/LAN IP address and enter `http://COMPUTER-IP:8765` plus the same secret in JARVIS Settings.
5. Keep the companion on a trusted private network. Do not expose port 8765 to the public internet. The app stores the shared secret encrypted with Android Keystore.

The companion does not run arbitrary shell commands. It only accepts lock, volume, mute, unmute, and status requests. The sample companion uses plain HTTP, so only use it on a trusted private Wi-Fi network and never expose it to the public internet. A Home Assistant HTTP URL also sends its token without transport encryption; use HTTPS when possible.

## Privacy

Messages, recent conversation context, selected document text, and requested images/screenshots are sent to Cloudflare Workers AI only when needed to answer the submitted request. JARVIS does not save a cloud chat history. Saved facts and workflow notes are stored locally on the device. Home Assistant and PC tokens, plus the trusted emergency number, are encrypted with Android Keystore. Microphone recognition may be handled by Android's selected speech-recognition provider and is subject to that provider's privacy policy. Notification access is optional and requires explicit Android permission.

## Install the debug APK

1. Open the repository's **Releases** page.
2. Open the newest JARVIS prerelease.
3. Download `app-debug.apk`.

The repository is private, so sign in to GitHub with an account that has repository access. This is an automated debug/test APK, not a production-signed release.

## Verification notes

- Backend unit tests run in GitHub Actions.
- A successful Android CI build proves compilation in GitHub Actions, not correct behavior on the Moto G Pure.
- The accessibility service and device controls compile in CI but still need real-device verification on the Moto G Pure. Snapchat profile links depend on Snapchat's current link handling and username availability.
- Android assistant role, wake-word behavior, and background reminder delivery depend on Android permissions and have not all been physically tested.
