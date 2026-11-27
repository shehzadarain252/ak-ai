package com.akai.app.data

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.io.File

/**
 * Chat history persistence. Used ONLY when the user enables
 * "Remember context" in Settings (default OFF). When it is off, the
 * history lives in memory only and is gone when the app closes.
 * The file lives in the app's private internal storage — no other app
 * can read it.
 */
class ChatStore(private val context: Context) {
    private val gson = Gson()
    private val file: File get() = File(context.filesDir, "chat_history.json")

    fun load(): List<ChatMessage> {
        if (!file.exists()) return emptyList()
        return runCatching {
            val type = object : TypeToken<List<ChatMessage>>() {}.type
            gson.fromJson<List<ChatMessage>>(file.readText(), type) ?: emptyList()
        }.getOrDefault(emptyList())
    }

    fun save(messages: List<ChatMessage>) {
        runCatching {
            // Keep the last 100 turns so the file stays small.
            file.writeText(gson.toJson(messages.takeLast(100)))
        }
    }

    fun clear() {
        runCatching { if (file.exists()) file.delete() }
    }
}
