from pathlib import Path

SERVICE = Path("app/src/main/java/com/jarvis/assistant/JarvisWakeWordService.kt")
MANIFEST = Path("app/src/main/AndroidManifest.xml")
WORKFLOW = Path(".github/workflows/android.yml")

service = SERVICE.read_text(encoding="utf-8")
manifest = MANIFEST.read_text(encoding="utf-8")
workflow = WORKFLOW.read_text(encoding="utf-8")

checks = {
    "single local keyword spotter": "private var spotter: KeywordSpotter? = null" in service
    and "verifierSpotter" not in service,
    "Sherpa streaming result is reset": "model.reset(keywordStream)" in service,
    "phrase boost and threshold constants": "KEYWORD_BOOST = 2.0f" in service
    and "KEYWORD_THRESHOLD = 0.20f" in service,
    "spotter uses configured boost and threshold": "keywordsScore = KEYWORD_BOOST" in service
    and "keywordsThreshold = KEYWORD_THRESHOLD" in service,
    "continuous CPU wake lock acquired and released": "PARTIAL_WAKE_LOCK" in service
    and "acquireCpuWakeLock()" in service
    and "releaseCpuWakeLock()" in service,
    "Android wake lock permission declared": 'android.permission.WAKE_LOCK' in manifest,
    "CI phrase includes explicit boost and threshold": "HEY JARVIS :2.0 #0.2" in workflow,
    "CI validates phrase boost and threshold": "grep -Fq ':2.0 #0.2'" in workflow,
}

for name, passed in checks.items():
    print(f'{"PASS" if passed else "FAIL"}: {name}')

failed = [name for name, passed in checks.items() if not passed]
if failed:
    raise SystemExit("Wake-word contract verification failed: " + "; ".join(failed))

print(f"All {len(checks)} JARVIS wake-word contract checks passed.")
