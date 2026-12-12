package dev.shizzi

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class DiagnosticReportTest {
    @Test
    fun `exports session context without automation token`() {
        val report = buildDiagnosticReport(
            """{"verdict":"PASS"}""",
            DiagnosticContext(
                "0.6.0", "16 (API 36)", "Test Device", 0,
                SessionUiState(status = UiStatus.ERROR, lastError = SessionError.VPN_LOST),
                Settings(automationToken = "private-token", vpnMode = VpnMode.ALWAYS),
                emptyList(),
            ),
        )
        val parsed = JSONObject(report)

        assertEquals("PASS", parsed.getJSONObject("probe").getString("verdict"))
        assertEquals(SessionError.VPN_LOST, parsed.getJSONObject("session").getString("lastError"))
        assertFalse(report.contains("private-token"))
    }
}
