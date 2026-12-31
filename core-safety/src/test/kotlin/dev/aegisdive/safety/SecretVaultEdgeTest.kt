package dev.aegisdive.safety

import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SecretVaultEdgeTest {

    @Test
    fun freshInstallEmptyVaultAndMalformedCiphertextsFailClosed() {
        val vault = SecretVault(ApplicationProvider.getApplicationContext())
        vault.clearAllSecrets()

        // Fresh install: no secret stored
        assertNull(vault.getSecret(SecretVault.SLOT_GEMINI_API_KEY))
        assertFalse(vault.hasSecret(SecretVault.SLOT_GEMINI_API_KEY))

        // Blank save clears slot cleanly (does not attempt Keystore encrypt)
        vault.saveSecret(SecretVault.SLOT_GEMINI_API_KEY, "   ")
        assertFalse(vault.hasSecret(SecretVault.SLOT_GEMINI_API_KEY))

        // Malformed ciphertext formats return null safely (never throw or leak)
        assertNull(vault.decryptString(""))
        assertNull(vault.decryptString("no-colon-separator"))
        assertNull(vault.decryptString("a:b:c"))
        assertNull(vault.decryptString("!!!not-base64!!!:!!!also-bad!!!"))

        vault.clearSecret(SecretVault.SLOT_OPENAI_COMPAT_API_KEY)
        vault.clearAllSecrets()
    }
}
