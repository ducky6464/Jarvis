# JARVIS Android v0.9.9

Native Android assistant built with Kotlin and Jetpack Compose. GitHub Actions builds a debug APK on every push to `main`.

## AI engine

- **Runtime:** Google LiteRT-LM Android Kotlin API, version 0.19.1.
- **Model:** Qwen3 0.6B, dynamic INT4 LiteRT-LM format.
- **Model download:** about 328 MiB. The model is downloaded separately into app-private storage and is not bundled in the APK.
- **Execution:** CPU backend. JARVIS does not require an API key, account, hosted AI provider, or cloud inference service.
- **Internet:** required only for the initial model download. Once installed, text chat inference runs locally.
- **Memory:** LiteRT-LM maintains the current conversation in memory. Use `clear conversation context` to start a fresh conversation.

Open JARVIS Settings and choose **Download on-device AI**. Wait for the download and model initialization to finish. The first model load can take several seconds. The model is small and will not match the reasoning quality of a large cloud model.

The model card reports CPU and GPU support for this artifact with LiteRT-LM 0.19.0 or newer. JARVIS uses CPU mode for compatibility. The model card's device benchmarks are from newer phones, not the Moto G Pure, so performance and memory use on that phone remain unverified.

## Features

- Native chat UI, push-to-talk speech recognition, and spoken replies.
- On-device AI chat using LiteRT-LM.
- Android command handling for Settings, installed apps, YouTube search, web search, alarms, timers, reminders, media volume, brightness (with Android permission), and the Android file picker.
- Confirmation before sensitive supported actions. SMS opens the messaging composer for the user to review; it is never sent automatically.
- Safe on-device arithmetic with parentheses and operator precedence, without evaluating arbitrary code.
- Persistent on-device memory: save facts with `remember that ...`, list them with `what do you remember`, search them with `what do you remember about ...`, and remove entries with `forget memory ...`. Explicitly saying `forget all memories` clears the saved fact list.
- User-taught workflow notebook: `teach JARVIS a skill [name]: [steps]`; list notes with `show my skills`, open one with `show skill [name]`, and remove one with `forget skill [name]`. These are unverified notes, not executable or independently learned skills.
- Safe phrase shortcuts: `teach JARVIS phrase [trigger]: [command]`; list with `show my shortcuts`; remove with `forget phrase [trigger]`. Only low-risk app-opening, search, YouTube, time and date commands are accepted.
- Short-term conversation context can be cleared with `clear conversation context`.

## Privacy notes

JARVIS does not send typed chat prompts to a hosted AI service. The internet permission is used to download the model. Android's system speech-recognition provider may process microphone audio according to that provider's own behavior and privacy policy. Notification access is optional and requires explicit Android permission.

## Install the debug APK

1. Open the repository's **Releases** page.
2. Open the newest JARVIS prerelease.
3. Download `app-debug.apk`.

The repository is private, so sign in to GitHub with an account that has repository access. This is a debug/test APK, not a production-signed release.

## Not implemented or not verified

- No physical-device test has been performed on the Moto G Pure. A successful CI build proves compilation in GitHub Actions, not correct model loading or performance on the phone.
- Model initialization and inference may be slow or memory-constrained on older phones. If Android terminates the app under memory pressure, a smaller model or shorter context may be needed.
- No built-in search engine or source-verification pipeline; web search opens the user's browser.
- No autonomous skill execution or self-modifying code.
- No true always-listening "Hey JARVIS" wake-word engine.
- Default Android assistant handoff and lock-screen behavior have not been physically tested.
- Reminder delivery can depend on Android permissions and power management.

JARVIS does not bypass Android security, silently send messages, make purchases, or delete files without an explicit user command.
