package yarr.mapper

import yarr.pojo.*

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AuthStorageTest {
    @Test
    fun authConfigIsDisabledByDefault() {
        Storage.open(":memory:").use { storage ->
            assertEquals(AuthConfig(), storage.getAuthConfig())
        }
    }

    @Test
    fun setsAuthConfig() {
        Storage.open(":memory:").use { storage ->
            assertTrue(storage.setAuthConfig(true, " username ", "password"))
            assertEquals(AuthConfig(enabled = true, username = "username", password = "password"), storage.getAuthConfig())
        }
    }

    @Test
    fun rejectsMissingAuthCredentials() {
        Storage.open(":memory:").use { storage ->
            assertFalse(storage.setAuthConfig(true, "", "password"))
            assertFalse(storage.setAuthConfig(true, "username", ""))
        }
    }

    @Test
    fun disablingAuthClearsCredentials() {
        Storage.open(":memory:").use { storage ->
            assertTrue(storage.setAuthConfig(true, "username", "password"))
            assertTrue(storage.setAuthConfig(false, "", ""))

            assertEquals(AuthConfig(), storage.getAuthConfig())
        }
    }

    @Test
    fun authConfigIsNotExposedInSettings() {
        Storage.open(":memory:").use { storage ->
            assertTrue(storage.setAuthConfig(true, "username", "password"))

            val settings = storage.getSettings()
            assertFalse("auth_enabled" in settings)
            assertFalse("auth_username" in settings)
            assertFalse("auth_password" in settings)
        }
    }
}
