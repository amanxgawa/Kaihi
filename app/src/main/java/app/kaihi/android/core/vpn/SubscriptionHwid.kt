package app.kaihi.android.core.vpn

import app.kaihi.android.core.mode.AppMode
import java.security.SecureRandom

fun isValidSubscriptionHwid(value: String): Boolean = SUBSCRIPTION_HWID_REGEX.matches(value)

fun generateSubscriptionHwid(random: SecureRandom = defaultRandom): String {
    val bytes = ByteArray(16).also(random::nextBytes)
    return buildString(32) {
        bytes.forEach { byte ->
            val value = byte.toInt() and 0xff
            append(HEX_DIGITS[value ushr 4])
            append(HEX_DIGITS[value and 0x0f])
        }
    }
}

fun effectiveSubscriptionHwid(
    hwid: String?,
    hwidEnabled: Boolean,
    mode: AppMode,
): String? {
    val enabled = mode != AppMode.ADVANCED || hwidEnabled
    if (!enabled) return null
    return hwid?.takeIf(::isValidSubscriptionHwid)
}

private val SUBSCRIPTION_HWID_REGEX = Regex("^[a-zA-Z0-9=-]{10,64}$")
private val defaultRandom = SecureRandom()
private const val HEX_DIGITS = "0123456789abcdef"
