package dev.aegisdive.memory

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import dev.aegisdive.safety.BankingBlocklist
import dev.aegisdive.safety.PiiRedactor
import dev.aegisdive.safety.SecretVault
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

@Serializable
data class SavedStep(
    val actionType: String,
    val targetLabel: String,
    val riskClaim: String = "NONE",
)

@Serializable
data class SavedSkill(
    val id: String,
    val title: String,
    val packageName: String,
    val triggerPhrase: String,
    val steps: List<SavedStep>,
    val estimatedSecondsSaved: Int = 12,
    val runCount: Int = 1,
    val createdAtMs: Long = System.currentTimeMillis(),
)

/**
 * Local-only SQLite skill memory with AES-256-GCM field encryption (Android Keystore)
 * and strict zero-SQL-injection parameterized queries.
 *
 * Security invariants (OpenPhoneUse + arXiv:2612.40648 Section 4.4):
 * - NEVER saves tainted runs, banking/UPI packages, risky steps, or high-risk PII.
 * - All serialized step payloads are encrypted via [SecretVault] before hitting SQLite.
 * - Replayed steps STILL pass through Layer-1 SafetyFirewall + FreshnessGuard.
 */
class SkillStore(
    context: Context,
    private val encryptor: (String) -> String,
    private val decryptor: (String) -> String?,
    private val blocklist: BankingBlocklist = BankingBlocklist(),
) {
    private val dbHelper = SkillDbHelper(context.applicationContext)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    constructor(context: Context, vault: SecretVault = SecretVault(context)) : this(
        context = context,
        encryptor = { vault.encryptString(it) },
        decryptor = { vault.decryptString(it) },
    )

    sealed class SaveResult {
        data class Saved(val skill: SavedSkill) : SaveResult()
        data class Rejected(val reason: String) : SaveResult()
    }

    fun saveIfEligible(
        title: String,
        packageName: String,
        triggerPhrase: String,
        steps: List<SavedStep>,
        wasTainted: Boolean,
        hadRiskyStep: Boolean,
        estimatedSecondsSaved: Int = 12,
    ): SaveResult {
        if (wasTainted) return SaveResult.Rejected("Tainted runs (web/external text) are never saved to memory.")
        if (hadRiskyStep) return SaveResult.Rejected("Runs containing risky/confirmed steps are never saved.")
        if (blocklist.isBlocked(packageName) != null) return SaveResult.Rejected("Blocked banking/UPI/security apps cannot be saved.")
        if (steps.isEmpty()) return SaveResult.Rejected("Cannot save an empty skill.")
        if (PiiRedactor.containsHighRiskSecret(title) ||
            PiiRedactor.containsHighRiskSecret(triggerPhrase) ||
            steps.any { PiiRedactor.containsHighRiskSecret(it.targetLabel) }
        ) {
            return SaveResult.Rejected("Detected sensitive PII/credential text; refusing to save.")
        }

        val skill = SavedSkill(
            id = UUID.randomUUID().toString(),
            title = title.trim().take(60),
            packageName = packageName.trim().lowercase().take(120),
            triggerPhrase = triggerPhrase.trim().take(120),
            steps = steps.take(15),
            estimatedSecondsSaved = estimatedSecondsSaved.coerceIn(1, 300),
        )
        val encrypted = encryptor(json.encodeToString(skill))

        val cv = ContentValues().apply {
            put("id", skill.id)
            put("pkg", skill.packageName)
            put("payload_enc", encrypted)
            put("seconds_saved", skill.estimatedSecondsSaved)
            put("run_count", skill.runCount)
            put("created_at", skill.createdAtMs)
        }
        dbHelper.writableDatabase.insertWithOnConflict("skills", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        return SaveResult.Saved(skill)
    }

    fun listAll(): List<SavedSkill> {
        val out = mutableListOf<SavedSkill>()
        dbHelper.readableDatabase.query(
            "skills",
            arrayOf("payload_enc", "run_count"),
            null,
            null,
            null,
            null,
            "created_at DESC",
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val enc = cursor.getString(0) ?: continue
                val runCount = cursor.getInt(1)
                val dec = decryptor(enc) ?: continue
                runCatching { json.decodeFromString(SavedSkill.serializer(), dec).copy(runCount = runCount) }
                    .getOrNull()?.let { out += it }
            }
        }
        return out
    }

    fun findBestMatch(query: String): SavedSkill? {
        val q = query.trim().lowercase()
        if (q.length < 2) return null
        return listAll().firstOrNull {
            val trigger = it.triggerPhrase.lowercase()
            trigger == q || trigger.contains(q) || q.contains(trigger)
        }
    }

    fun incrementUsage(skillId: String) {
        dbHelper.writableDatabase.execSQL(
            "UPDATE skills SET run_count = run_count + 1 WHERE id = ?",
            arrayOf<Any>(skillId),
        )
    }

    fun totalSecondsSaved(): Int {
        var total = 0
        dbHelper.readableDatabase.rawQuery(
            "SELECT COALESCE(SUM(seconds_saved * run_count), 0) FROM skills",
            emptyArray(),
        ).use { c ->
            if (c.moveToFirst()) total = c.getInt(0)
        }
        return total
    }

    fun deleteSkill(skillId: String) {
        dbHelper.writableDatabase.delete("skills", "id = ?", arrayOf(skillId))
    }

    fun deleteAll() {
        dbHelper.writableDatabase.delete("skills", null, null)
    }

    private class SkillDbHelper(context: Context) : SQLiteOpenHelper(context, "aegisdive_skills.db", null, 1) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE skills (
                    id TEXT PRIMARY KEY,
                    pkg TEXT NOT NULL,
                    payload_enc TEXT NOT NULL,
                    seconds_saved INTEGER NOT NULL DEFAULT 12,
                    run_count INTEGER NOT NULL DEFAULT 1,
                    created_at INTEGER NOT NULL
                )
                """.trimIndent()
            )
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
    }
}
