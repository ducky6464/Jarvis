# JARVIS Android v0.9.1

Native Android assistant built with Kotlin and Jetpack Compose. GitHub Actions builds a debug APK on every push to `main`.

## Implemented features

- Native chat UI, push-to-talk speech recognition, and spoken replies.
- Android command handling for Settings, installed apps, YouTube search, web search, alarms, timers, reminders, media volume, brightness (with Android permission), and the Android file picker.
- Confirmation before sensitive supported actions. SMS opens the messaging composer for the user to review; it is never sent automatically.
- Safe on-device arithmetic with parentheses and operator precedence, without evaluating arbitrary code.
- Persistent on-device memory: save facts with `remember that ...`, list them with `what do you remember`, search them with `what do you remember about ...`, and remove entries with `forget memory ...`. Explicitly saying `forget all memories` clears the saved fact list.
- User-taught workflow notebook: `teach JARVIS a skill [name]: [steps]`; list notes with `show my skills`, open one with `show skill [name]`, and remove one with `forget skill [name]`. These are unverified notes, not executable or independently learned skills.\n- Safe phrase shortcuts: `teach JARVIS phrase [trigger]: [command]`; list with `show my shortcuts`; remove with `forget phrase [trigger]`. Only low-risk app-opening, search, YouTube, time and date commands are accepted. This is a bounded shortcut system, not autonomous machine learning.\n- Short-term conversation context: the last eight turns are kept in app-process memory and sent to the hosted model for follow-up understanding. They are not written to disk and can be cleared with `clear conversation context`.
- Online chat attempts the configured HTTPS backend on a background thread. Supported local commands and memory remain available if the backend is unavailable.
- HTTPS-only backend URL validation. No provider key is embedded in the APK or source code.

## Online AI providers

The Cloudflare Worker now requests schema-constrained JSON from Workers AI and correctly handles both object and text response forms. Automated tests cover both response forms and the missing-provider case. It supports two server-side paths:
1. **Cloudflare Workers AI binding** named `AI` (preferred when configured). This does not require an OpenAI API key in the app. The account owner must configure the binding in Cloudflare and check applicable usage limits or charges.
2. Optional OpenAI Responses API fallback using the `OPENAI_API_KEY` Worker secret.

To configure Workers AI with Wrangler, use `backend/wrangler.toml` and deploy from the repository root with:

```sh
npx wrangler deploy --config backend/wrangler.toml
```

The default model is `@cf/meta/llama-3.1-8b-instruct-fast`; override it with the Worker variable `JARVIS_AI_MODEL`. Confirm model availability and pricing in Cloudflare's current catalog before changing it. The model is hosted inference, not a foundation model trained by this project. Do not place API keys in Android source, GitHub files, or chat. A parent or guardian should handle any account or billing setup.

## Current AI limitations

This is a functional assistant foundation, not a ChatGPT-level independent AI. The local brain is deterministic command handling, persistent memory, a workflow notebook, and arithmetic. It is not a trained large language model and cannot independently train itself, conduct autonomous web research, or safely execute arbitrary learned workflows.

Workers AI adds an optional hosted language model, but it does not make the model owned or trained by this project. Advanced model answers depend on a correctly configured provider, internet access, account availability, and provider limits.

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

- No first-party trained foundation model or independent ChatGPT-level reasoning.
- No built-in search engine or source-verification pipeline; web search opens the user's browser.
- No autonomous skill execution or self-modifying code.
- No true always-listening "Hey JARVIS" wake-word engine.
- Default Android assistant handoff and lock-screen behavior have not been physically tested on the target phone.
- No physical-device test has been performed. A successful CI build proves compilation in GitHub Actions, not correct behavior on the Moto G Pure.
- Reminder delivery can depend on Android permissions and power management.

JARVIS does not silently collect private phone data. Notification access is optional and requires explicit Android permission. It does not bypass Android security, silently send messages, make purchases, or delete files without an explicit user command.
