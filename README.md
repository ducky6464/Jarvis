# JARVIS Android v0.7.1

Native Android assistant built with Kotlin and Jetpack Compose. GitHub Actions builds a debug APK on every push to `main`.

## Current features

- Native chat UI, push-to-talk speech recognition, and spoken replies.
- Android command handling for Settings, installed apps, YouTube, web search, alarms, timers, reminders, volume, brightness (with Android permission), and file picker.
- Confirmation before sensitive supported actions. SMS opens the messaging composer for the user to review; it is never sent automatically.
- Safe on-device arithmetic: basic expressions with parentheses and operator precedence, without evaluating arbitrary code.\n- On-device persistent memory: save facts with `remember that ...`, list them with `what do you remember`, and remove matching entries with `forget memory ...`.
- User-taught skill notebook: `teach JARVIS a skill [name]: [steps]`; list entries with `show my skills`. These are saved as **unverified notes**, not executable or independently learned skills.
- Online chat attempts the configured HTTPS backend on a background thread. If it is unavailable, supported local commands and memory features remain available.
- HTTPS-only backend URL validation. No API key is embedded in the APK or source code.

## Important AI limitations

This release is a foundation, not a ChatGPT-level independent AI. The on-device component is deterministic command handling plus persistent memory and a skill notebook. It is **not** a trained large language model and cannot independently research, reason broadly, train itself, or safely execute arbitrary learned workflows.

The current Cloudflare Worker and Node backend still use an optional OpenAI Responses API adapter. The Worker currently has no provider secret configured, so advanced online language-model responses will not work until a server operator configures an approved provider. API usage may cost money separately from a ChatGPT subscription. A parent or guardian should handle any account or billing setup.

No provider key belongs in Android source, GitHub files, or chat. Never share private keys.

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

The health endpoint reports whether a provider secret is configured. A healthy Worker does not necessarily mean its language model is configured or that an AI response can be generated.

## Not implemented or not verified

- No first-party trained foundation model or independent ChatGPT-level reasoning.
- No built-in web research/search provider in the brain.
- No autonomous skill execution or self-modifying code.
- No true always-listening "Hey JARVIS" wake-word engine.
- Default Android assistant handoff and lock-screen behavior have not been physically tested on the target phone.
- No physical-device test has been performed. A successful CI build only proves the project compiled in GitHub Actions.
- Reminder delivery can depend on Android permissions and power management.

JARVIS does not silently collect private phone data. Notification access is optional and requires the user's explicit Android permission. It does not bypass Android security, silently send messages, make purchases, or delete files.
