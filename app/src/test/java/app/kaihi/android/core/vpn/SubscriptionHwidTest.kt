package app.kaihi.android.core.vpn

import app.kaihi.android.core.mode.AppMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SubscriptionHwidTest {

    @Test
    fun `validation accepts Remnawave HWID characters and length boundaries`() {
        // Remnawave HWID spec: ^[a-zA-Z0-9=-]{10,64}$
        // https://docs.rw/features/hwid-device-limit
        listOf("0123456789", "a".repeat(64), "a1B2=c3-D4e5", HWID).forEach { value ->
            assertTrue("Expected valid HWID: $value", isValidSubscriptionHwid(value))
        }
    }

    @Test
    fun `validation rejects invalid lengths characters and header injection`() {
        listOf(
            "",
            "123456789",
            "a".repeat(65),
            "valid12345_",
            "valid12345 ",
            "valid12345\r\nX-Evil: 1",
            "кириллица12345",
        ).forEach { value ->
            assertFalse("Expected invalid HWID: $value", isValidSubscriptionHwid(value))
        }
    }

    @Test
    fun `generated HWIDs are distinct valid 32 character lowercase hex strings`() {
        val values = List(100) { generateSubscriptionHwid() }

        values.forEach { value ->
            assertEquals(32, value.length)
            assertTrue(isValidSubscriptionHwid(value))
            assertTrue(value, value.matches(Regex("[0-9a-f]{32}")))
        }
        assertEquals(100, values.toSet().size)
    }

    @Test
    fun `normal mode sends valid HWID regardless of preference`() {
        listOf(true, false).forEach { enabled ->
            assertEquals(HWID, effectiveSubscriptionHwid(HWID, enabled, AppMode.NORMAL))
        }
    }

    @Test
    fun `advanced mode sends valid HWID only when enabled`() {
        assertEquals(HWID, effectiveSubscriptionHwid(HWID, true, AppMode.ADVANCED))
        assertNull(effectiveSubscriptionHwid(HWID, false, AppMode.ADVANCED))
    }

    @Test
    fun `null and invalid HWIDs are omitted in every mode and preference`() {
        listOf(AppMode.NORMAL, AppMode.ADVANCED).forEach { mode ->
            listOf(true, false).forEach { enabled ->
                listOf(null, "", "bad\r\nInjected: 1").forEach { value ->
                    assertNull(effectiveSubscriptionHwid(value, enabled, mode))
                }
            }
        }
    }

    private companion object {
        const val HWID = "0123456789abcdef0123456789abcdef"
    }
}
