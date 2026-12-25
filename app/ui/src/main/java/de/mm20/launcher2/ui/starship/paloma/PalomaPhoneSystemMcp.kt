package de.mm20.launcher2.ui.starship.paloma

import de.mm20.launcher2.ui.starship.MonolithDesign
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.ContactsContract
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.json.JSONObject

/**
 * Native Android system, context, and dynamic app-discovery MCP handlers for Paloma.
 */
object PalomaPhoneSystemMcp {

    private val SEMANTIC_SHORTCUTS = mapOf(
        "mail" to "ch.protonmail.android",
        "email" to "ch.protonmail.android",
        "proton" to "ch.protonmail.android",
        "protonmail" to "ch.protonmail.android",
        "proton mail" to "ch.protonmail.android",
        "browser" to "com.android.chrome",
        "chrome" to "com.android.chrome",
        "music" to "com.spotify.music",
        "spotify" to "com.spotify.music",
        "notes" to MonolithDesign.SCRIBE_PACKAGE,
        "scribe" to MonolithDesign.SCRIBE_PACKAGE,
        "orb" to "md.thomas.orb.preview",
        "sidesystem" to "md.thomas.sidesystem",
        "camera" to "com.motorola.camera5",
        "gallery" to "md.th0rgal.foliophotos",
        "photos" to "md.th0rgal.foliophotos",
        "folio" to "md.th0rgal.foliophotos",
        "x" to "com.twitter.android",
        "twitter" to "com.twitter.android",
        "settings" to "com.android.settings",
    )

    fun resolveAndOpenApp(context: Context, raw: String, displayId: Int): String {
        val query = raw.trim()
        if (query.isEmpty()) return "Empty app name."
        val key = query.lowercase(Locale.US)
        val pm = context.packageManager

        // 1. Direct package name or semantic shortcut
        val directPkg = SEMANTIC_SHORTCUTS[key]?.let { MonolithDesign.resolvePackage(context, it) } ?: query
        pm.getLaunchIntentForPackage(directPkg)?.let { intent ->
            return launchIntentOnDisplay(context, intent, displayId, directPkg)
        }

        // 2. Dynamic PackageManager fuzzy search across all launchable apps
        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(launcherIntent, 0)
            .mapNotNull { ri ->
                val pkg = ri.activityInfo?.packageName ?: return@mapNotNull null
                val label = ri.loadLabel(pm)?.toString()?.trim().orEmpty()
                label to pkg
            }
            .distinctBy { it.second }

        val exact = apps.firstOrNull { (label, pkg) ->
            label.equals(query, ignoreCase = true) || pkg.equals(query, ignoreCase = true)
        }
        val prefix = exact ?: apps.firstOrNull { (label, _) ->
            label.lowercase(Locale.US).startsWith(key)
        }
        val contains = prefix ?: apps.firstOrNull { (label, pkg) ->
            label.lowercase(Locale.US).contains(key) || pkg.lowercase(Locale.US).contains(key)
        }

        if (contains != null) {
            val (label, pkg) = contains
            val intent = pm.getLaunchIntentForPackage(pkg)
                ?: return "Found '$label' ($pkg) but it has no launch intent."
            return launchIntentOnDisplay(context, intent, displayId, "$label ($pkg)")
        }

        // 3. Helpful fallback: suggest closest installed apps
        val tokens = key.split(Regex("\\s+")).filter { it.length >= 2 }
        val suggestions = apps
            .filter { (label, pkg) ->
                val low = "${label.lowercase(Locale.US)} ${pkg.lowercase(Locale.US)}"
                tokens.any { low.contains(it) }
            }
            .ifEmpty { apps.take(8) }
            .take(5)
            .joinToString(", ") { (label, pkg) -> "$label ($pkg)" }
        return "App '$query' not found. Closest installed: $suggestions"
    }

    private fun launchIntentOnDisplay(context: Context, intent: Intent, displayId: Int, label: String): String {
        return try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (displayId != 0) {
                val opts = android.app.ActivityOptions.makeBasic().setLaunchDisplayId(displayId).toBundle()
                context.startActivity(intent, opts)
            } else {
                context.startActivity(intent)
            }
            Thread.sleep(600L)
            "Opened $label on display $displayId."
        } catch (t: Throwable) {
            "Failed to open $label: ${t.message?.take(80)}"
        }
    }

    fun readContext(context: Context, type: String, query: String): String {
        return when (type.trim().lowercase(Locale.US)) {
            "notifications" -> readNotifications()
            "calendar" -> readCalendar(context)
            "contacts" -> searchContacts(context, query)
            "clipboard" -> readClipboard(context)
            "recent_files" -> listRecentFiles()
            else -> "Unknown context type '$type'. Use: notifications, calendar, contacts, clipboard, recent_files."
        }
    }

    fun runSystemAction(context: Context, action: String, args: JSONObject, displayId: Int): String {
        return when (action.trim().lowercase(Locale.US)) {
            "timer" -> {
                val secs = args.optString("value").toIntOrNull() ?: 60
                val label = args.optString("label", "").trim()
                val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
                    putExtra(AlarmClock.EXTRA_LENGTH, secs.coerceAtLeast(1))
                    if (label.isNotEmpty()) putExtra(AlarmClock.EXTRA_MESSAGE, label)
                    putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                try {
                    context.startActivity(intent)
                    "Started timer for ${secs}s${if (label.isNotEmpty()) " ($label)" else ""}."
                } catch (t: Throwable) {
                    "Timer failed: ${t.message?.take(60)}"
                }
            }
            "alarm" -> {
                val raw = args.optString("value", "").trim()
                val parts = raw.split(":")
                val hour = parts.getOrNull(0)?.toIntOrNull()
                val min = parts.getOrNull(1)?.toIntOrNull() ?: 0
                if (hour == null || hour !in 0..23 || min !in 0..59) {
                    return "Invalid alarm time '$raw'. Use HH:MM (24h)."
                }
                val label = args.optString("label", "").trim()
                val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                    putExtra(AlarmClock.EXTRA_HOUR, hour)
                    putExtra(AlarmClock.EXTRA_MINUTES, min)
                    if (label.isNotEmpty()) putExtra(AlarmClock.EXTRA_MESSAGE, label)
                    putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                try {
                    context.startActivity(intent)
                    "Set alarm for %02d:%02d%s.".format(hour, min, if (label.isNotEmpty()) " ($label)" else "")
                } catch (t: Throwable) {
                    "Alarm failed: ${t.message?.take(60)}"
                }
            }
            "flashlight" -> {
                val on = args.optString("value", "on").trim().lowercase(Locale.US) !in listOf("off", "false", "0", "disable")
                try {
                    val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
                    val camId = cm.cameraIdList.firstOrNull { id ->
                        val c = cm.getCameraCharacteristics(id)
                        c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true &&
                            c.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
                    } ?: return "No flashlight camera found."
                    cm.setTorchMode(camId, on)
                    "Flashlight turned ${if (on) "ON" else "OFF"}."
                } catch (t: Throwable) {
                    "Flashlight failed: ${t.message?.take(60)}"
                }
            }
            "volume" -> {
                val raw = args.optString("value", "").trim().lowercase(Locale.US)
                val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                val cur = am.getStreamVolume(AudioManager.STREAM_MUSIC)
                val target = when (raw) {
                    "up" -> (cur + 2).coerceAtMost(max)
                    "down" -> (cur - 2).coerceAtLeast(0)
                    "mute", "0" -> 0
                    else -> {
                        val pct = raw.removeSuffix("%").toIntOrNull()
                        if (pct != null) ((pct.coerceIn(0, 100) / 100f) * max).toInt() else cur
                    }
                }
                am.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
                val pctNow = if (max > 0) (target * 100) / max else 0
                "Media volume set to $pctNow%."
            }
            "brightness" -> {
                val raw = args.optString("value", "50").trim().removeSuffix("%")
                val pct = raw.toIntOrNull()?.coerceIn(1, 100) ?: 50
                val level = ((pct / 100f) * 255f).toInt().coerceIn(5, 255)
                PalomaMcpClients.runRoot("settings put system screen_brightness_mode 0 && settings put system screen_brightness $level")
                "Screen brightness set to $pct%."
            }
            "wifi" -> {
                val on = args.optString("value", "on").trim().lowercase(Locale.US) !in listOf("off", "false", "0", "disable")
                PalomaMcpClients.runRoot("svc wifi ${if (on) "enable" else "disable"}")
                "Wi-Fi ${if (on) "enabled" else "disabled"}."
            }
            "bluetooth" -> {
                val on = args.optString("value", "on").trim().lowercase(Locale.US) !in listOf("off", "false", "0", "disable")
                PalomaMcpClients.runRoot("svc bluetooth ${if (on) "enable" else "disable"}")
                "Bluetooth ${if (on) "enabled" else "disabled"}."
            }
            "dnd" -> {
                val on = args.optString("value", "on").trim().lowercase(Locale.US) !in listOf("off", "false", "0", "disable")
                PalomaMcpClients.runRoot("cmd notification set_dnd ${if (on) "priority" else "off"}")
                "Do Not Disturb ${if (on) "enabled" else "disabled"}."
            }
            "clipboard_set" -> {
                val text = args.optString("value", "")
                writeClipboard(context, text)
                "Copied ${text.length} chars to clipboard."
            }
            "compose_email" -> {
                val to = args.optString("to", "").trim()
                val subject = args.optString("subject", "").trim()
                val body = args.optString("body", "").trim()
                val uri = Uri.parse(
                    "mailto:${Uri.encode(to)}?subject=${Uri.encode(subject)}&body=${Uri.encode(body)}"
                )
                val intent = Intent(Intent.ACTION_SENDTO, uri).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    if (context.packageManager.getLaunchIntentForPackage("ch.protonmail.android") != null) {
                        setPackage("ch.protonmail.android")
                    }
                }
                launchIntentOnDisplay(context, intent, displayId, "Proton Mail composer")
            }
            "share_file" -> {
                val path = args.optString("path", "").trim()
                val targetApp = args.optString("value", args.optString("label", "")).trim().lowercase(Locale.US)
                val file = File(path)
                if (!file.exists()) return "File not found: $path"
                val mime = when (file.extension.lowercase(Locale.US)) {
                    "jpg", "jpeg" -> "image/jpeg"
                    "png" -> "image/png"
                    "webp" -> "image/webp"
                    "pdf" -> "application/pdf"
                    "mp4" -> "video/mp4"
                    else -> "*/*"
                }
                val uri = Uri.fromFile(file)
                val targetPkg = when {
                    targetApp.contains("whatsapp") -> "com.whatsapp"
                    targetApp.contains("telegram") -> "org.telegram.messenger"
                    targetApp.contains("signal") -> "org.thoughtcrime.securesms"
                    else -> null
                }
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = mime
                    putExtra(Intent.EXTRA_STREAM, uri)
                    if (targetPkg != null) setPackage(targetPkg)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                val launch = if (targetPkg != null) intent else Intent.createChooser(intent, "Share ${file.name}")
                launchIntentOnDisplay(context, launch, displayId, "Share ${file.name}${if (targetPkg != null) " to $targetPkg" else ""}")
            }
            else -> "Unknown system action '$action'."
        }
    }

    private fun readNotifications(): String {
        return try {
            val out = PalomaMcpClients.runRootCapture(
                "dumpsys notification --noredact | grep -E 'pkg=|android.title=|android.text=' | head -n 24"
            )
            out.ifBlank { "No unread notifications." }.take(1800)
        } catch (_: Throwable) {
            "No unread notifications."
        }
    }

    private fun readCalendar(context: Context): String {
        return try {
            val now = System.currentTimeMillis()
            val end = now + 48L * 3600L * 1000L
            val builder = CalendarContract.Instances.CONTENT_URI.buildUpon()
            ContentUris.appendId(builder, now)
            ContentUris.appendId(builder, end)
            val fmt = SimpleDateFormat("EEE HH:mm", Locale.getDefault())
            val lines = mutableListOf<String>()
            context.contentResolver.query(
                builder.build(),
                arrayOf(CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN),
                "${CalendarContract.Instances.VISIBLE} = 1",
                null,
                "${CalendarContract.Instances.BEGIN} ASC",
            )?.use { c ->
                while (c.moveToNext() && lines.size < 10) {
                    val title = c.getString(0)?.takeIf { it.isNotBlank() } ?: continue
                    val begin = c.getLong(1)
                    lines.add("${fmt.format(Date(begin))} — $title")
                }
            }
            if (lines.isEmpty()) "No events in the next 48 hours." else lines.joinToString("\n")
        } catch (_: Throwable) {
            "Calendar permission unavailable."
        }
    }

    private fun searchContacts(context: Context, query: String): String {
        val q = query.trim()
        return try {
            val lines = mutableListOf<String>()
            val sel = if (q.isNotEmpty()) "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?" else null
            val selArgs = if (q.isNotEmpty()) arrayOf("%$q%") else null
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Phone.NUMBER,
                ),
                sel,
                selArgs,
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC",
            )?.use { c ->
                while (c.moveToNext() && lines.size < 10) {
                    val name = c.getString(0).orEmpty()
                    val num = c.getString(1).orEmpty()
                    if (name.isNotBlank()) lines.add("$name: $num")
                }
            }
            // Also search emails
            val emailSel = if (q.isNotEmpty()) "${ContactsContract.CommonDataKinds.Email.DISPLAY_NAME} LIKE ?" else null
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Email.CONTENT_URI,
                arrayOf(
                    ContactsContract.CommonDataKinds.Email.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Email.ADDRESS,
                ),
                emailSel,
                selArgs,
                "${ContactsContract.CommonDataKinds.Email.DISPLAY_NAME} ASC",
            )?.use { c ->
                while (c.moveToNext() && lines.size < 15) {
                    val name = c.getString(0).orEmpty()
                    val addr = c.getString(1).orEmpty()
                    if (addr.isNotBlank()) lines.add("$name <$addr>")
                }
            }
            if (lines.isEmpty()) "No contacts found${if (q.isNotEmpty()) " matching '$q'" else ""}." else lines.distinct().joinToString("\n")
        } catch (_: Throwable) {
            "Contacts permission unavailable."
        }
    }

    private fun readClipboard(context: Context): String {
        var result = ""
        val latch = CountDownLatch(1)
        Handler(Looper.getMainLooper()).post {
            try {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                result = cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
            } catch (_: Throwable) {
            } finally {
                latch.countDown()
            }
        }
        latch.await(2, TimeUnit.SECONDS)
        return result.ifBlank { "Clipboard is empty." }.take(1200)
    }

    private fun writeClipboard(context: Context, text: String) {
        val latch = CountDownLatch(1)
        Handler(Looper.getMainLooper()).post {
            try {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("Paloma", text))
            } catch (_: Throwable) {
            } finally {
                latch.countDown()
            }
        }
        latch.await(2, TimeUnit.SECONDS)
    }

    private fun listRecentFiles(): String {
        return try {
            val dirs = listOf(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM),
            )
            val files = dirs.flatMap { d ->
                d?.listFiles()?.filter { it.isFile } ?: emptyList()
            }.sortedByDescending { it.lastModified() }.take(10)
            if (files.isEmpty()) "No recent files in Download/Pictures/DCIM."
            else files.joinToString("\n") { "${it.absolutePath} (${it.length() / 1024} KB)" }
        } catch (t: Throwable) {
            "Unable to list recent files: ${t.message?.take(60)}"
        }
    }
}
