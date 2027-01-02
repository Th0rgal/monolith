package de.mm20.launcher2.ui.starship.relay

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import java.io.File

// Legacy WhatsApp and Telegram archives mark JPEG posters as videos.
internal fun File.isVideoPoster(): Boolean = runCatching {
    inputStream().use { it.read() == 0xff && it.read() == 0xd8 && it.read() == 0xff }
}.getOrDefault(false)

internal fun openWhatsAppChat(context: Context, contactId: Long) {
    val pkg = RelayChannel.WHATSAPP.packageName
    val phones = RelayStore.getIdentitiesForContact(context, contactId)
        .filter { it.channel == RelayChannel.WHATSAPP }
        .mapNotNull { directSmsNumber(it)?.filter(Char::isDigit) }.distinct()
    val phone = phones.singleOrNull()
    val intent = if (phone != null) Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/$phone")).setPackage(pkg)
        else context.packageManager.getLaunchIntentForPackage(pkg)
    if (intent == null || runCatching { context.startActivity(intent) }.isFailure) {
        Toast.makeText(context, "Couldn’t open WhatsApp", Toast.LENGTH_SHORT).show()
    }
}
