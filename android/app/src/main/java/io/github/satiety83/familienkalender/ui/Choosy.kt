package io.github.satiety83.familienkalender.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri

/** Paketname der Choosy-App (Essensplaner & Einkaufsliste). */
const val CHOOSY_PACKAGE = "de.choosy.app"

/**
 * Öffnet Choosy. Ist die App nicht installiert, geht es zum Play Store.
 * Choosy bietet keine Schnittstelle, daher nur der Absprung in die App.
 */
fun openChoosy(context: Context) {
    val launch = context.packageManager.getLaunchIntentForPackage(CHOOSY_PACKAGE)
    val intent = launch ?: Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$CHOOSY_PACKAGE"))
    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        context.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        context.startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$CHOOSY_PACKAGE"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
}
