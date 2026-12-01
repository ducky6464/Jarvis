# JARVIS Android v0.9.3

Native Android assistant built with Kotlin and Jetpack Compose. GitHub Actions builds a debug APK on every push to `main`.

## Implemented features

- Native chat UI, push-to-talk speech recognition, and spoken replies.
- Android command handling for Settings, installed apps, YouTube search, web search, alarms, timers, reminders, media volume, brightness (with Android permission), and the Android file picker.
- Confirmation before sensitive supported actions. SMS opens the messaging composer for the user to review; it is never sent automatically.
- Safe on-device arithmetic with parentheses and operator precedence, without evaluating arbitrary code.
- Persistent on-device memory: save facts with `remember that ...`, list them with `what do you remember`, search them with `what do you remember about ...`, and remove entries with `forget memory ...`. Explicitly saying `forget all memories` clears the saved fact list.
- User-taught workflow notebook: `teach JARVIS a skill [name]: [steps]`; list notes with `show my skills`, open one with `show skill [name]`, and remove one with `forget skill [name]`. These are unverified notes, not executable or independently learned skills.
- Safe phrase shortcuts: `teach JARVIS phrase [trigger]: [command]`; list with `show my shortcuts`; remove with `forget phrase [trigger]`. Only low-risk app-opening, search, YouTube, time and date commands are accepted. This is a bounded shortcut system, not autonomous machine learning.\n- Short-term conversation context: the last eight turns are kept in app-process memory and sent to the on-device model when installed, or to the optional hosted model when no local model is installed. They are not written to disk and can be cleared with `clear conversation context`.
- Offline-first chat can run a locally downloaded Qwen3 0.6B 4-bit GGUF model through a CPU-only llama.cpp Android/JNI runtime. The model is downloaded separately (about 485 MB) into app-private storage and is not bundled in the APK.
- When the local model is installed, conversational prompts and recent chat history are processed on-device. The optional HTTPS backend is only used when the local model has not been installed.
- HTTPS-only backend URL validation. No provider key is embedded in the APK or source code.

## Offline AI model

- Model: Qwen3 0.6B, Q4_K_M GGUF.
- Runtime: llama.cpp compiled for Android with the NDK and called through JNI.
- Inference: CPU-only, with a conservative 1,024-token context and two threads for lower-memory devices.
- The model is downloaded on demand from Hugging Face and stored in the app-private `files/models` directory. It is not inside the APK.
- In JARVIS, open Settings and choose **Download offline AI**. The download is about 485 MB and requires internet only for the initial download. After it finishes, normal AI chat can run without internet.
- JARVIS uses the local model first whenever the model file is installed. It does not send those chat prompts to the optional cloud backend.
- The model is a small language model and is much less capable than ChatGPT. Actual speed and memory use must be measured on the target phone.

## Optional online AI

The optional online backend uses Google's Gemini Developer API with the `gemini-3.1-flash-lite` model. Google's current pricing page lists free input and output for this model on the Free tier. The free tier has rate limits and Google may use submitted prompts to improve its products. Do not send passwords, private identifiers, or sensitive personal information.

The Gemini API key is stored only as the backend secret `GEMINI_API_KEY`. Never put it in the Android app, Git repository, or a public website. Use a Google AI Studio project that has no paid billing account attached if you want to prevent paid API usage. When Gemini's free quota or rate limit is reached, the backend returns an error and does not switch to Cloudflare AI, OpenAI, or any paid provider. If the app has the offline Qwen model installed, it uses that local model instead.

To configure the backend, add `GEMINI_API_KEY` as a Cloudflare Worker secret. Optionally set `JARVIS_GEMINI_MODEL`; the default is `gemini-3.1-flash-lite`. The Worker health endpoint reports whether the Gemini key is configured.

## Current AI limitations

JARVIS uses a small existing open model for offline chat, not a foundation model trained by this project. Its answers may be less accurate than larger assistants and generation may be slow on older phones. It does not independently train itself, conduct autonomous web research, or execute arbitrary learned workflows. The optional Cloudflare Worker is separate from the offline model and requires its own provider configuration.

## Install the debug APK

1. Open the repository's **Releases** page.
2. Open the newest JARVIS prerelease.
3. Download `app-debug.apk`.

The repository is private, so sign in to GitHub with an account that has repository access. This is a debug/test APK, not a production-signed release.

## Backend

Default Worker URL:

https://jarvis-assistant-api.duckbahaduri.workers.dev

Health endpoint:

https://jarvis-assistant-api.duckbahaduri.workers.dev/health

The health endpoint reports whether a provider is configured. A healthy Worker does not necessarily mean its language model is configured or that an AI response can be generated.

## Not implemented or not verified

- JARVIS uses an existing small open model; this project does not train its own foundation model or provide ChatGPT-level reasoning.
- No built-in search engine or source-verification pipeline; web search opens the user's browser.
- No autonomous skill execution or self-modifying code.
- No true always-listening "Hey JARVIS" wake-word engine.
- Default Android assistant handoff and lock-screen behavior have not been physically tested on the target phone.
- No physical-device test has been performed. A successful CI build proves compilation in GitHub Actions, not correct behavior on the Moto G Pure.
- Reminder delivery can depend on Android permissions and power management.

JARVIS does not silently collect private phone data. Notification access is optional and requires explicit Android permission. It does not bypass Android security, silently send messages, make purchases, or delete files without an explicit user command.
