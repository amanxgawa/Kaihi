package app.kaihi.android.core.vpn.configfactory

import app.kaihi.android.core.vpn.spec.FinalMaskObject
import app.kaihi.android.core.vpn.spec.MaskObject
import app.kaihi.android.core.vpn.spec.RawObject
import app.kaihi.android.core.vpn.spec.RealityObject
import app.kaihi.android.core.vpn.spec.StreamSettingsObject
import app.kaihi.android.core.vpn.spec.TlsObject
import app.kaihi.android.core.vpn.spec.XrayFingerprint
import app.kaihi.android.core.vpn.spec.XraySecurity
import app.kaihi.android.core.vpn.spec.XrayTransport
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

object XrayTransportFactory {
    const val DEFAULT_XHTTP_PATH = "/"

    fun streamSettings(
        transport: XrayTransport,
        security: XraySecurity,
        fingerprint: XrayFingerprint,
        xmuxMaxConcurrency: Int?,
        fragmentEnabled: Boolean,
    ): StreamSettingsObject {
        val streamSettings = when (transport) {
            is XrayTransport.Xhttp -> StreamSettingsObject(
                method = "xhttp",
                xhttpSettings = jsonObjectOf(
                    "path" to transport.path,
                    "mode" to transport.mode.wireValue,
                    "extra" to jsonObjectOf(
                        "xmux" to jsonObjectOf(
                            "maxConcurrency" to (xmuxMaxConcurrency ?: XMUX_DEFAULT_MAX_CONCURRENCY),
                            "hMaxRequestTimes" to XMUX_DEFAULT_MAX_REQUEST_TIMES,
                            "hMaxReusableSecs" to XMUX_DEFAULT_MAX_REUSABLE_SECS,
                        ),
                    ),
                ),
            )
            is XrayTransport.Raw -> StreamSettingsObject(method = "raw", rawSettings = RawObject())
            // Xray v26.10.31 deprecates WebSocket, HTTPUpgrade and gRPC in favour of XHTTP.
            is XrayTransport.WebSocket -> StreamSettingsObject(
                method = "ws",
                wsSettings = buildJsonObject {
                    put("path", transport.path)
                    transport.host?.let { put("host", it) }
                },
            )
            is XrayTransport.HttpUpgrade -> StreamSettingsObject(
                method = "httpupgrade",
                httpupgradeSettings = buildJsonObject {
                    put("path", transport.path)
                    transport.host?.let { put("host", it) }
                },
            )
            is XrayTransport.Grpc -> StreamSettingsObject(
                method = "grpc",
                grpcSettings = buildJsonObject {
                    put("serviceName", transport.serviceName)
                    put("multiMode", transport.multiMode)
                    transport.authority?.let { put("authority", it) }
                },
            )
        }
        val (securityName, realitySettings, tlsSettings) = when (security) {
            is XraySecurity.Reality -> Triple(
                "reality",
                RealityObject(
                    serverName = security.serverName,
                    fingerprint = fingerprint.wireValue,
                    password = security.publicKey,
                    shortId = security.shortId,
                ),
                null,
            )
            is XraySecurity.Tls -> Triple(
                "tls",
                null,
                TlsObject(serverName = security.serverName, allowInsecure = security.allowInsecure),
            )
        }
        return streamSettings.copy(
            security = securityName,
            realitySettings = realitySettings,
            tlsSettings = tlsSettings,
            finalmask = if (fragmentEnabled) {
                FinalMaskObject(
                    tcp = listOf(
                        MaskObject(
                            type = "fragment",
                            settings = jsonObjectOf(
                                "packets" to FRAGMENT_PACKETS,
                                "lengths" to JsonArray(listOf(JsonPrimitive(FRAGMENT_LENGTHS))),
                                "delays" to JsonArray(listOf(JsonPrimitive(FRAGMENT_DELAYS))),
                            ),
                        ),
                    ),
                )
            } else {
                null
            },
        )
    }

    fun serverXhttpRealityStreamSettings(reality: RealityObject): StreamSettingsObject =
        StreamSettingsObject(
            method = "xhttp",
            security = "reality",
            xhttpSettings = jsonObjectOf("path" to DEFAULT_XHTTP_PATH),
            realitySettings = reality,
        )

    // Xray's documented xmux default from the XHTTP guide (XTLS/Xray-core discussion #4113).
    private const val XMUX_DEFAULT_MAX_CONCURRENCY = "16-32"
    // Xray's documented xmux default from the XHTTP guide (XTLS/Xray-core discussion #4113).
    private const val XMUX_DEFAULT_MAX_REQUEST_TIMES = "600-900"
    // Xray's documented xmux default from the XHTTP guide (XTLS/Xray-core discussion #4113).
    private const val XMUX_DEFAULT_MAX_REUSABLE_SECS = "1800-3000"
    // "tlshello" targets only the TLS ClientHello; the length and delay ranges are Kaihi's choice,
    // not Xray defaults.
    private const val FRAGMENT_PACKETS = "tlshello"
    private const val FRAGMENT_LENGTHS = "100-200"
    private const val FRAGMENT_DELAYS = "10-20"
}
