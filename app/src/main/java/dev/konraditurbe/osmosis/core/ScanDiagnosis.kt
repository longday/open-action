package dev.konraditurbe.osmosis.core

internal enum class ScanBlock {
    PERMISSION, PERMISSION_PERMANENT, BLUETOOTH_OFF, LOCATION_OFF, NO_SCANNER, THROTTLED, FAILED;

    fun action() = when (this) {
        PERMISSION -> ScanAction.ALLOW
        PERMISSION_PERMANENT -> ScanAction.APP_SETTINGS
        BLUETOOTH_OFF -> ScanAction.ENABLE_BLUETOOTH
        LOCATION_OFF -> ScanAction.LOCATION_SETTINGS
        NO_SCANNER, THROTTLED, FAILED -> ScanAction.SCAN_AGAIN
    }
}

internal enum class ScanAction { ALLOW, APP_SETTINGS, ENABLE_BLUETOOTH, LOCATION_SETTINGS, SCAN_AGAIN }

internal sealed interface ScanStatus {
    data class Scanning(val found: Int) : ScanStatus
    data class Result(val inRange: Int, val saved: Int, val new: Int) : ScanStatus
    data object Empty : ScanStatus
    data class Blocked(val block: ScanBlock, val code: Int? = null) : ScanStatus
}

internal object ScanDiagnosis {
    const val FAILED_NO_SCANNER = -1

    fun supersededByConnection(status: ScanStatus?, missingFiles: String?, address: String?): Boolean =
        status == ScanStatus.Empty && (missingFiles == null || missingFiles.equals(address, ignoreCase = true))

    fun preflight(
        granted: Boolean,
        permanentlyDenied: Boolean,
        bluetoothEnabled: Boolean,
        locationRequired: Boolean,
        locationEnabled: Boolean,
    ): ScanBlock? = when {
        !granted && permanentlyDenied -> ScanBlock.PERMISSION_PERMANENT
        !granted -> ScanBlock.PERMISSION
        !bluetoothEnabled -> ScanBlock.BLUETOOTH_OFF
        locationRequired && !locationEnabled -> ScanBlock.LOCATION_OFF
        else -> null
    }

    fun fromFailureCode(code: Int) = when (code) {
        6 -> ScanBlock.THROTTLED // Not a public constant on API 29.
        FAILED_NO_SCANNER -> ScanBlock.NO_SCANNER
        else -> ScanBlock.FAILED
    }

    fun finish(hits: Int, savedInRange: Int, saved: Int, newCount: Int, failureCode: Int?): ScanStatus = when {
        hits > 0 -> ScanStatus.Result(savedInRange, saved, newCount)
        failureCode != null -> ScanStatus.Blocked(fromFailureCode(failureCode), failureCode)
        else -> ScanStatus.Empty
    }
}
