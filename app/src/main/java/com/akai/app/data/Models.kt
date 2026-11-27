package com.akai.app.data

/** One line in the chat history. Role is "user" or "assistant". */
data class ChatMessage(
    val role: String,
    val text: String,
    val timeMillis: Long = System.currentTimeMillis()
)

/** A reminder the user asked AK AI to remember. */
data class Reminder(
    val id: Long,
    val text: String,
    val timeMillis: Long,
    val createdAt: Long = System.currentTimeMillis()
)

/** What the assistant is doing right now — shown on screen at all times. */
enum class AssistantState {
    IDLE, LISTENING, PROCESSING, SPEAKING
}

/** An action the assistant will only run after the user confirms it. */
sealed class PendingAction {
    /** Call this contact (name shown to the user, number already resolved). */
    data class CallContact(val name: String, val number: String) : PendingAction()

    /** Dial this raw number. */
    data class DialNumber(val number: String) : PendingAction()

    /** Send this SMS text to this number. */
    data class SendSms(val name: String, val number: String, val body: String) : PendingAction()

    /** Open WhatsApp with this prefilled message (user taps Send in WhatsApp). */
    data class WhatsAppSend(val name: String, val number: String, val body: String) : PendingAction()

    /** Waiting for the user to dictate the WhatsApp message body. */
    data class WhatsAppCompose(val name: String, val number: String) : PendingAction()

    /** Waiting for the user to dictate the SMS message body. */
    data class SmsCompose(val name: String, val number: String) : PendingAction()
}
