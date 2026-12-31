package dev.aegisdive.engine

/**
 * Zero-LLM, zero-latency instant intent router for English + Hinglish/Hindi commands.
 * Saves API quota (especially Gemini Live 1's 20 RPD Free Tier!) and works 100% offline.
 */
object LocalIntentRouter {

    sealed class LocalCommand {
        data object StopNow : LocalCommand()
        data object PauseNow : LocalCommand()
        data object ResumeNow : LocalCommand()
        data object GoHome : LocalCommand()
        data object GoBack : LocalCommand()
        data object ShowRecents : LocalCommand()
        data class OpenAppByName(val appName: String) : LocalCommand()
        data class SetTimerSeconds(val seconds: Int, val label: String = "") : LocalCommand()
        data class SetAlarm(val hour: Int, val minute: Int) : LocalCommand()
        data class SwitchMode(val mode: AgentMode) : LocalCommand()
    }

    private val STOP_WORDS = setOf(
        "stop", "cancel", "abort", "halt", "quit", "end",
        "ruko", "ruk", "rok", "band karo", "bas karo", "chhodo", "रोको", "रुको", "बंद करो",
    )
    private val PAUSE_WORDS = setOf("pause", "wait", "hold on", "thoda ruko", "thamo", "रुको जरा")
    private val RESUME_WORDS = setOf("resume", "continue", "go on", "chalu karo", "aage badho")
    private val HOME_WORDS = setOf("home", "go home", "home screen", "home jao", "ghar")
    private val BACK_WORDS = setOf("back", "go back", "peeche", "piche", "wapas", "वापस")
    private val RECENTS_WORDS = setOf("recent", "recents", "recent apps", "all apps switcher")

    private val OPEN_EN_REGEX = Regex("""^(?:open|launch|start)\s+(.+)$""")
    private val OPEN_HI_REGEX = Regex("""^(.+?)\s+(?:kholo|khol do|open karo|chala do|chalao)$""")
    private val TIMER_REGEX = Regex("""(?:timer|टाइमर)\s+(?:for\s+)?(\d+)\s*(sec|second|seconds|min|minute|minutes|hr|hour|hours)""")
    private val ALARM_REGEX = Regex("""(?:alarm|अलार्म).*?(\d{1,2})(?::(\d{2}))?\s*(am|pm|baje|बजे)?""")

    fun parse(rawInput: String): LocalCommand? {
        val text = rawInput.trim().lowercase().replace(Regex("""[.,!?]+$"""), "").trim()
        if (text.isEmpty()) return null

        // Safety stop ALWAYS matches first, even inside longer phrases starting with stop/ruko
        if (text in STOP_WORDS || text.startsWith("stop ") || text.startsWith("ruko ")) {
            return LocalCommand.StopNow
        }
        if (text in PAUSE_WORDS) return LocalCommand.PauseNow
        if (text in RESUME_WORDS) return LocalCommand.ResumeNow
        if (text in HOME_WORDS) return LocalCommand.GoHome
        if (text in BACK_WORDS) return LocalCommand.GoBack
        if (text in RECENTS_WORDS) return LocalCommand.ShowRecents

        // Mode switches
        when {
            text == "guide mode" || text == "show me how" || text == "sikhao" || text == "batao kaise" ->
                return LocalCommand.SwitchMode(AgentMode.GUIDE)
            text == "ask mode" || text == "read only" || text == "sirf dekho" ->
                return LocalCommand.SwitchMode(AgentMode.ASK)
            text == "do mode" || text == "auto mode" || text == "khud karo" ->
                return LocalCommand.SwitchMode(AgentMode.DO)
        }

        TIMER_REGEX.find(text)?.let { m ->
            val value = m.groupValues[1].toIntOrNull() ?: return@let
            val unit = m.groupValues[2]
            val seconds = when {
                unit.startsWith("hr") || unit.startsWith("hour") -> value * 3600
                unit.startsWith("min") -> value * 60
                else -> value
            }
            if (seconds in 1..86_400) {
                return LocalCommand.SetTimerSeconds(seconds)
            }
        }

        ALARM_REGEX.find(text)?.let { m ->
            var hour = m.groupValues[1].toIntOrNull() ?: return@let
            val minute = m.groupValues[2].toIntOrNull() ?: 0
            val suffix = m.groupValues[3]
            if (suffix == "pm" && hour in 1..11) hour += 12
            if (suffix == "am" && hour == 12) hour = 0
            if (hour in 0..23 && minute in 0..59) {
                return LocalCommand.SetAlarm(hour, minute)
            }
        }

        // Only match pure single-app launches (skip multi-step "open X and do Y")
        if (!text.contains(" and ") && !text.contains(" aur ") && !text.contains(" then ") && !text.contains(" phir ")) {
            OPEN_EN_REGEX.find(text)?.let { m ->
                val target = m.groupValues[1].trim()
                if (target.length in 2..32) return LocalCommand.OpenAppByName(target)
            }
            OPEN_HI_REGEX.find(text)?.let { m ->
                val target = m.groupValues[1].trim()
                if (target.length in 2..32) return LocalCommand.OpenAppByName(target)
            }
        }

        return null
    }
}
