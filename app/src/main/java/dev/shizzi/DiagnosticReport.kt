package dev.shizzi

import org.json.JSONArray
import org.json.JSONObject

data class DiagnosticContext(
    val appVersion: String,
    val androidVersion: String,
    val device: String,
    val shizukuUid: Int?,
    val session: SessionUiState,
    val settings: Settings,
    val compatibility: List<CapabilityResult>,
)

/** An exportable snapshot without the automation token or custom DNS entries. */
fun buildDiagnosticReport(probe: String, context: DiagnosticContext): String = JSONObject().apply {
    put("formatVersion", 1)
    put("appVersion", context.appVersion)
    put("androidVersion", context.androidVersion)
    put("device", context.device)
    put("shizukuUid", context.shizukuUid ?: JSONObject.NULL)
    put("session", JSONObject().apply {
        put("status", context.session.status.name)
        put("detail", context.session.detail)
        put("lastError", context.session.lastError)
        put("isVpnBound", context.session.isVpnBound)
        put("isVpnBypassed", context.session.isVpnBypassed)
        put("isWaitingForVpn", context.session.isWaitingForVpn)
        put("clientCount", context.session.clientCount)
        put("isTrafficAggregatedAtTunnel", context.session.isTrafficAggregatedAtTunnel)
        put("bytesUp", context.session.traffic.up)
        put("bytesDown", context.session.traffic.down)
    })
    put("preferences", JSONObject().apply {
        put("vpnMode", context.settings.vpnMode.name)
        put("autoResumeVpn", context.settings.autoResumeVpn)
        put("wifiHotspot", context.settings.sharing.isWifiHotspotOn)
        put("wiredTethering", context.settings.sharing.wired.name)
    })
    put("compatibility", JSONArray(context.compatibility.map { result -> JSONObject().apply {
        put("capability", result.capability.name)
        put("present", result.isPresent)
        put("detail", result.detail)
    } }))
    put("probe", runCatching { JSONObject(probe) }.getOrElse { JSONObject().put("raw", probe) })
}.toString(2)
