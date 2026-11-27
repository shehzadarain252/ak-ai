package com.akai.app.engine

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.provider.AlarmClock
import android.telephony.SmsManager
import androidx.core.content.ContextCompat
import com.akai.app.data.PendingAction
import com.akai.app.data.Reminder
import com.akai.app.data.ReminderStore
import com.akai.app.data.SettingsStore
import com.akai.app.data.WeatherRepository
import kotlinx.coroutines.flow.first
import java.net.URLEncoder
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** What the engine decided for one user turn. */
sealed interface EngineOutcome {
    /** Say (and show) this text. */
    data class Reply(val text: String) : EngineOutcome

    /** Ask the user to confirm first; [pending] runs only on "yes". */
    data class Confirm(val prompt: String, val pending: PendingAction) : EngineOutcome

    /** Not an offline command — hand it to the AI backend (if configured). */
    data class AskAi(val question: String) : EngineOutcome

    /**
     * A runtime permission is missing. The UI asks for it; when granted,
     * [retryCommand] is re-run (or [retryPending] is executed).
     */
    data class RequestPermission(
        val permission: String,
        val rationale: String,
        val retryCommand: String? = null,
        val retryPending: PendingAction? = null
    ) : EngineOutcome
}

/**
 * The offline command engine — the core of AK AI. It works with NO api
 * key and NO internet for everything except weather and web search.
 *
 * Rules it follows (see README "Honesty rules"):
 *  - It never claims an action succeeded when it failed.
 *  - Calls and SMS always ask first (unless the user turns confirmation
 *    off in Settings).
 *  - WhatsApp only OPENS a prefilled chat — the user taps Send inside
 *    WhatsApp. The assistant says exactly that.
 */
class CommandEngine(
    private val context: Context,
    private val settings: SettingsStore,
    private val weatherRepository: WeatherRepository,
    private val reminderStore: ReminderStore
) {

    /** True when the user speaks Urdu — replies use Roman Urdu then. */
    private var urdu = false

    /** Pick the reply text for the user's language (Roman Urdu / English). */
    private fun t(en: String, ur: String): String = if (urdu) ur else en

    // ------------------------------------------------------------------
    // Entry point
    // ------------------------------------------------------------------

    suspend fun handle(rawText: String, pending: PendingAction?): EngineOutcome {
        // Resolve the reply language once per turn ("auto" = device locale).
        val tag = settings.language.first()
        urdu = when {
            tag.startsWith("ur", ignoreCase = true) -> true
            tag == "auto" -> Locale.getDefault().language == "ur"
            else -> false
        }
        return try {
            handleInner(rawText, pending)
        } catch (_: ContactPermissionMissingException) {
            // Contacts permission is missing: ask for it, then re-run the
            // same command once it is granted (see AssistantViewModel).
            EngineOutcome.RequestPermission(
                permission = Manifest.permission.READ_CONTACTS,
                rationale = t(
                    "AK AI needs access to your contacts to find who you mean.",
                    "Contacts dekhne ki permission chahiye taaki main naam se dhoond sakun."
                ),
                retryCommand = rawText
            )
        }
    }

    private suspend fun handleInner(rawText: String, pending: PendingAction?): EngineOutcome {
        val text = normalize(rawText)
        if (text.isBlank()) return EngineOutcome.Reply(
            t("I didn't hear anything. Please try again.", "Maine kuch nahi suna. Dobara koshish karo.")
        )

        // A confirmation or a compose flow is waiting — handle it first.
        if (pending != null) {
            val outcome = handlePending(text, pending)
            if (outcome != null) return outcome
            // Not a yes/no/cancel: fall through and treat as a new command.
        }

        if (isCancel(text)) return EngineOutcome.Reply(t("Okay, cancelled.", "Theek hai, cancel kar diya."))
        if (isGreeting(text)) return EngineOutcome.Reply(greetingReply())
        if (isHelp(text)) return EngineOutcome.Reply(t(HELP_TEXT, HELP_TEXT_UR))
        if (isWhoAreYou(text)) return EngineOutcome.Reply(
            t(
                "I'm AK AI, your voice assistant. I can open apps, call people, " +
                    "send messages, set alarms, check the weather, and search the web. " +
                    "Say “what can you do” any time to hear the full list.",
                "Main AK AI hoon, aapka voice assistant. Main apps khol sakta hoon, call kar sakta hoon, " +
                    "message bhej sakta hoon, alarm laga sakta hoon, mausam bata sakta hoon aur web search kar sakta hoon. " +
                    "Poori list ke liye kaho “tum kya kar sakte ho”."
            )
        )
        if (isThanks(text)) return EngineOutcome.Reply(t("You're welcome.", "Koi baat nahi, khushi hui."))

        // Time & date
        if (isTimeQuestion(text)) return EngineOutcome.Reply(timeReply())
        if (isDateQuestion(text)) return EngineOutcome.Reply(dateReply())

        // Device controls
        volumeOutcome(text)?.let { return it }
        flashlightOutcome(text)?.let { return it }

        // Weather
        if (isWeather(text)) return weatherOutcome(text)

        // Reminders
        if (isListReminders(text)) return listRemindersOutcome()
        if (isClearReminders(text)) {
            reminderStore.clear()
            return EngineOutcome.Reply(t("All reminders cleared.", "Saari reminders clear kar di."))
        }
        reminderOutcome(text)?.let { return it }

        // Alarms & timers
        alarmOutcome(text)?.let { return it }

        // WhatsApp (before generic "open", so "whatsapp Sara" wins)
        whatsAppOutcome(text)?.let { return it }

        // SMS
        smsOutcome(text)?.let { return it }

        // Calls
        callOutcome(text)?.let { return it }

        // Open apps
        openAppOutcome(text)?.let { return it }

        // Web search
        searchOutcome(text)?.let { return it }

        // Everything else is a general question for the AI backend.
        return EngineOutcome.AskAi(rawText.trim())
    }

    /** Runs a confirmed action (call / SMS / WhatsApp). */
    suspend fun executePending(pending: PendingAction): EngineOutcome {
        return when (pending) {
            is PendingAction.CallContact -> placeCall(pending.name, pending.number)
            is PendingAction.DialNumber -> placeCall(pending.number, pending.number)
            is PendingAction.SendSms -> sendSms(pending.name, pending.number, pending.body)
            is PendingAction.WhatsAppSend -> openWhatsApp(pending.name, pending.number, pending.body)
            is PendingAction.WhatsAppCompose, is PendingAction.SmsCompose ->
                EngineOutcome.Reply(
                    t(
                        "That message wasn't finished. Please dictate it again.",
                        "Message poora nahi hua. Dobara batao."
                    )
                )
        }
    }

    // ------------------------------------------------------------------
    // Pending confirmations & compose flows
    // ------------------------------------------------------------------

    private suspend fun handlePending(text: String, pending: PendingAction): EngineOutcome? {
        // Compose flows: the whole turn is the message body.
        if (pending is PendingAction.WhatsAppCompose) {
            if (isCancel(text)) return EngineOutcome.Reply(t("Okay, I won't send anything.", "Theek hai, kuch nahi bhejta."))
            return EngineOutcome.Confirm(
                prompt = t(
                    "Here's your WhatsApp message to ${pending.name}: “$text”. " +
                        "Should I open WhatsApp with it?",
                    "Aapka WhatsApp message ${pending.name} ko: “$text”. WhatsApp kholun?"
                ),
                pending = PendingAction.WhatsAppSend(pending.name, pending.number, text)
            )
        }
        if (pending is PendingAction.SmsCompose) {
            if (isCancel(text)) return EngineOutcome.Reply(t("Okay, I won't send anything.", "Theek hai, kuch nahi bhejta."))
            return EngineOutcome.Confirm(
                prompt = t(
                    "Here's your text message to ${pending.name}: “$text”. Should I send it?",
                    "Aapka message ${pending.name} ko: “$text”. Bhej dun?"
                ),
                pending = PendingAction.SendSms(pending.name, pending.number, text)
            )
        }
        // Yes / no for call / SMS / WhatsApp confirmations.
        if (isYes(text)) return executePending(pending)
        if (isNo(text)) return EngineOutcome.Reply(t("Okay, I won't do that.", "Theek hai, nahi karta."))
        if (isCancel(text)) return EngineOutcome.Reply(t("Okay, cancelled.", "Theek hai, cancel kar diya."))
        return null // not an answer to the confirmation — treat as a new command
    }

    private fun isYes(text: String) = text in setOf(
        "yes", "yeah", "yep", "confirm", "do it", "send it", "call", "ok", "okay",
        "sure", "go ahead", "han", "haan", "ji", "theek hai"
    ) || text.startsWith("yes ") || text.startsWith("send it")

    private fun isNo(text: String) = text in setOf(
        "no", "nope", "don't", "dont", "cancel", "nahi", "nahin", "na"
    )

    private fun isCancel(text: String) =
        text == "cancel" || text == "stop" || text == "never mind" || text == "forget it"

    // ------------------------------------------------------------------
    // Small talk & help
    // ------------------------------------------------------------------

    private fun isGreeting(text: String) = text in setOf(
        "hello", "hi", "hey", "salam", "assalam o alaikum", "assalamu alaikum",
        "aoa", "good morning", "good afternoon", "good evening", "hey ak"
    ) || text.startsWith("hello ") || text.startsWith("hi ")

    private fun greetingReply(): String {
        val hour = LocalDateTime.now().hour
        return if (urdu) {
            val part = when (hour) {
                in 5..11 -> "Subah bakhair"
                in 12..16 -> "Dopahar bakhair"
                in 17..20 -> "Shaam bakhair"
                else -> "Assalam o alaikum"
            }
            "$part! Main AK AI hoon. Kya madad karun?"
        } else {
            val part = when (hour) {
                in 5..11 -> "Good morning"
                in 12..16 -> "Good afternoon"
                in 17..20 -> "Good evening"
                else -> "Hello"
            }
            "$part! I'm AK AI. How can I help?"
        }
    }

    private fun isHelp(text: String) =
        text.contains("what can you do") || text == "help" || text.contains("show commands") ||
            text.contains("your commands") || text == "commands"

    private fun isWhoAreYou(text: String) =
        text.contains("who are you") || text.contains("your name") || text.contains("what are you")

    private fun isThanks(text: String) =
        text.contains("thank you") || text.contains("thanks") || text.contains("shukriya")

    // ------------------------------------------------------------------
    // Time & date
    // ------------------------------------------------------------------

    private fun isTimeQuestion(text: String) =
        text.contains("what time") || text.contains("what's the time") || text.contains("whats the time") ||
            text == "time" || text.contains("batao time") || text.contains("tell me the time")

    private fun isDateQuestion(text: String) =
        text.contains("what is the date") || text.contains("what's the date") ||
            text.contains("today's date") || text.contains("todays date") ||
            text.contains("what day is it") || text.contains("what is today") ||
            text == "date"

    private fun timeReply(): String {
        val now = LocalDateTime.now()
        val formatted = now.format(DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH))
        return t("It's $formatted.", "Abhi $formatted baj rahe hain.")
    }

    private fun dateReply(): String {
        val now = LocalDateTime.now()
        val formatted = now.format(DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy", Locale.ENGLISH))
        return t("Today is $formatted.", "Aaj $formatted hai.")
    }

    // ------------------------------------------------------------------
    // Device controls: volume & flashlight
    // ------------------------------------------------------------------

    private fun volumeOutcome(text: String): EngineOutcome? {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return null
        return when {
            text.contains("volume up") || text.contains("increase volume") -> {
                audio.adjustVolume(AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
                EngineOutcome.Reply(t("Volume up.", "Volume barha diya."))
            }
            text.contains("volume down") || text.contains("decrease volume") -> {
                audio.adjustVolume(AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
                EngineOutcome.Reply(t("Volume down.", "Volume kam kar diya."))
            }
            text.contains("mute") -> {
                audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, 0, AudioManager.FLAG_SHOW_UI)
                EngineOutcome.Reply(t("Muted.", "Mute kar diya."))
            }
            else -> null
        }
    }

    private fun flashlightOutcome(text: String): EngineOutcome? {
        if (!text.contains("flashlight") && !text.contains("torch")) return null
        val turnOn = text.contains("on") && !text.contains("off")
        val turnOff = text.contains("off")
        if (!turnOn && !turnOff) return null
        if (!hasPermission(Manifest.permission.CAMERA)) {
            return EngineOutcome.RequestPermission(
                permission = Manifest.permission.CAMERA,
                rationale = t(
                    "AK AI needs the camera permission to switch the flashlight.",
                    "Flashlight ke liye camera ki permission chahiye."
                ),
                retryCommand = text
            )
        }
        return try {
            val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val cameraId = cameraManager.cameraIdList.firstOrNull()
                ?: return EngineOutcome.Reply(t("This phone has no flashlight.", "Is phone mein flashlight nahi hai."))
            cameraManager.setTorchMode(cameraId, turnOn)
            EngineOutcome.Reply(
                t(
                    if (turnOn) "Flashlight on." else "Flashlight off.",
                    if (turnOn) "Flashlight on kar di." else "Flashlight band kar di."
                )
            )
        } catch (e: Exception) {
            EngineOutcome.Reply(
                t(
                    "I couldn't switch the flashlight: ${e.message ?: "unknown error"}.",
                    "Flashlight on nahi ho saki: ${e.message ?: "pata nahi kyun"}."
                )
            )
        }
    }

    // ------------------------------------------------------------------
    // Weather (Open-Meteo, keyless)
    // ------------------------------------------------------------------

    private fun isWeather(text: String) =
        text.contains("weather") || text.contains("mausam") || text.contains("temperature") ||
            text.contains("how hot") || text.contains("how cold")

    private suspend fun weatherOutcome(text: String): EngineOutcome {
        val city = Regex("weather\\s+(?:in|at|for)?\\s*(.+)").find(text)
            ?.groupValues?.get(1)?.trim()?.trimEnd('?', '.', '!')
            ?.takeIf { it.isNotBlank() }
            ?: settings.lastCity.first().takeIf { it.isNotBlank() }
            ?: return EngineOutcome.Reply(
                t(
                    "Which city? Say “weather in Lahore”, for example.",
                    "Kis sheher ka mausam? Jaise “Lahore ka mausam”."
                )
            )
        val result = weatherRepository.getWeather(city)
        return result.fold(
            onSuccess = { info ->
                settings.setLastCity(info.placeName)
                val temp = info.temperatureC?.let { "${it.toInt()} degrees" } ?: "unknown temperature"
                val place = if (info.country != null) "${info.placeName}, ${info.country}" else info.placeName
                EngineOutcome.Reply(
                    t(
                        "In $place it's $temp with ${info.condition}." +
                            (info.windKmh?.let { " Wind ${it.toInt()} kilometres per hour." } ?: ""),
                        "$place mein $temp hai, ${info.condition}." +
                            (info.windKmh?.let { " Hawa ${it.toInt()} kilometre per hour." } ?: "")
                    )
                )
            },
            onFailure = { error ->
                EngineOutcome.Reply(
                    t(
                        "I couldn't get the weather for $city. " +
                            (error.message ?: "Check your internet connection and try again."),
                        "$city ka mausam nahi mil saka. " +
                            (error.message ?: "Internet check karo aur dobara koshish karo.")
                    )
                )
            }
        )
    }

    // ------------------------------------------------------------------
    // Reminders
    // ------------------------------------------------------------------

    private fun isListReminders(text: String) =
        text.contains("my reminders") || text.contains("list reminders") || text.contains("show reminders")

    private fun isClearReminders(text: String) =
        text.contains("clear reminders") || text.contains("delete all reminders")

    private suspend fun listRemindersOutcome(): EngineOutcome {
        val list = reminderStore.reminders.first()
        if (list.isEmpty()) return EngineOutcome.Reply(t("You have no reminders.", "Aapki koi reminder nahi hai."))
        val lines = list.take(5).joinToString("\n") { reminder ->
            "- ${reminder.text}"
        }
        return EngineOutcome.Reply(t("Your reminders:\n$lines", "Aapki reminders:\n$lines"))
    }

    private suspend fun reminderOutcome(text: String): EngineOutcome? {
        val match = Regex("remind me to (.+?) (?:at (.+)|in (.+))$").find(text) ?: return null
        val task = match.groupValues[1].trim()
        val atPart = match.groupValues[2]
        val inPart = match.groupValues[3]
        val now = System.currentTimeMillis()
        val (whenMillis, label) = when {
            atPart.isNotBlank() -> {
                val parsed = NumberParser.parseTime(atPart) ?: return EngineOutcome.Reply(
                    t(
                        "I couldn't understand the time. Say “remind me to call Sara at 7 pm”.",
                        "Time samajh nahi aaya. Jaise “remind me to call Sara at 7 pm”."
                    )
                )
                val target = LocalDateTime.now()
                    .withHour(parsed.first).withMinute(parsed.second).withSecond(0).withNano(0)
                val targetMillis = java.time.ZonedDateTime.of(
                    target, java.time.ZoneId.systemDefault()
                ).toInstant().toEpochMilli()
                val adjusted = if (targetMillis <= now) targetMillis + 24 * 60 * 60 * 1000L else targetMillis
                adjusted to "at ${NumberParser.formatTime(parsed.first, parsed.second)}"
            }
            inPart.isNotBlank() -> {
                val minutes = NumberParser.parseDurationMinutes(inPart) ?: return EngineOutcome.Reply(
                    t(
                        "I couldn't understand the delay. Say “remind me to drink water in 20 minutes”.",
                        "Waqt samajh nahi aaya. Jaise “remind me to drink water in 20 minutes”."
                    )
                )
                (now + minutes * 60 * 1000L) to "in $minutes minutes"
            }
            else -> return null
        }
        reminderStore.add(Reminder(id = now, text = task, timeMillis = whenMillis))
        // Also set a real alarm/timer so the phone alerts the user.
        val alarmOk = setAlarmOrTimer(task, whenMillis, now)
        return EngineOutcome.Reply(
            t(
                "Reminder saved: $task, $label." +
                    if (alarmOk) " I'll alert you with an alarm." else " It's saved in your reminders list.",
                "Reminder save kar li: $task, $label." +
                    if (alarmOk) " Alarm se alert kar dunga." else " Ye aapki reminders list mein save hai."
            )
        )
    }

    private fun setAlarmOrTimer(task: String, whenMillis: Long, now: Long): Boolean {
        return try {
            val delaySeconds = ((whenMillis - now) / 1000).toInt()
            val intent = if (delaySeconds > 0 && delaySeconds <= 24 * 60 * 60) {
                // Within a day: use a timer when the delay is short, else an alarm.
                if (delaySeconds <= 60 * 60) {
                    Intent(AlarmClock.ACTION_SET_TIMER)
                        .putExtra(AlarmClock.EXTRA_LENGTH, delaySeconds)
                        .putExtra(AlarmClock.EXTRA_MESSAGE, task)
                        .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                } else {
                    val target = LocalDateTime.ofInstant(
                        java.time.Instant.ofEpochMilli(whenMillis),
                        java.time.ZoneId.systemDefault()
                    )
                    Intent(AlarmClock.ACTION_SET_ALARM)
                        .putExtra(AlarmClock.EXTRA_HOUR, target.hour)
                        .putExtra(AlarmClock.EXTRA_MINUTES, target.minute)
                        .putExtra(AlarmClock.EXTRA_MESSAGE, task)
                        .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                }
            } else {
                return false
            }
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    // ------------------------------------------------------------------
    // Alarms & timers
    // ------------------------------------------------------------------

    private fun alarmOutcome(text: String): EngineOutcome? {
        // "set alarm for 7 am" / "set alarm at 7:30"
        val alarmMatch = Regex("set (?:an? )?alarm (?:for|at) (.+)").find(text)
        if (alarmMatch != null) {
            val parsed = NumberParser.parseTime(alarmMatch.groupValues[1])
                ?: return EngineOutcome.Reply(
                    t(
                        "I couldn't understand the time. Say “set alarm for 7 am”.",
                        "Time samajh nahi aaya. Jaise “set alarm for 7 am”."
                    )
                )
            return try {
                val intent = Intent(AlarmClock.ACTION_SET_ALARM)
                    .putExtra(AlarmClock.EXTRA_HOUR, parsed.first)
                    .putExtra(AlarmClock.EXTRA_MINUTES, parsed.second)
                    .putExtra(AlarmClock.EXTRA_MESSAGE, "AK AI alarm")
                    .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                EngineOutcome.Reply(
                    t(
                        "Alarm set for ${NumberParser.formatTime(parsed.first, parsed.second)}.",
                        "Alarm laga diya ${NumberParser.formatTime(parsed.first, parsed.second)} ke liye."
                    )
                )
            } catch (_: Exception) {
                EngineOutcome.Reply(
                    t(
                        "I couldn't set the alarm — this phone has no clock app that accepts it.",
                        "Alarm nahi lag saka — is phone mein clock app nahi hai jo isko le sake."
                    )
                )
            }
        }
        // "set timer for 10 minutes"
        val timerMatch = Regex("set (?:a )?timer for (.+)").find(text)
        if (timerMatch != null) {
            val minutes = NumberParser.parseDurationMinutes(timerMatch.groupValues[1])
                ?: return EngineOutcome.Reply(
                    t(
                        "I couldn't understand the length. Say “set timer for 10 minutes”.",
                        "Waqt samajh nahi aaya. Jaise “set timer for 10 minutes”."
                    )
                )
            return try {
                val intent = Intent(AlarmClock.ACTION_SET_TIMER)
                    .putExtra(AlarmClock.EXTRA_LENGTH, minutes * 60)
                    .putExtra(AlarmClock.EXTRA_MESSAGE, "AK AI timer")
                    .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                EngineOutcome.Reply(t("Timer set for $minutes minutes.", "$minutes minute ka timer laga diya."))
            } catch (_: Exception) {
                EngineOutcome.Reply(
                    t(
                        "I couldn't set the timer — this phone has no clock app that accepts it.",
                        "Timer nahi lag saka — is phone mein clock app nahi hai jo isko le sake."
                    )
                )
            }
        }
        return null
    }

    // ------------------------------------------------------------------
    // WhatsApp — opens a prefilled chat; the user taps Send in WhatsApp.
    // Android does not allow any app to send a WhatsApp message silently.
    // ------------------------------------------------------------------

    private suspend fun whatsAppOutcome(text: String): EngineOutcome? {
        if (!text.contains("whatsapp")) return null
        // Bare "whatsapp", or "whatsapp open karo" / "whatsapp kholo" — open the app.
        // (Without this, "open karo" was read as a contact name.)
        val afterWhatsapp = text.removePrefix("whatsapp").trim().removePrefix("ko").trim()
        if (afterWhatsapp.isEmpty() || afterWhatsapp in setOf(
                "open", "open karo", "open kar", "kholo", "khol", "karo", "kar"
            )
        ) {
            return when (val result = AppLauncher.open(context, "whatsapp", urdu)) {
                is OpenResult.Opened -> EngineOutcome.Reply(t("Opening WhatsApp.", "WhatsApp khol raha hoon."))
                is OpenResult.NotInstalled -> EngineOutcome.Reply(
                    t("WhatsApp isn't installed on this phone.", "WhatsApp is phone par installed nahi hai.")
                )
                is OpenResult.Multiple -> EngineOutcome.Reply(
                    t(
                        "I found several apps: ${result.matches.joinToString(", ")}.",
                        "Kai apps milin: ${result.matches.joinToString(", ")}."
                    )
                )
                is OpenResult.Failed -> EngineOutcome.Reply(result.reason)
            }
        }
        // "isko whatsapp karo" / "usko whatsapp karo" — no name yet: ask whom.
        if (text.startsWith("isko whatsapp") || text.startsWith("usko whatsapp")) {
            return EngineOutcome.Reply(
                t(
                    "Whom should I WhatsApp? Say a name, like “WhatsApp Sara”.",
                    "Kisko WhatsApp karun? Naam batao, jaise “WhatsApp Sara”."
                )
            )
        }
        // "Ali ko whatsapp karo hello" — name first, then the message.
        val nameFirstWithBody =
            Regex("^(\\S+)\\s+ko\\s+whatsapp\\s+(?:karo|kar)\\s+(.+)$").find(text)
        if (nameFirstWithBody != null) {
            return whatsAppWithMessage(
                nameFirstWithBody.groupValues[1].trim(),
                nameFirstWithBody.groupValues[2].trim()
            )
        }
        // "Ali ko whatsapp karo" — name first, ask what to say.
        val nameFirst = Regex("^(\\S+)\\s+ko\\s+whatsapp\\s+(?:karo|kar)?$").find(text)
        if (nameFirst != null) {
            return whatsAppAskMessage(nameFirst.groupValues[1].trim())
        }
        // "whatsapp Sara say hello there"
        val sayMatch = Regex("whatsapp\\s+(.+?)\\s+say\\s+(.+)").find(text)
        if (sayMatch != null) {
            return whatsAppWithMessage(sayMatch.groupValues[1].trim(), sayMatch.groupValues[2].trim())
        }
        // "send whatsapp to Sara hello there" / "send whatsapp to Sara say hello"
        val sendMatch = Regex("send whatsapp to\\s+(.+?)\\s+(?:say\\s+)?(.+)").find(text)
        if (sendMatch != null) {
            return whatsAppWithMessage(sendMatch.groupValues[1].trim(), sendMatch.groupValues[2].trim())
        }
        // "whatsapp Sara" — ask what to say.
        val nameMatch = Regex("whatsapp\\s+(.+)").find(text)
        if (nameMatch != null) {
            val name = nameMatch.groupValues[1].trim()
            if (name.isBlank() || name == "whatsapp") return null
            return whatsAppAskMessage(name)
        }
        return null
    }

    private suspend fun whatsAppWithMessage(name: String, body: String): EngineOutcome {
        val contact = resolveContact(name) ?: return EngineOutcome.Reply(
            t(
                "I couldn't find $name in your contacts. WhatsApp needs a contact with a phone number.",
                "$name aapke contacts mein nahi mila. WhatsApp ke liye contact mein phone number hona chahiye."
            )
        )
        return EngineOutcome.Confirm(
            prompt = t(
                "Here's your WhatsApp message to ${contact.name}: “$body”. Should I open WhatsApp with it?",
                "Aapka WhatsApp message ${contact.name} ko: “$body”. WhatsApp kholun?"
            ),
            pending = PendingAction.WhatsAppSend(contact.name, contact.number, body)
        )
    }

    private suspend fun whatsAppAskMessage(name: String): EngineOutcome {
        val contact = resolveContact(name) ?: return EngineOutcome.Reply(
            t("I couldn't find $name in your contacts.", "$name aapke contacts mein nahi mila.")
        )
        return EngineOutcome.Confirm(
            prompt = t(
                "What should I say to ${contact.name} on WhatsApp?",
                "${contact.name} ko WhatsApp par kya kehna hai?"
            ),
            pending = PendingAction.WhatsAppCompose(contact.name, contact.number)
        )
    }

    private suspend fun openWhatsApp(name: String, number: String, body: String): EngineOutcome {
        val waNumber = toWhatsAppNumber(number)
        val uri = Uri.parse(
            "https://wa.me/$waNumber?text=" + URLEncoder.encode(body, "UTF-8")
        )
        return try {
            val intent = Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            EngineOutcome.Reply(
                t(
                    "Opening WhatsApp with your message to $name. Tap Send in WhatsApp to send it.",
                    "$name ko message ke saath WhatsApp khol raha hoon. Bhejne ke liye WhatsApp mein Send par tap karo."
                )
            )
        } catch (_: Exception) {
            EngineOutcome.Reply(
                t(
                    "I couldn't open WhatsApp. Make sure WhatsApp is installed on this phone.",
                    "WhatsApp nahi khul saka. Check karo ke WhatsApp is phone par installed hai."
                )
            )
        }
    }

    /** wa.me needs digits only, with country code. Local "0..." numbers are
     *  treated as Pakistani (+92) — see README "Phone numbers". */
    private fun toWhatsAppNumber(number: String): String {
        val clean = ContactHelper.normalizeNumber(number)
        return when {
            clean.startsWith("+") -> clean.drop(1)
            clean.startsWith("00") -> clean.drop(2)
            clean.startsWith("0") -> "92" + clean.drop(1)
            else -> clean
        }
    }

    // ------------------------------------------------------------------
    // SMS
    // ------------------------------------------------------------------

    private suspend fun smsOutcome(text: String): EngineOutcome? {
        // "isko message karo" / "usko sms karo" / "message karo" — no name yet: ask whom.
        if (text == "message karo" || text == "message kar" || text == "sms karo" ||
            text == "isko message karo" || text == "isko message kar" ||
            text == "usko message karo" || text == "usko message kar" ||
            text == "isko sms karo" || text == "usko sms karo"
        ) {
            return EngineOutcome.Reply(
                t(
                    "Whom should I message? Say a name, like “message Sara”.",
                    "Kisko message karun? Naam batao, jaise “Sara ko message karo”."
                )
            )
        }
        // "Ali ko message karo hello" — name first, then the message.
        val nameFirstWithBody =
            Regex("^(\\S+)\\s+ko\\s+(?:message|sms|text)\\s+(?:karo|kar)\\s+(.+)$").find(text)
        if (nameFirstWithBody != null) {
            val target = nameFirstWithBody.groupValues[1].trim()
            val body = nameFirstWithBody.groupValues[2].trim()
            if (target.isNotBlank() && body.isNotBlank()) return smsWithMessage(target, body)
        }
        // "Ali ko message karo" / "Ali ko sms karo" — name first, ask what to say.
        val nameFirst = Regex("^(\\S+)\\s+ko\\s+(?:message|sms|text)\\s+(?:karo|kar)?$").find(text)
        if (nameFirst != null) {
            val target = nameFirst.groupValues[1].trim()
            if (target.isNotBlank()) return smsAskMessage(target)
        }
        val isSms = text.contains("text ") || text.startsWith("sms") || text.contains("send sms") ||
            text.contains("send a text") || text.contains("send message to")
        if (!isSms) return null
        // "text Sara hello there" / "sms Sara hello"
        val withBody = Regex("(?:text|sms|message)\\s+(\\S+)\\s+(.+)").find(text)
        if (withBody != null) {
            val target = withBody.groupValues[1]
            val body = withBody.groupValues[2].trim()
            if (body.equals("say", ignoreCase = true)) return smsAskMessage(target)
            return smsWithMessage(target, body)
        }
        // "text Sara" — ask what to say.
        val bare = Regex("(?:text|sms|message)\\s+(.+)").find(text)
        if (bare != null) return smsAskMessage(bare.groupValues[1].trim())
        return null
    }

    private suspend fun smsWithMessage(target: String, body: String): EngineOutcome {
        val resolved = resolveTarget(target) ?: return EngineOutcome.Reply(
            t(
                "I couldn't find $target in your contacts, and it doesn't look like a phone number.",
                "$target aapke contacts mein nahi mila, aur ye phone number bhi nahi lagta."
            )
        )
        val (name, number) = resolved
        return if (settings.confirmSms.first()) {
            EngineOutcome.Confirm(
                prompt = t(
                    "Here's your text message to $name: “$body”. Should I send it?",
                    "Aapka message $name ko: “$body”. Bhej dun?"
                ),
                pending = PendingAction.SendSms(name, number, body)
            )
        } else {
            sendSms(name, number, body)
        }
    }

    private suspend fun smsAskMessage(target: String): EngineOutcome {
        val resolved = resolveTarget(target) ?: return EngineOutcome.Reply(
            t(
                "I couldn't find $target in your contacts, and it doesn't look like a phone number.",
                "$target aapke contacts mein nahi mila, aur ye phone number bhi nahi lagta."
            )
        )
        val (name, number) = resolved
        return EngineOutcome.Confirm(
            prompt = t("What should I text to $name?", "$name ko kya likhun?"),
            pending = PendingAction.SmsCompose(name, number)
        )
    }

    private fun sendSms(name: String, number: String, body: String): EngineOutcome {
        if (!hasPermission(Manifest.permission.SEND_SMS)) {
            return EngineOutcome.RequestPermission(
                permission = Manifest.permission.SEND_SMS,
                rationale = t(
                    "AK AI needs SMS permission to send the message to $name.",
                    "SMS bhejne ke liye permission chahiye."
                ),
                retryPending = PendingAction.SendSms(name, number, body)
            )
        }
        return try {
            @Suppress("DEPRECATION")
            SmsManager.getDefault().sendTextMessage(number, null, body, null, null)
            EngineOutcome.Reply(t("Message sent to $name.", "$name ko message bhej diya."))
        } catch (e: Exception) {
            EngineOutcome.Reply(
                t(
                    "The message to $name could not be sent: ${e.message ?: "unknown error"}.",
                    "$name ko message nahi bhej saka: ${e.message ?: "pata nahi kyun"}."
                )
            )
        }
    }

    // ------------------------------------------------------------------
    // Calls
    // ------------------------------------------------------------------

    private suspend fun callOutcome(text: String): EngineOutcome? {
        val match = Regex("(?:call|dial|phone|call karo)\\s+(.+)").find(text) ?: return null
        val target = match.groupValues[1].trim()
            .removeSuffix("please").trim()
        if (target.isBlank()) return null
        val number = NumberParser.parseSpokenNumber(target)
        if (number != null) {
            return if (settings.confirmCalls.first()) {
                EngineOutcome.Confirm(
                    prompt = t("Call $number?", "$number par call karun?"),
                    pending = PendingAction.DialNumber(number)
                )
            } else {
                placeCall(number, number)
            }
        }
        val contact = resolveContact(target) ?: return EngineOutcome.Reply(
            t("I couldn't find $target in your contacts.", "$target aapke contacts mein nahi mila.")
        )
        return if (settings.confirmCalls.first()) {
            EngineOutcome.Confirm(
                prompt = t(
                    "Call ${contact.name} at ${contact.number}?",
                    "${contact.name} ko ${contact.number} par call karun?"
                ),
                pending = PendingAction.CallContact(contact.name, contact.number)
            )
        } else {
            placeCall(contact.name, contact.number)
        }
    }

    private fun placeCall(displayName: String, number: String): EngineOutcome {
        if (!hasPermission(Manifest.permission.CALL_PHONE)) {
            return EngineOutcome.RequestPermission(
                permission = Manifest.permission.CALL_PHONE,
                rationale = t(
                    "AK AI needs the phone permission to place the call to $displayName.",
                    "Call karne ke liye phone ki permission chahiye."
                ),
                retryPending = PendingAction.CallContact(displayName, number)
            )
        }
        return try {
            val intent = Intent(Intent.ACTION_CALL, Uri.parse("tel:$number"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            EngineOutcome.Reply(t("Calling $displayName.", "$displayName ko call kar raha hoon."))
        } catch (e: Exception) {
            EngineOutcome.Reply(
                t(
                    "I couldn't place the call: ${e.message ?: "unknown error"}.",
                    "Call nahi ho saki: ${e.message ?: "pata nahi kyun"}."
                )
            )
        }
    }

    // ------------------------------------------------------------------
    // Open apps
    // ------------------------------------------------------------------

    private fun openAppOutcome(text: String): EngineOutcome? {
        // "open whatsapp" / "kholo youtube" — verb first.
        val verbFirst = Regex("^(?:open|launch|start|kholo|khol|kholein)\\s+(.+)$").find(text)
        // "whatsapp open karo" / "tiktok ko open karo" — verb last (Roman Urdu word order).
        val verbLast =
            Regex("^(.+?)\\s+(?:open karo|open kar|kholo|khol|open|launch|karo|kar)$").find(text)
        val rawName = verbFirst?.groupValues?.get(1) ?: verbLast?.groupValues?.get(1) ?: return null
        // "tiktok ko open karo" leaves "tiktok ko" — drop the trailing "ko".
        val name = rawName.trim().removeSuffix("ko").trim()
        if (name.isBlank()) return null
        return when (val result = AppLauncher.open(context, name, urdu)) {
            is OpenResult.Opened -> EngineOutcome.Reply(t("Opening ${result.displayName}.", "${result.displayName} khol raha hoon."))
            is OpenResult.NotInstalled -> EngineOutcome.Reply(
                t(
                    "I couldn't find ${result.displayName} on this phone. " +
                        "Would you like me to open its Play Store page?",
                    "${result.displayName} is phone par nahi mila. " +
                        "Kya main iska Play Store page kholun?"
                )
            )
            is OpenResult.Multiple -> EngineOutcome.Reply(
                t(
                    "I found several apps: ${result.matches.joinToString(", ")}. Which one did you mean?",
                    "Kai apps milin: ${result.matches.joinToString(", ")}. Konsi wali?"
                )
            )
            is OpenResult.Failed -> EngineOutcome.Reply(result.reason)
        }
    }

    // ------------------------------------------------------------------
    // Web search
    // ------------------------------------------------------------------

    private fun searchOutcome(text: String): EngineOutcome? {
        val youtube = Regex("search youtube for (.+)").find(text)
        if (youtube != null) {
            val query = youtube.groupValues[1].trim()
            return openWeb(
                "https://www.youtube.com/results?search_query=" + urlEncode(query),
                t("Searching YouTube for $query.", "YouTube par $query search kar raha hoon.")
            )
        }
        val web = Regex("^(?:search(?: for| the web for)?|google|search google for)\\s+(.+)").find(text)
        if (web != null) {
            val query = web.groupValues[1].trim()
            if (query.isBlank()) return null
            return openWeb(
                "https://www.google.com/search?q=" + urlEncode(query),
                t("Searching the web for $query.", "Web par $query search kar raha hoon.")
            )
        }
        return null
    }

    private fun openWeb(url: String, spoken: String): EngineOutcome {
        return try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            EngineOutcome.Reply(spoken)
        } catch (_: Exception) {
            EngineOutcome.Reply(t("I couldn't open the browser on this phone.", "Is phone par browser nahi khul saka."))
        }
    }

    private fun urlEncode(value: String): String =
        URLEncoder.encode(value, "UTF-8")

    // ------------------------------------------------------------------
    // Contacts
    // ------------------------------------------------------------------

    /** Resolves a name (or a spoken number) to a contact. Returns null when nothing matches. */
    private suspend fun resolveTarget(target: String): Pair<String, String>? {
        val number = NumberParser.parseSpokenNumber(target)
        if (number != null) return number to number
        val contact = resolveContact(target) ?: return null
        return contact.name to contact.number
    }

    /** Returns the best contact match, or null. Throws
     *  [ContactPermissionMissingException] when READ_CONTACTS is missing —
     *  [handle] catches it and turns it into a permission request. */
    private suspend fun resolveContact(name: String): ContactResult? {
        if (!hasPermission(Manifest.permission.READ_CONTACTS)) {
            throw ContactPermissionMissingException()
        }
        val matches = ContactHelper.findByName(context, name)
        if (matches.isEmpty()) return null
        // Prefer an exact name match, otherwise the most-contacted match.
        return matches.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: matches.first()
    }

    private fun hasPermission(permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private fun normalize(raw: String): String {
        var text = raw.lowercase(Locale.ROOT).trim()
        // The Urdu recognizer often returns Urdu script — transliterate
        // the command words the engine understands, so "واٹس ایپ کھولو"
        // works the same as "whatsapp kholo".
        for ((urduWord, latin) in URDU_SCRIPT_WORDS) {
            text = text.replace(urduWord, latin)
        }
        // Strip a leading wake word if the user said one.
        for (wake in listOf("hey ak ai", "hey ak", "hey a k", "ok ak", "ak ai")) {
            if (text.startsWith(wake)) {
                text = text.removePrefix(wake).trim().removePrefix(",").trim()
                break
            }
        }
        return text.trimEnd('.', '?', '!')
    }

    companion object {
        /** Urdu-script words the recognizer may return, mapped to Latin. */
        private val URDU_SCRIPT_WORDS = mapOf(
            "واٹس ایپ" to "whatsapp",
            "واٹساپ" to "whatsapp",
            "کھولو" to "kholo",
            "کھولیں" to "kholo",
            "کھول" to "khol",
            "ٹک ٹاک" to "tiktok",
            "میسج" to "message",
            "پیغام" to "message",
            "کال" to "call",
            "کرو" to "karo",
            "کریں" to "karo",
            "اس کو" to "isko",
            "اُس کو" to "usko",
            "کو" to "ko",
            "یوٹیوب" to "youtube",
            "فیس بک" to "facebook",
            "انسٹاگرام" to "instagram",
            "کیمرہ" to "camera",
            "گھڑی" to "clock",
            "الارم" to "alarm",
            "موسم" to "weather",
            "وقت" to "time",
            "تاریخ" to "date"
        )

        const val HELP_TEXT = "Here's what I can do. Say “open WhatsApp” or “open YouTube” to open apps. " +
            "Say “call Sara” to call a contact, or “call zero three double zero” to dial a number. " +
            "Say “WhatsApp Sara” to send a WhatsApp message, or “text Sara hello” for an SMS. " +
            "Say “set alarm for 7 am”, “set timer for 10 minutes”, or “remind me to drink water in 20 minutes”. " +
            "Say “weather in Lahore”, “what time is it”, or “search for best biryani recipe”. " +
            "For general questions, add a backend URL in Settings and I'll answer with AI."

        const val HELP_TEXT_UR = "Main ye sab kar sakta hoon. “WhatsApp kholo” ya “YouTube kholo” kaho. " +
            "“Sara ko call karo” se call hogi, “Sara ko message karo” se SMS. " +
            "“Subah 7 baje alarm lagao”, “10 minute ka timer lagao”, ya “20 minute mein paani peene ki reminder do”. " +
            "“Lahore ka mausam”, “time kya hai”, ya “biryani recipe search karo” bhi keh sakte ho. " +
            "Aam sawalon ke liye Settings mein backend URL daalo, phir main AI se jawab dunga."
    }

    class ContactPermissionMissingException : Exception("READ_CONTACTS permission is missing")
}
