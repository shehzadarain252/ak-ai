# AK AI — Android AI Voice Assistant

A complete, functional Android voice assistant. Dark purple/blue glowing
orb, live waveform, chat history, and a real offline command engine —
open apps, call contacts, WhatsApp, SMS, alarms, reminders, weather,
web search, and date/time — all working with **no API key**. General
questions are answered by Gemini through the small backend proxy in
`backend/` (optional; the app says so plainly when it is not set up).

**No login, no account.** The app opens straight into the assistant.

- App name: **AK AI**
- Package: `com.akai.app`
- Version: **1.0.0** (version code 1)
- Kotlin + Jetpack Compose (Material 3), minSdk 26, targetSdk 34
- Design: dark theme, blue/purple glowing animated orb, large mic button,
  live waveform, LISTENING / PROCESSING / SPEAKING indicators

## Project layout

```
ak-ai/
├── app/                        # Android app (Kotlin + Compose)
│   └── src/main/
│       ├── AndroidManifest.xml # all permissions + wake-word service
│       └── java/com/akai/app/
│           ├── MainActivity.kt          # nav + permission dialogs
│           ├── ui/
│           │   ├── AssistantViewModel.kt# state machine: voice → engine → TTS
│           │   ├── theme/Theme.kt       # dark purple/blue theme
│           │   ├── components/Orb.kt    # glowing orb + waveform
│           │   └── screens/             # Assistant, Settings, Permissions
│           ├── voice/
│           │   ├── SpeechManager.kt     # SpeechRecognizer wrapper
│           │   ├── TtsManager.kt        # TextToSpeech wrapper
│           │   └── WakeWordService.kt   # "Hey AK" foreground listener
│           ├── engine/
│           │   ├── CommandEngine.kt     # offline command parser + executor
│           │   ├── AppLauncher.kt       # open apps by name (+ Play Store fallback)
│           │   ├── ContactHelper.kt     # ContactsContract lookup
│           │   └── NumberParser.kt      # spoken numbers / times / durations
│           └── data/
│               ├── SettingsStore.kt     # DataStore settings
│               ├── WeatherApi.kt        # Open-Meteo (keyless)
│               ├── BackendApi.kt        # Gemini backend client
│               ├── ReminderStore.kt     # on-device reminders
│               └── ChatStore.kt         # optional chat persistence
├── backend/                    # Gemini proxy (Node.js + Express)
├── .github/workflows/          # GitHub Actions APK build (no wrapper)
├── README.md
└── FEATURES.md                 # what works offline vs with the backend
```

## Build

### Android Studio (recommended)

1. Open Android Studio → **Open** → select the `ak-ai` folder.
2. Let Gradle sync (AGP 8.5.2, Gradle 8.7, JDK 17).
3. **Build → Build App Bundle(s) / APK(s) → Build APK(s)**,
   or Run on a connected phone (API 26+).
4. Install the APK from `app/build/outputs/apk/debug/app-debug.apk`.

### GitHub Actions (cloud build — same proven pattern as FinCalc/EduMind)

This project has **no Gradle wrapper** on purpose: local Gradle builds
are blocked in this environment (Java TCP is restricted), so CI installs
Gradle 8.7 itself and runs the plain `gradle` command.

1. Push the project to a GitHub repo.
2. Repo → **Actions** → **Build APK** → **Run workflow** (or push to main).
3. Download the `ak-ai-debug-apk` artifact and install it on the phone.
4. For a **signed release APK**, add these repo secrets first
   (Settings → Secrets and variables → Actions):
   `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`.
   Without them the release job is skipped automatically and only the
   debug APK is built. See "Release signing" below.

### Release signing

```bash
# Create a keystore once (keep it OUT of the repo):
keytool -genkeypair -v -keystore release.keystore -alias akai \
  -keyalg RSA -keysize 2048 -validity 10000
# Then base64 it for the GitHub secret:
base64 -w0 release.keystore   # Linux
# KEYSTORE_BASE64 = that output; KEYSTORE_PASSWORD / KEY_ALIAS / KEY_PASSWORD
# = the values you chose. Never commit the keystore or these values.
```

## First run

1. Open **AK AI**. Tap the microphone and allow the **Microphone**
   permission — the core feature needs it.
2. Speak a command, e.g. **"what time is it"** or **"open YouTube"**.
   The orb pulses, the waveform moves, and the answer is spoken aloud
   and shown in the chat.
3. Other permissions (contacts, phone, SMS, camera) are asked only when
   the feature that needs them is used, and each can be managed on the
   **Permissions** screen (shield icon, top right).

## AI chat (optional, needs the backend)

Without a backend, AK AI answers only from its offline engine and says
so plainly — it never fakes an AI answer.

1. Deploy `backend/` (free Render tier — steps in `backend/README.md`).
2. In the app → **Settings → Backend URL** → paste the Render URL →
   **Save** → **Test**. It should say "Backend reachable, Gemini AI is
   configured."
3. Now ask general questions ("Who wrote Hamlet?", "Explain black holes
   simply") and Gemini answers through your backend.

## Testing instructions

Speak (or type) each command and check the expected result. The typed
input box under the chat runs the exact same pipeline as voice, so you
can test without a microphone.

| Say | Expected result |
| --- | --- |
| "What time is it" | Speaks and shows the current time |
| "What is the date today" | Speaks and shows today's date |
| "Open YouTube" | YouTube opens (if installed) |
| "Open WhatsApp" | WhatsApp opens (if installed) |
| "Open an app that isn't installed" | Says it is not installed; offers nothing fake |
| "Call Sara" | Asks "Call Sara at …?" — tap **Yes** to dial |
| "Call 0300 1234567" | Asks to confirm the number, then dials |
| "WhatsApp Sara" | Asks what to say → dictate → reads it back → **Yes** opens WhatsApp with the text prefilled (you tap Send in WhatsApp) |
| "Text Sara hello" | Reads the message back → **Yes** sends the SMS |
| "Set alarm for 7 am" | Alarm is set (Clock app confirms) |
| "Set timer for 10 minutes" | Timer is set |
| "Remind me to drink water in 20 minutes" | Reminder saved + timer set; listed in Settings → Reminders |
| "Weather in Lahore" | Speaks temperature + conditions (needs internet) |
| "Weather" | Uses the last city, or asks which city |
| "Search for best biryani recipe" | Opens the browser with Google results |
| "Volume up" / "Volume down" / "Mute" | Volume changes |
| "Flashlight on" / "Flashlight off" | Flashlight switches (asks camera permission first) |
| "What can you do" | Speaks the full capability list |
| "Who wrote Hamlet?" (no backend) | Says plainly that AI chat needs the backend |
| "Who wrote Hamlet?" (backend set) | Gemini answers through the backend |

Also test the failure paths: deny the microphone permission (the app
explains and points to the Permissions screen), turn off the internet
and ask for the weather (it says the weather service is unreachable),
and ask to open an app that is not installed (it says so).

## Permissions

| Permission | When asked | What breaks without it |
| --- | --- | --- |
| RECORD_AUDIO | First mic tap | Voice input (typing still works) |
| READ_CONTACTS | First call/message by name | Calling/messaging by name |
| CALL_PHONE | First confirmed call | Placing calls |
| SEND_SMS | First confirmed SMS | Sending SMS |
| CAMERA | First flashlight command | Flashlight only |
| POST_NOTIFICATIONS | Enabling "Hey AK" (Android 13+) | Wake-word notification |
| SET_ALARM | Install-time (normal) | Alarms/timers |

## Honesty rules (built into the code)

- **Never claims success on failure.** Every action reports its real
  result by voice and text. If an app is missing, a call cannot be
  placed, or the network is down, the assistant says so.
- **WhatsApp cannot be sent silently.** Android allows no app to send a
  WhatsApp message in the background. AK AI opens the chat with the
  message prefilled and tells the user to tap Send inside WhatsApp.
- **Calls and SMS always confirm first** (unless the user turns
  confirmation off in Settings).
- **No API keys in the APK.** Weather uses Open-Meteo (keyless). Gemini
  goes through the user's own backend; the key lives only in the
  backend's environment.
- **Wake word is a recognizer loop, not a hotword engine.** Android has
  no public hotword API. "Hey AK" keeps the speech recognizer running
  in a foreground service, uses more battery, and needs internet. It is
  off by default and stops the moment the toggle is switched off.
- **Auto-detect is best-effort.** Android's recognizer takes one
  language at a time. "Auto" uses the device locale first and falls
  back to US English. Pick a language in Settings for the best results.

## Phone numbers

For WhatsApp (`wa.me`), numbers must be international digits. A local
number starting with `0` is treated as Pakistani (`0` → `+92`). If your
contacts use another country code, store them with `+` and the full
country code (e.g. `+1 415 555 0132`).

## Known limitations

- Speech recognition needs internet (Android's recognizer is a cloud
  service) and the language must be installed/supported on the device.
- The wake-word service stops if the system kills it (battery
  optimisation); the toggle in Settings restarts it.
- "Hey AK" only hears the phrase while the phone is awake.
- Contact lookup matches by name; if several contacts share a name, the
  most-contacted one is used and the full name is read back before
  calling, so the user can cancel.
- Render's free tier sleeps after inactivity: the first AI answer after
  a pause can take 30–60 seconds.
