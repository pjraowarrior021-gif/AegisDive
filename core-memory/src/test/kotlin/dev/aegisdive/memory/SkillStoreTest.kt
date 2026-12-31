package dev.aegisdive.memory

import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Base64

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SkillStoreTest {

    private fun newStore() = SkillStore(
        context = ApplicationProvider.getApplicationContext(),
        encryptor = { "ENC:" + Base64.getEncoder().encodeToString(it.toByteArray()) },
        decryptor = { raw ->
            if (!raw.startsWith("ENC:")) null
            else String(Base64.getDecoder().decode(raw.removePrefix("ENC:")))
        },
    )

    @Test
    fun refusesTaintedRiskyBankingAndSecretSkills() {
        val store = newStore()
        val steps = listOf(SavedStep("TAP", "Alarm"))

        assertTrue(store.saveIfEligible("Bad1", "com.safe.app", "go", steps, wasTainted = true, hadRiskyStep = false) is SkillStore.SaveResult.Rejected)
        assertTrue(store.saveIfEligible("Bad2", "com.safe.app", "go", steps, wasTainted = false, hadRiskyStep = true) is SkillStore.SaveResult.Rejected)
        assertTrue(store.saveIfEligible("Bad3", "com.phonepe.app", "pay", steps, wasTainted = false, hadRiskyStep = false) is SkillStore.SaveResult.Rejected)
        assertTrue(store.saveIfEligible("Bad4", "com.safe.app", "OTP is 123456", steps, wasTainted = false, hadRiskyStep = false) is SkillStore.SaveResult.Rejected)
        assertEquals(0, store.listAll().size)
    }

    @Test
    fun savesDecryptsMatchesAndTracksSecondsSavedSafely() {
        val store = newStore()
        val saved = store.saveIfEligible(
            title = "Sleep Mode",
            packageName = "com.android.settings",
            triggerPhrase = "sleep mode'; DROP TABLE skills;--", // SQL injection resilience test!
            steps = listOf(SavedStep("TAP", "Do Not Disturb")),
            wasTainted = false,
            hadRiskyStep = false,
            estimatedSecondsSaved = 15,
        )
        assertTrue(saved is SkillStore.SaveResult.Saved)
        val skill = (saved as SkillStore.SaveResult.Saved).skill
        assertNotNull(store.findBestMatch("sleep mode"))
        store.incrementUsage(skill.id)
        assertEquals(30, store.totalSecondsSaved())
        store.deleteAll()
        assertEquals(0, store.listAll().size)
        assertEquals(0, store.totalSecondsSaved())
        assertTrue(store.findBestMatch("a") == null)
        assertTrue(store.saveIfEligible("Empty", "com.safe.app", "go", emptyList(), wasTainted = false, hadRiskyStep = false) is SkillStore.SaveResult.Rejected)

        val sqli = store.saveIfEligible(
            title = "Test' OR '1'='1",
            packageName = "com.android.settings",
            triggerPhrase = "delete test'; DROP TABLE skills;--",
            steps = listOf(SavedStep("TAP", "OK")),
            wasTainted = false,
            hadRiskyStep = false,
        ) as SkillStore.SaveResult.Saved
        store.deleteSkill("nonexistent' OR '1'='1")
        assertEquals(1, store.listAll().size)
        store.deleteSkill(sqli.skill.id)
        assertEquals(0, store.listAll().size)
    }
}
