package com.jobscout.android.ui

import android.content.Context
import com.google.android.gms.common.moduleinstall.InstallStatusListener
import com.google.android.gms.common.moduleinstall.ModuleInstall
import com.google.android.gms.common.moduleinstall.ModuleInstallRequest
import com.google.android.gms.common.moduleinstall.ModuleInstallStatusUpdate
import com.google.android.gms.common.moduleinstall.ModuleInstallStatusUpdate.InstallState
import com.google.mlkit.common.MlKitException
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions

/**
 * Scans the pairing QR code on the PC's Phone sync page with Google Play services' code scanner.
 * Play services shows the camera itself, so the app needs no camera permission.
 *
 * The scanner isn't inside the APK: Play services downloads it the first time. [scanPairingQr]
 * asks for it, says so while it downloads, and opens the camera once it's there.
 */
object QrScanner {

    private const val OR_TYPE = "or type the address and code from your PC below instead."

    fun scanPairingQr(
        context: Context,
        /** A short note while the scanner downloads. */
        onNotice: (String) -> Unit,
        /** The text of the QR code that was scanned. */
        onScanned: (String) -> Unit,
        /** The scanner couldn't open or read anything. Closing it without scanning is not a problem. */
        onProblem: (String) -> Unit
    ) {
        val options = GmsBarcodeScannerOptions.Builder()
            .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
            .enableAutoZoom()
            .build()
        val scanner = GmsBarcodeScanning.getClient(context, options)
        val installer = ModuleInstall.getClient(context)

        fun openCamera() {
            scanner.startScan()
                .addOnSuccessListener { barcode ->
                    val text = barcode.rawValue
                    if (text.isNullOrBlank()) {
                        onProblem("That QR code was empty. On your PC open You > Phone sync and choose Show QR code.")
                    } else {
                        onScanned(text)
                    }
                }
                .addOnFailureListener { e -> onProblem(problemMessage(e)) }
        }

        val listener = object : InstallStatusListener {
            override fun onInstallStatusUpdated(update: ModuleInstallStatusUpdate) {
                when (update.installState) {
                    InstallState.STATE_COMPLETED -> {
                        installer.unregisterListener(this)
                        openCamera()
                    }
                    InstallState.STATE_FAILED, InstallState.STATE_CANCELED -> {
                        installer.unregisterListener(this)
                        onProblem("Couldn't get the QR scanner from Google Play services. Check this phone's internet connection, $OR_TYPE")
                    }
                }
            }
        }
        val request = ModuleInstallRequest.newBuilder()
            .addApi(scanner)
            .setListener(listener)
            .build()
        installer.installModules(request)
            .addOnSuccessListener { response ->
                if (response.areModulesAlreadyInstalled()) {
                    installer.unregisterListener(listener)
                    openCamera()
                } else {
                    onNotice("Getting the QR scanner from Google Play services. The camera opens when it's ready.")
                }
            }
            .addOnFailureListener { e ->
                installer.unregisterListener(listener)
                onProblem(problemMessage(e))
            }
    }

    private fun problemMessage(e: Exception): String =
        when ((e as? MlKitException)?.errorCode) {
            MlKitException.CODE_SCANNER_UNAVAILABLE, MlKitException.UNAVAILABLE ->
                "The QR scanner is still downloading from Google Play services. Try again in a minute, $OR_TYPE"
            MlKitException.CODE_SCANNER_GOOGLE_PLAY_SERVICES_VERSION_TOO_OLD ->
                "Google Play services on this phone is too old for the QR scanner. Update it from the Play Store, $OR_TYPE"
            else -> "Couldn't open the QR scanner (${e.message ?: e.javaClass.simpleName}). Try again, $OR_TYPE"
        }
}
