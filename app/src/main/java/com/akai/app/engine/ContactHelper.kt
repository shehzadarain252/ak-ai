package com.akai.app.engine

import android.content.Context
import android.provider.ContactsContract

data class ContactResult(val name: String, val number: String)

/**
 * Contact lookup via ContactsContract. The caller must hold
 * READ_CONTACTS — the engine checks and asks for it first.
 */
object ContactHelper {

    /** Finds contacts whose display name contains [query] (case-insensitive). */
    fun findByName(context: Context, query: String): List<ContactResult> {
        val results = LinkedHashMap<String, ContactResult>()
        val uri = ContactsContract.CommonDataKinds.Phone.CONTENT_URI
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER
        )
        val selection = "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?"
        val args = arrayOf("%$query%")
        val sort = "${ContactsContract.CommonDataKinds.Phone.TIMES_CONTACTED} DESC"
        context.contentResolver.query(uri, projection, selection, args, sort)?.use { cursor ->
            val nameIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
            val numIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
            while (cursor.moveToNext()) {
                val name = cursor.getString(nameIdx) ?: continue
                val raw = cursor.getString(numIdx) ?: continue
                val number = normalizeNumber(raw)
                if (number.isBlank()) continue
                // Keep one entry per number (a contact may have several rows).
                results.putIfAbsent(number, ContactResult(name, number))
                if (results.size >= 5) break
            }
        }
        return results.values.toList()
    }

    /** Keeps digits and a leading '+', drops spaces, dashes, brackets. */
    fun normalizeNumber(raw: String): String {
        val trimmed = raw.trim()
        val plus = trimmed.startsWith("+")
        val digits = trimmed.filter(Char::isDigit)
        return if (plus) "+$digits" else digits
    }
}
