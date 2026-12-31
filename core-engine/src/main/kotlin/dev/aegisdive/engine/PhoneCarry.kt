package dev.aegisdive.engine

import dev.aegisdive.safety.PiiRedactor

/**
 * In-memory per-turn text carry store (inspired by itzmejanak/iCode PhoneCarry).
 *
 * Replaces fragile ClipboardManager writes/reads so AegisDive NEVER:
 * - triggers Android's "pasted from your clipboard" toast on launch
 * - accidentally reads OTPs/passwords copied by the user
 * - overwrites what the user already had in their clipboard
 */
class PhoneCarry {
    private val slots = LinkedHashMap<String, String>()

    @Synchronized
    fun store(name: String, value: String): Boolean {
        if (name.isBlank() || PiiRedactor.containsHighRiskSecret(value)) return false
        slots[name.trim()] = value.take(2_000)
        while (slots.size > MAX_SLOTS) {
            val firstKey = slots.keys.first()
            slots.remove(firstKey)
        }
        return true
    }

    @Synchronized
    fun retrieve(name: String): String? = slots[name.trim()]

    @Synchronized
    fun clear() {
        slots.clear()
    }

    companion object {
        private const val MAX_SLOTS = 8
    }
}
