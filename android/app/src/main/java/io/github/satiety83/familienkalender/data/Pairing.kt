package io.github.satiety83.familienkalender.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import com.google.android.gms.common.moduleinstall.ModuleInstall
import com.google.android.gms.common.moduleinstall.ModuleInstallRequest
import com.google.mlkit.common.MlKitException
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter

/**
 * Weitere Geräte verbinden: Ein eingerichtetes Gerät zeigt einen QR-Code mit Server-Adresse und
 * Familien-Code, das neue Gerät scannt ihn. Format: `familienkalender://verbinden?server=…&code=…`
 */
object Pairing {
    private const val SCHEME = "familienkalender"
    private const val HOST = "verbinden"

    data class Data(val server: String, val code: String)

    fun encode(server: String, code: String): String =
        Uri.Builder().scheme(SCHEME).authority(HOST)
            .appendQueryParameter("server", server)
            .appendQueryParameter("code", code)
            .build().toString()

    /** null, wenn der Text kein Einrichtungs-Code dieser App ist. */
    fun parse(text: String): Data? {
        val uri = runCatching { Uri.parse(text.trim()) }.getOrNull() ?: return null
        if (uri.scheme != SCHEME || uri.authority != HOST) return null
        val server = uri.getQueryParameter("server")?.trim().orEmpty()
        val code = uri.getQueryParameter("code")?.trim().orEmpty()
        if (code.isEmpty()) return null
        return Data(server, code)
    }

    fun qrBitmap(text: String, size: Int = 720): Bitmap {
        val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, mapOf(EncodeHintType.MARGIN to 2))
        val pixels = IntArray(size * size) { i -> if (matrix[i % size, i / size]) Color.BLACK else Color.WHITE }
        return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
    }

    /**
     * Öffnet den QR-Scanner der Google-Play-Dienste (braucht keine Kamera-Berechtigung).
     * [onResult] bekommt den gelesenen Text, [onError] eine Meldung; Abbrechen meldet nichts.
     */
    fun scan(context: Context, onResult: (String) -> Unit, onError: (String) -> Unit) {
        val options = GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()
        val scanner = GmsBarcodeScanning.getClient(context, options)
        // Das Scanner-Modul wird beim ersten Mal von den Play-Diensten nachgeladen.
        ModuleInstall.getClient(context)
            .installModules(ModuleInstallRequest.newBuilder().addApi(scanner).build())
            .addOnFailureListener { }
        scanner.startScan()
            .addOnSuccessListener { code -> code.rawValue?.let(onResult) ?: onError("QR-Code nicht lesbar") }
            .addOnFailureListener { e ->
                // Zurück-Taste im Scanner zählt als Abbruch, nicht als Fehler.
                if ((e as? MlKitException)?.errorCode == MlKitException.CODE_SCANNER_CANCELLED) return@addOnFailureListener
                onError("QR-Scanner nicht verfügbar. Bitte den Familien-Code eingeben.")
            }
    }
}
