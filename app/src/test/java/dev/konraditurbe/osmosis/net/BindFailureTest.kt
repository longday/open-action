package dev.konraditurbe.osmosis.net

import org.junit.Assert.assertEquals
import org.junit.Test

class BindFailureTest {
    @Test fun distinguishesUnknownVpnFromNoVpnAndKeepsSocketDiagnosis() {
        for ((vpn, state) in listOf(true to "yes", false to "no", null to "unknown")) {
            assertEquals("VPN active: $state, single-socket bind: worked", BindFailure(vpn, null).describe())
            assertEquals("VPN active: $state, single-socket bind: EPERM", BindFailure(vpn, "EPERM").describe())
        }
    }
}
