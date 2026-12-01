# JARVIS Android v0.9.10

Native Android assistant built with Kotlin and Jetpack Compose. GitHub Actions builds a debug APK on pushes to `main`.

## On-device AI

- **Runtime:** Google LiteRT-LM Android Kotlin API (`litertlm-android:0.19.1`).
- **Model:** Qwen3 0.6B INT4, no-think LiteRT-LM artifact: `qwen3_0.6b_nothink_q4_block32_ekv1280.litertlm`.
- **Model source:** `litert-community/Qwen3-0.6B-int4` on Hugging Face.
- **Download size:** approximately 329 MiB (about 347 MB as listed by the repository).
- **Execution:** LiteRT-LM CPU backend.
- **Cloud AI:** no API key, account, hosted inference provider, or chat backend is required.
- **Internet:** used only to download the model. Once downloaded, text chat inference runs locally.

Open JARVIS, enter the chat, open **Settings**, and select **Download on-device AI**. Wait for both the download and model initialization to finish. The model file is kept in the app's private storage and is not included in the APK. It can be removed from the same Settings panel.

The no-think model variant is selected because its model card reports shorter, direct responses and roughly twice the CPU decoding speed compared with the thinking-enabled variant. Thinking is disabled, so it is less suitable for complex multi-step reasoning. INT4 quantization also trades some response quality for a smaller model.

## Hardware expectations

The model is small enough to be considered for phones, but it is still a 0.6B-parameter model and needs substantial working memory. The published CPU benchmark and memory measurements were taken on a Samsung Galaxy S26, not a Moto G Pure. Performance, startup time, and memory pressure on the Moto G Pure have **not** been measured. The app uses CPU mode for compatibility; do not assume the phone will match the published benchmark.

## Features

- Native chat UI, push-to-talk speech recognition, and spoken replies.
- On-device AI chat using LiteRT-LM.
- Android command handling for Settings, installed apps, YouTube search, web search, alarms, timers, reminders, media volume, brightness (with Android permission), and the Android file picker.
- Confirmation before sensitive supported actions. SMS opens the messaging composer for the user to review; it is never sent automatically.
- Persistent on-device memory: save facts with `remember that ...`, list them with `what do you remember`, search them with `what do you remember about ...`, and remove entries with `forget memory ...`. `forget all memories` clears the saved fact list.
- User-taught workflow notebook: `teach JARVIS a skill [name]: [steps]`; list notes with `show my skills`, open one with `show skill [name]`, and remove one with `forget skill [name]`. These are notes, not executable or independently learned skills.
- Safe phrase shortcuts: `teach JARVIS phrase [trigger]: [command]`; list with `show my shortcuts`; remove with `forget phrase [trigger]`. Only low-risk app-opening, search, YouTube, time and date commands are accepted.
- Short-term model conversation context can be cleared with `clear conversation context`.

## Privacy notes

Typed chat prompts are passed to the local LiteRT-LM engine and are not sent to a hosted AI service. The internet permission is used for model download. Android's system speech-recognition provider may process microphone audio according to that provider's own behavior and privacy policy. Notification access is optional and requires explicit Android permission.

## Install the debug APK

1. Open the repository's **Releases** page.
2. Open the newest JARVIS prerelease.
3. Download `app-debug.apk`.

The repository is private, so sign in to GitHub with an account that has repository access. This is an automated debug/test APK, not a production-signed release.

## Not implemented or not verified

- No physical-device test has been performed on the Moto G Pure. A successful CI build proves compilation in GitHub Actions, not correct model loading or performance on the phone.
- The model may be slow or memory-constrained on older phones. Android may terminate the app under memory pressure.
- No built-in live web search or source-verification pipeline; web search opens the user's browser.
- No autonomous skill execution or self-modifying code.
- No true always-listening wake-word engine.
- Default Android assistant handoff and lock-screen behavior have not been physically tested.
- Reminder delivery can depend on Android permissions and power management.

JARVIS does not bypass Android security, silently send messages, make purchases, or delete files without an explicit user command.
