package dev.konraditurbe.osmosis.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ScanDiagnosisTest {
    @Test fun preflightReportsTheFirstActionableBlock() {
        assertEquals(ScanBlock.PERMISSION_PERMANENT, ScanDiagnosis.preflight(false, true, false, true, false))
        assertEquals(ScanBlock.PERMISSION, ScanDiagnosis.preflight(false, false, false, true, false))
        assertEquals(ScanBlock.BLUETOOTH_OFF, ScanDiagnosis.preflight(true, false, false, true, false))
        assertEquals(ScanBlock.LOCATION_OFF, ScanDiagnosis.preflight(true, false, true, true, false))
        assertNull(ScanDiagnosis.preflight(true, false, true, false, false))
        assertNull(ScanDiagnosis.preflight(true, false, true, true, true))
    }

    @Test fun lateFailureDoesNotHideDetectedCameras() {
        assertEquals(ScanStatus.Result(1, 2, 1), ScanDiagnosis.finish(2, 1, 2, 1, 6))
        assertEquals(ScanStatus.Result(1, 2, 0), ScanDiagnosis.finish(1, 1, 2, 0, null))
    }

    @Test fun emptyAndFailedScansOfferDifferentGuidance() {
        fun finish(code: Int?) = ScanDiagnosis.finish(0, 0, 2, 0, code)
        assertEquals(ScanStatus.Empty, finish(null))
        assertEquals(ScanStatus.Blocked(ScanBlock.THROTTLED, 6), finish(6))
        assertEquals(ScanStatus.Blocked(ScanBlock.NO_SCANNER, -1), finish(-1))
        assertEquals(ScanStatus.Blocked(ScanBlock.FAILED, 3), finish(3))
    }

    @Test fun connectionSupersedesOnlyARelevantFinishedFailure() {
        fun stale(status: ScanStatus?, missing: String? = null) =
            ScanDiagnosis.supersededByConnection(status, missing, "AA")
        assertEquals(true, stale(ScanStatus.Empty))
        assertEquals(true, stale(ScanStatus.Empty, "aa"))
        assertEquals(false, stale(ScanStatus.Empty, "BB"))
        assertEquals(false, stale(ScanStatus.Scanning(1)))
        assertEquals(false, stale(ScanStatus.Result(1, 2, 1)))
        assertEquals(false, stale(ScanStatus.Blocked(ScanBlock.PERMISSION)))
        assertEquals(false, stale(null))
    }

    @Test fun recoveryTargetsTheCause() {
        assertEquals(ScanAction.ALLOW, ScanBlock.PERMISSION.action())
        assertEquals(ScanAction.APP_SETTINGS, ScanBlock.PERMISSION_PERMANENT.action())
        assertEquals(ScanAction.ENABLE_BLUETOOTH, ScanBlock.BLUETOOTH_OFF.action())
        assertEquals(ScanAction.LOCATION_SETTINGS, ScanBlock.LOCATION_OFF.action())
        for (failure in listOf(ScanBlock.NO_SCANNER, ScanBlock.THROTTLED, ScanBlock.FAILED)) {
            assertEquals(ScanAction.SCAN_AGAIN, failure.action())
        }
    }
}
