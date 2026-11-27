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

    // ------------------------------------------------------------------
    // Entry point
    // ------------------------------------------------------------------

    suspend fun handle(rawText: String, pending: PendingAction?): EngineOutcome {
        return try {
            handleInner(rawText, pending)
        } catch (_: ContactPermissionMissingException) {
            // Contacts permission is missing: ask for it, then re-run the
            // same command once it is granted (see AssistantViewModel).
            EngineOutcome.RequestPermission(
                permission = Manifest.permission.READ_CONTACTS,
                rationale = "AK AI needs access to your contacts to find who you mean.",
                retryCommand = rawText
            )
        }
    }

    private suspend fun handleInner(rawText: String, pending: PendingAction?): EngineOutcome {
        val text = normalize(rawText)
        if (text.isBlank()) return EngineOutcome.Reply("I didn't hear anything. Please try again.")

        // A confirmation or a compose flow is waiting — handle it first.
        if (pending != null) {
            val outcome = handlePending(text, pending)
            if (outcome != null) return outcome
            // Not a yes/no/cancel: fall through and treat as a new command.
        }

        if (isCancel(text)) return EngineOutcome.Reply("Okay, cancelled.")
        if (isGreeting(text)) return EngineOutcome.Reply(greetingReply())
        if (isHelp(text)) return EngineOutcome.Reply(HELP_TEXT)
        if (isWhoAreYou(text)) return EngineOutcome.Reply(
            "I'm AK AI, your voice assistant. I can open apps, call people, " +
                "send messages, set alarms, check the weather, and search the web. " +
                "Say “what can you do” any time to hear the full list."
        )
        if (isThanks(text)) return EngineOutcome.Reply("You're welcome.")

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
            return EngineOutcome.Reply("All reminders cleared.")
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
                EngineOutcome.Reply("That message wasn't finished. Please dictate it again.")
        }
    }

    // ------------------------------------------------------------------
    // Pending confirmations & compose flows
    // ------------------------------------------------------------------

    private suspend fun handlePending(text: String, pending: PendingAction): EngineOutcome? {
        // Compose flows: the whole turn is the message body.
        if (pending is PendingAction.WhatsAppCompose) {
            if (isCancel(text)) return EngineOutcome.Reply("Okay, I won't send anything.")
            return EngineOutcome.Confirm(
                prompt = "Here's your WhatsApp message to ${pending.name}: “$text”. " +
                    "Should I open WhatsApp with it?",
                pending = PendingAction.WhatsAppSend(pending.name, pending.number, text)
            )
        }
        if (pending is PendingAction.SmsCompose) {
            if (isCancel(text)) return EngineOutcome.Reply("Okay, I won't send anything.")
            return EngineOutcome.Confirm(
                prompt = "Here's your text message to ${pending.name}: “$text”. Should I send it?",
                pending = PendingAction.SendSms(pending.name, pending.number, text)
            )
        }
        // Yes / no for call / SMS / WhatsApp confirmations.
        if (isYes(text)) return executePending(pending)
        if (isNo(text)) return EngineOutcome.Reply("Okay, I won't do that.")
        if (isCancel(text)) return EngineOutcome.Reply("Okay, cancelled.")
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
        val part = when (hour) {
            in 5..11 -> "Good morning"
            in 12..16 -> "Good afternoon"
            in 17..20 -> "Good evening"
            else -> "Hello"
        }
        return "$part! I'm AK AI. How can I help?"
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
        return "It's $formatted."
    }

    private fun dateReply(): String {
        val now = LocalDateTime.now()
        val formatted = now.format(DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy", Locale.ENGLISH))
        return "Today is $formatted."
    }

    // ------------------------------------------------------------------
    // Device controls: volume & flashlight
    // ------------------------------------------------------------------

    private fun volumeOutcome(text: String): EngineOutcome? {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return null
        return when {
            text.contains("volume up") || text.contains("increase volume") -> {
                audio.adjustVolume(AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
                EngineOutcome.Reply("Volume up.")
            }
            text.contains("volume down") || text.contains("decrease volume") -> {
                audio.adjustVolume(AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
                EngineOutcome.Reply("Volume down.")
            }
            text.contains("mute") -> {
                audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, 0, AudioManager.FLAG_SHOW_UI)
                EngineOutcome.Reply("Muted.")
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
                rationale = "AK AI needs the camera permission to switch the flashlight.",
                retryCommand = text
            )
        }
        return try {
            val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val cameraId = cameraManager.cameraIdList.firstOrNull()
                ?: return EngineOutcome.Reply("This phone has no flashlight.")
            cameraManager.setTorchMode(cameraId, turnOn)
            EngineOutcome.Reply(if (turnOn) "Flashlight on." else "Flashlight off.")
        } catch (e: Exception) {
            EngineOutcome.Reply("I couldn't switch the flashlight: ${e.message ?: "unknown error"}.")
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
                "Which city? Say “weather in Lahore”, for example."
            )
        val result = weatherRepository.getWeather(city)
        return result.fold(
            onSuccess = { info ->
                settings.setLastCity(info.placeName)
                val temp = info.temperatureC?.let { "${it.toInt()} degrees" } ?: "unknown temperature"
                val place = if (info.country != null) "${info.placeName}, ${info.country}" else info.placeName
                EngineOutcome.Reply(
                    "In $place it's $temp with ${info.condition}." +
                        (info.windKmh?.let { " Wind ${it.toInt()} kilometres per hour." } ?: "")
                )
            },
            onFailure = { error ->
                EngineOutcome.Reply(
                    "I couldn't get the weather for $city. " +
                        (error.message ?: "Check your internet connection and try again.")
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
        if (list.isEmpty()) return EngineOutcome.Reply("You have no reminders.")
        val lines = list.take(5).joinToString("\n") { reminder ->
            "- ${reminder.text}"
        }
        return EngineOutcome.Reply("Your reminders:\n$lines")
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
                    "I couldn't understand the time. Say “remind me to call Sara at 7 pm”."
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
                    "I couldn't understand the delay. Say “remind me to drink water in 20 minutes”."
                )
                (now + minutes * 60 * 1000L) to "in $minutes minutes"
            }
            else -> return null
        }
        reminderStore.add(Reminder(id = now, text = task, timeMillis = whenMillis))
        // Also set a real alarm/timer so the phone alerts the user.
        val alarmOk = setAlarmOrTimer(task, whenMillis, now)
        return EngineOutcome.Reply(
            "Reminder saved: $task, $label." +
                if (alarmOk) " I'll alert you with an alarm." else " It's saved in your reminders list."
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
                    "I couldn't understand the time. Say “set alarm for 7 am”."
                )
            return try {
                val intent = Intent(AlarmClock.ACTION_SET_ALARM)
                    .putExtra(AlarmClock.EXTRA_HOUR, parsed.first)
                    .putExtra(AlarmClock.EXTRA_MINUTES, parsed.second)
                    .putExtra(AlarmClock.EXTRA_MESSAGE, "AK AI alarm")
                    .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                EngineOutcome.Reply("Alarm set for ${NumberParser.formatTime(parsed.first, parsed.second)}.")
            } catch (_: Exception) {
                EngineOutcome.Reply("I couldn't set the alarm — this phone has no clock app that accepts it.")
            }
        }
        // "set timer for 10 minutes"
        val timerMatch = Regex("set (?:a )?timer for (.+)").find(text)
        if (timerMatch != null) {
            val minutes = NumberParser.parseDurationMinutes(timerMatch.groupValues[1])
                ?: return EngineOutcome.Reply(
                    "I couldn't understand the length. Say “set timer for 10 minutes”."
                )
            return try {
                val intent = Intent(AlarmClock.ACTION_SET_TIMER)
                    .putExtra(AlarmClock.EXTRA_LENGTH, minutes * 60)
                    .putExtra(AlarmClock.EXTRA_MESSAGE, "AK AI timer")
                    .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                EngineOutcome.Reply("Timer set for $minutes minutes.")
            } catch (_: Exception) {
                EngineOutcome.Reply("I couldn't set the timer — this phone has no clock app that accepts it.")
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
        // Bare "whatsapp" just opens the app.
        if (text == "whatsapp") {
            return when (val result = AppLauncher.open(context, "whatsapp")) {
                is OpenResult.Opened -> EngineOutcome.Reply("Opening WhatsApp.")
                is OpenResult.NotInstalled -> EngineOutcome.Reply(
                    "WhatsApp isn't installed on this phone."
                )
                is OpenResult.Multiple -> EngineOutcome.Reply(
                    "I found several apps: ${result.matches.joinToString(", ")}."
                )
                is OpenResult.Failed -> EngineOutcome.Reply(result.reason)
            }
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
            "I couldn't find $name in your contacts. WhatsApp needs a contact with a phone number."
        )
        return EngineOutcome.Confirm(
            prompt = "Here's your WhatsApp message to ${contact.name}: “$body”. Should I open WhatsApp with it?",
            pending = PendingAction.WhatsAppSend(contact.name, contact.number, body)
        )
    }

    private suspend fun whatsAppAskMessage(name: String): EngineOutcome {
        val contact = resolveContact(name) ?: return EngineOutcome.Reply(
            "I couldn't find $name in your contacts."
        )
        return EngineOutcome.Confirm(
            prompt = "What should I say to ${contact.name} on WhatsApp?",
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
                "Opening WhatsApp with your message to $name. Tap Send in WhatsApp to send it."
            )
        } catch (_: Exception) {
            EngineOutcome.Reply(
                "I couldn't open WhatsApp. Make sure WhatsApp is installed on this phone."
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
            "I couldn't find $target in your contacts, and it doesn't look like a phone number."
        )
        val (name, number) = resolved
        return if (settings.confirmSms.first()) {
            EngineOutcome.Confirm(
                prompt = "Here's your text message to $name: “$body”. Should I send it?",
                pending = PendingAction.SendSms(name, number, body)
            )
        } else {
            sendSms(name, number, body)
        }
    }

    private suspend fun smsAskMessage(target: String): EngineOutcome {
        val resolved = resolveTarget(target) ?: return EngineOutcome.Reply(
            "I couldn't find $target in your contacts, and it doesn't look like a phone number."
        )
        val (name, number) = resolved
        return EngineOutcome.Confirm(
            prompt = "What should I text to $name?",
            pending = PendingAction.SmsCompose(name, number)
        )
    }

    private fun sendSms(name: String, number: String, body: String): EngineOutcome {
        if (!hasPermission(Manifest.permission.SEND_SMS)) {
            return EngineOutcome.RequestPermission(
                permission = Manifest.permission.SEND_SMS,
                rationale = "AK AI needs SMS permission to send the message to $name.",
                retryPending = PendingAction.SendSms(name, number, body)
            )
        }
        return try {
            @Suppress("DEPRECATION")
            SmsManager.getDefault().sendTextMessage(number, null, body, null, null)
            EngineOutcome.Reply("Message sent to $name.")
        } catch (e: Exception) {
            EngineOutcome.Reply("The message to $name could not be sent: ${e.message ?: "unknown error"}.")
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
                    prompt = "Call $number?",
                    pending = PendingAction.DialNumber(number)
                )
            } else {
                placeCall(number, number)
            }
        }
        val contact = resolveContact(target) ?: return EngineOutcome.Reply(
            "I couldn't find $target in your contacts."
        )
        return if (settings.confirmCalls.first()) {
            EngineOutcome.Confirm(
                prompt = "Call ${contact.name} at ${contact.number}?",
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
                rationale = "AK AI needs the phone permission to place the call to $displayName.",
                retryPending = PendingAction.CallContact(displayName, number)
            )
        }
        return try {
            val intent = Intent(Intent.ACTION_CALL, Uri.parse("tel:$number"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            EngineOutcome.Reply("Calling $displayName.")
        } catch (e: Exception) {
            EngineOutcome.Reply("I couldn't place the call: ${e.message ?: "unknown error"}.")
        }
    }

    // ------------------------------------------------------------------
    // Open apps
    // ------------------------------------------------------------------

    private fun openAppOutcome(text: String): EngineOutcome? {
        val match = Regex("^(?:open|launch|start|kholo|khol|kholein)\\s+(.+)$").find(text)
            ?: return null
        val name = match.groupValues[1].trim()
        if (name.isBlank()) return null
        return when (val result = AppLauncher.open(context, name)) {
            is OpenResult.Opened -> EngineOutcome.Reply("Opening ${result.displayName}.")
            is OpenResult.NotInstalled -> EngineOutcome.Reply(
                "I couldn't find ${result.displayName} on this phone. " +
                    "Would you like me to open its Play Store page?"
            )
            is OpenResult.Multiple -> EngineOutcome.Reply(
                "I found several apps: ${result.matches.joinToString(", ")}. Which one did you mean?"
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
            return openWeb("https://www.youtube.com/results?search_query=" + urlEncode(query), "Searching YouTube for $query.")
        }
        val web = Regex("^(?:search(?: for| the web for)?|google|search google for)\\s+(.+)").find(text)
        if (web != null) {
            val query = web.groupValues[1].trim()
            if (query.isBlank()) return null
            return openWeb(
                "https://www.google.com/search?q=" + urlEncode(query),
                "Searching the web for $query."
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
            EngineOutcome.Reply("I couldn't open the browser on this phone.")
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
        const val HELP_TEXT = "Here's what I can do. Say “open WhatsApp” or “open YouTube” to open apps. " +
            "Say “call Sara” to call a contact, or “call zero three double zero” to dial a number. " +
            "Say “WhatsApp Sara” to send a WhatsApp message, or “text Sara hello” for an SMS. " +
            "Say “set alarm for 7 am”, “set timer for 10 minutes”, or “remind me to drink water in 20 minutes”. " +
            "Say “weather in Lahore”, “what time is it”, or “search for best biryani recipe”. " +
            "For general questions, add a backend URL in Settings and I'll answer with AI."
    }

    class ContactPermissionMissingException : Exception("READ_CONTACTS permission is missing")
}
