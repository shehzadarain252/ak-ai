package com.akai.app.engine

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.AlarmClock
import android.provider.ContactsContract
import android.provider.MediaStore
import android.provider.Settings

sealed class OpenResult {
    data class Opened(val displayName: String) : OpenResult()
    data class NotInstalled(val displayName: String, val packageName: String?) : OpenResult()
    data class Multiple(val matches: List<String>) : OpenResult()
    data class Failed(val displayName: String, val reason: String) : OpenResult()
}

/**
 * Opens apps by spoken name. Well-known apps map to their package;
 * anything else is looked up in the installed apps by label.
 * If the app is missing, the result says so and carries the package
 * name so the UI can offer the Play Store page — the assistant NEVER
 * pretends it opened an app that is not there.
 */
object AppLauncher {

    /** Spoken name -> package. Null package = a system intent instead. */
    private val KNOWN_APPS: Map<String, String?> = mapOf(
        "whatsapp" to "com.whatsapp",
        "whatsapp business" to "com.whatsapp.w4b",
        "youtube" to "com.google.android.youtube",
        "facebook" to "com.facebook.katana",
        "instagram" to "com.instagram.android",
        "chrome" to "com.android.chrome",
        "gmail" to "com.google.android.gm",
        "google maps" to "com.google.android.apps.maps",
        "maps" to "com.google.android.apps.maps",
        "spotify" to "com.spotify.music",
        "telegram" to "org.telegram.messenger",
        "tiktok" to "com.zhiliaoapp.musically",
        "snapchat" to "com.snapchat.android",
        "twitter" to "com.twitter.android",
        "x" to "com.twitter.android",
        "linkedin" to "com.linkedin.android",
        "camera" to null,
        "settings" to null,
        "contacts" to null,
        "phone" to null,
        "messages" to null,
        "gallery" to null,
        "clock" to null,
        "calculator" to null,
        "calendar" to null,
        "files" to null
    )

    /** Names the speech recognizer often returns instead of the real app name. */
    private val ALIASES: Map<String, String> = mapOf(
        "tik tok" to "tiktok",
        "tick tock" to "tiktok",
        "theek to" to "tiktok",
        "tictok" to "tiktok",
        "tik tok lite" to "tiktok",
        "watsapp" to "whatsapp",
        "whats app" to "whatsapp",
        "whats up" to "whatsapp",
        "yt" to "youtube",
        "u tube" to "youtube"
    )

    fun open(context: Context, spokenName: String, urdu: Boolean = false): OpenResult {
        val query = ALIASES[spokenName.trim().lowercase()] ?: spokenName.trim().lowercase()
        val known = KNOWN_APPS[query]
        if (known != null || KNOWN_APPS.containsKey(query)) {
            return openKnown(context, query, known, urdu)
        }
        // Generic lookup: installed apps whose label matches the words.
        val matches = findInstalledByLabel(context, query)
        return when {
            matches.isEmpty() -> OpenResult.Failed(
                spokenName,
                if (urdu) "Is phone par $spokenName naam ki koi app nahi mili."
                else "I couldn't find an app called $spokenName on this phone."
            )
            matches.size == 1 -> launchPackage(context, matches.first().second, matches.first().first, urdu)
            else -> {
                // Prefer an exact label match.
                val exact = matches.firstOrNull { it.first.lowercase() == query }
                if (exact != null) launchPackage(context, exact.second, exact.first, urdu)
                else OpenResult.Multiple(matches.map { it.first })
            }
        }
    }

    private fun openKnown(context: Context, name: String, packageName: String?, urdu: Boolean): OpenResult {
        if (packageName != null) {
            return launchPackage(context, packageName, prettyName(name), urdu)
        }
        val intent = when (name) {
            "camera" -> Intent(MediaStore.ACTION_IMAGE_CAPTURE)
            "settings" -> Intent(Settings.ACTION_SETTINGS)
            "contacts" -> Intent(Intent.ACTION_VIEW, ContactsContract.Contacts.CONTENT_URI)
            "phone" -> Intent(Intent.ACTION_DIAL)
            "messages" -> Intent(Intent.ACTION_MAIN).apply { type = "vnd.android-dir/mms-sms" }
            "gallery" -> Intent(Intent.ACTION_VIEW).apply { type = "image/*" }
            "clock" -> Intent(AlarmClock.ACTION_SHOW_ALARMS)
            "calculator" -> packageIntent(context, "com.google.android.calculator")
                ?: packageIntent(context, "com.android.calculator2")
            "calendar" -> Intent(Intent.ACTION_VIEW).apply {
                data = Uri.parse("content://com.android.calendar/time")
            }
            "files" -> packageIntent(context, "com.google.android.documentsui")
                ?: packageIntent(context, "com.android.documentsui")
            else -> null
        } ?: return OpenResult.Failed(
            name,
            if (urdu) "Mujhe nahi pata ke $name is phone par kaise kholun."
            else "I don't know how to open $name on this phone."
        )
        return try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            OpenResult.Opened(prettyName(name))
        } catch (e: ActivityNotFoundException) {
            OpenResult.Failed(
                name,
                if (urdu) "Ye app is phone par nahi hai."
                else "That app isn't available on this phone."
            )
        }
    }

    private fun packageIntent(context: Context, packageName: String): Intent? =
        context.packageManager.getLaunchIntentForPackage(packageName)

    private fun launchPackage(
        context: Context,
        packageName: String,
        displayName: String,
        urdu: Boolean = false
    ): OpenResult {
        val intent = context.packageManager.getLaunchIntentForPackage(packageName)
            ?: return OpenResult.NotInstalled(displayName, packageName)
        return try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            OpenResult.Opened(displayName)
        } catch (e: ActivityNotFoundException) {
            OpenResult.Failed(
                displayName,
                if (urdu) "Ye app khul nahi saki." else "That app couldn't be opened."
            )
        }
    }

    /** Opens the Play Store page for a missing app. Returns false if no store is available. */
    fun openPlayStore(context: Context, packageName: String): Boolean {
        val market = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$packageName"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val web = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("https://play.google.com/store/apps/details?id=$packageName")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            context.startActivity(market)
            true
        } catch (_: ActivityNotFoundException) {
            try {
                context.startActivity(web)
                true
            } catch (_: ActivityNotFoundException) {
                false
            }
        }
    }

    private fun findInstalledByLabel(context: Context, query: String): List<Pair<String, String>> {
        val pm: PackageManager = context.packageManager
        val words = query.split(" ").filter { it.isNotBlank() }
        return try {
            pm.getInstalledApplications(PackageManager.GET_META_DATA)
                .mapNotNull { app ->
                    val label = pm.getApplicationLabel(app)?.toString() ?: return@mapNotNull null
                    val lower = label.lowercase()
                    if (words.all { lower.contains(it) }) label to app.packageName else null
                }
                .sortedBy { it.first.length }
                .take(5)
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun prettyName(name: String): String =
        name.split(" ").joinToString(" ") { it.replaceFirstChar(Char::uppercaseChar) }
}
