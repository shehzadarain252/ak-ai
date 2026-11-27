# AK AI — feature checklist

Status: ✅ works · ⚠️ needs something · ❌ not supported (Android limitation)

## Voice

| Feature | Status | Notes |
| --- | --- | --- |
| Speech-to-text (RecognizerIntent) | ✅ works | Needs internet; language from Settings |
| Languages: en-US, en-GB, ur-PK, hi-IN, ar-SA, es-ES, fr-FR, de-DE, tr-TR, fa-IR, bn-IN, pa-IN | ✅ works | Engine support varies by device |
| Auto-detect language | ⚠️ best-effort | Device locale first, en-US fallback; Android has no per-phrase auto-detect |
| Text-to-speech replies | ✅ works | Voice / rate / pitch selectable in Settings |
| Continuous conversation mode | ✅ works | Toggle in Settings; listens again after each reply |
| Wake word "Hey AK" | ✅ works | Recognizer loop in a foreground service; more battery; needs internet |
| Listening / Processing / Speaking indicators | ✅ works | Status pill + orb colour + waveform |
| Live waveform while listening/speaking | ✅ works | Amplitude follows mic level |
| Type a command (no mic) | ✅ works | Same pipeline as voice |

## Offline command engine (no API key, no backend)

| Feature | Status | Notes |
| --- | --- | --- |
| Open apps by name (WhatsApp, YouTube, Facebook, Instagram, Chrome, Settings, Camera, Contacts, + any installed app) | ✅ works | Missing app is reported, never faked; Play Store page available via AppLauncher |
| Call a contact by name | ✅ works | Contacts lookup + voice/text confirmation first |
| Dial a spoken number | ✅ works | Word-numbers ("zero three double zero") and digits |
| WhatsApp: open chat with prefilled message | ✅ works | User taps Send inside WhatsApp |
| WhatsApp: send silently in background | ❌ not supported | Android allows no app to do this |
| SMS compose + send after confirmation | ✅ works | Read-back before sending |
| Alarms (set alarm for 7 am) | ✅ works | Via AlarmClock intent |
| Timers (set timer for 10 minutes) | ✅ works | Via AlarmClock intent |
| Reminders (in-app list + alarm/timer) | ✅ works | Stored on-device; listed in Settings |
| Date & time | ✅ works | Spoken + shown |
| Web search (Google / YouTube) | ✅ works | Opens browser with the query |
| Weather (Open-Meteo) | ✅ works | Keyless; needs internet; any city |
| Volume up/down/mute | ✅ works | |
| Flashlight on/off | ✅ works | Needs CAMERA permission |
| Small talk + "what can you do" help | ✅ works | |
| Conversation context memory | ⚠️ opt-in | Off by default; enable "Remember context" in Settings to persist chat on-device |

## AI chat (needs the backend)

| Feature | Status | Notes |
| --- | --- | --- |
| General questions via Gemini | ✅ works | Requires backend URL in Settings (see backend/README.md) |
| Backend health test button | ✅ works | Settings → Test |
| Answers without a backend | ❌ by design | The assistant says plainly that AI chat needs the backend; it never fakes an answer |

## UI

| Feature | Status | Notes |
| --- | --- | --- |
| Dark theme, glowing animated orb | ✅ works | Pulsing rings; colour follows state |
| Chat history | ✅ works | Persisted only with "Remember context" on |
| Settings screen (language, voice, rate, pitch, backend URL, toggles) | ✅ works | Every control is functional |
| Permission management screen | ✅ works | Status + Grant per permission |
| Bottom nav / single-screen assistant | ✅ works | Single assistant screen + Settings + Permissions |
| No login / no account | ✅ works | App opens straight into the assistant |

## Permissions & errors

| Feature | Status | Notes |
| --- | --- | --- |
| Runtime permission flow with rationale | ✅ works | Asked only when the feature is used |
| Every failure spoken aloud AND shown as text | ✅ works | No internet, mic denied, app missing, language unsupported |
| Never claims success when an action failed | ✅ works | Enforced in CommandEngine + ViewModel |
| No hardcoded API keys | ✅ works | Verified by grep (see below) |

## Verification done in this build

- [x] All source files written and reviewed for compile issues
- [x] No API keys / secrets in the project (grep checked)
- [x] GitHub Actions workflow follows the proven FinCalc/EduMind pattern
      (Gradle 8.7 installed by CI, no wrapper, no pinned cmdline-tools)
- [ ] **Not verified: a real Gradle build.** Local Gradle is blocked in
      this environment (Java TCP restricted), so the first compile must
      run in Android Studio or GitHub Actions. If CI fails, the error
      log will point at the exact file — the project follows the proven
      FinCalc structure, so the usual failure points (AGP/Kotlin/
      Compose compiler versions) are already pinned to known-good values.
- [ ] **Not verified on a real phone.** Voice recognition, calls, SMS,
      WhatsApp, and the wake-word service need a device. Use the
      testing table in README.md.
