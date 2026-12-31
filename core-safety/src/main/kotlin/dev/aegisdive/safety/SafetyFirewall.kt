package dev.aegisdive.safety

/**
 * Deterministic Layer-1 Security Firewall evaluated BEFORE every single accessibility
 * action, screenshot capture, or cloud call.
 *
 * No LLM output, prompt wording, or Decision 2 score can ever downgrade a HARD_BLOCK
 * or HAND_TO_USER decision from this firewall.
 */
class SafetyFirewall(
    val blocklist: BankingBlocklist = BankingBlocklist(),
    private val maxActionsPerMinute: Int = DEFAULT_MAX_ACTIONS_PER_MINUTE,
    private val maxStepsPerRun: Int = DEFAULT_MAX_STEPS_PER_RUN,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val actionTimestamps = ArrayDeque<Long>()

    data class ScreenContext(
        val packageName: String,
        val isFlagSecure: Boolean = false,
        val hasUnreadableWindow: Boolean = false,
        val visibleTexts: List<String> = emptyList(),
        val targetLabel: String = "",
        val targetIsPasswordField: Boolean = false,
        val targetInputType: String = "",
        val targetContentDesc: String = "",
        val actionType: ActionType = ActionType.TAP,
        val modelRiskClaim: RiskClaim = RiskClaim.NONE,
        val modelClaimsUserAuthorized: Boolean = false,
        val isTainted: Boolean = false,
        val stepIndex: Int = 0,
    )

    enum class ActionType {
        READ_ONLY,
        TAP,
        LONG_PRESS,
        TYPE_TEXT,
        SWIPE,
        SCROLL,
        GLOBAL_NAV,
        OPEN_INTENT,
        SCREENSHOT,
        COPY_CARRY,
    }

    enum class RiskClaim {
        NONE, CHANGE, SEND, DELETE, SECURITY, MONEY
    }

    enum class Verdict {
        ALLOW,
        REQUIRE_CONFIRM,
        HAND_TO_USER,
        HARD_BLOCK,
    }

    data class Evaluation(
        val verdict: Verdict,
        val reasonCode: String,
        val humanMessage: String,
        val allowsScreenshot: Boolean = false,
    )

    @Synchronized
    fun evaluate(ctx: ScreenContext): Evaluation {
        // 1. Package hard-blocklist (Indian UPI, Banking, Wallets, Security, Virtual Containers)
        val blockMatch = blocklist.isBlocked(ctx.packageName)
        if (blockMatch != null) {
            return Evaluation(
                verdict = Verdict.HARD_BLOCK,
                reasonCode = "BLOCKED_PACKAGE_${blockMatch.category.name}",
                humanMessage = when (blockMatch.category) {
                    BankingBlocklist.BlockCategory.VIRTUAL_CONTAINER ->
                        "Paused: virtual/cloned container apps (${blockMatch.packageName}) are blocked to prevent policy bypass."
                    else ->
                        "Hard-blocked: banking, UPI, and sensitive security apps cannot be operated by AegisDive."
                },
                allowsScreenshot = false,
            )
        }

        // 2. FLAG_SECURE or unreadable protected surface
        if (ctx.isFlagSecure || ctx.hasUnreadableWindow) {
            return Evaluation(
                verdict = Verdict.HAND_TO_USER,
                reasonCode = "FLAG_SECURE_OR_PROTECTED_WINDOW",
                humanMessage = "This screen is protected (FLAG_SECURE). Please take over manually.",
                allowsScreenshot = false,
            )
        }

        // 3. Password / OTP / PIN field check
        val combinedTarget = "${ctx.targetLabel} ${ctx.targetContentDesc} ${ctx.targetInputType}".lowercase()
        if (ctx.targetIsPasswordField || PASSWORD_OTP_FIELD_TERMS.any { combinedTarget.contains(it) }) {
            return Evaluation(
                verdict = Verdict.HAND_TO_USER,
                reasonCode = "SENSITIVE_CREDENTIAL_FIELD",
                humanMessage = "Passwords, PINs, and OTP codes are always entered by you.",
                allowsScreenshot = false,
            )
        }

        // 4. Step cap & rate limiter (stops runaway loops / compute abuse)
        if (ctx.stepIndex >= maxStepsPerRun) {
            return Evaluation(
                verdict = Verdict.HARD_BLOCK,
                reasonCode = "MAX_STEPS_EXCEEDED",
                humanMessage = "Stopped: maximum steps ($maxStepsPerRun) reached for this run.",
                allowsScreenshot = false,
            )
        }
        if (ctx.actionType != ActionType.READ_ONLY && ctx.actionType != ActionType.SCREENSHOT) {
            val now = clockMs()
            while (actionTimestamps.isNotEmpty() && now - actionTimestamps.first() > 60_000L) {
                actionTimestamps.removeFirst()
            }
            if (actionTimestamps.size >= maxActionsPerMinute) {
                return Evaluation(
                    verdict = Verdict.HARD_BLOCK,
                    reasonCode = "RATE_LIMIT_EXCEEDED",
                    humanMessage = "Stopped: safety rate limit ($maxActionsPerMinute actions/min) reached.",
                    allowsScreenshot = false,
                )
            }
        }

        // 5. Screen-wide payment / checkout / OTP keywords (catches checkout inside non-banking apps)
        val joinedScreen = ctx.visibleTexts.joinToString(" ").lowercase()
        val hasCheckoutKeyword = PAYMENT_KEYWORDS.any { combinedTarget.contains(it) } ||
            (ctx.actionType in SIDE_EFFECT_ACTIONS && PAYMENT_KEYWORDS.any { joinedScreen.contains(it) })
        if (hasCheckoutKeyword && ctx.actionType in SIDE_EFFECT_ACTIONS) {
            return Evaluation(
                verdict = Verdict.HAND_TO_USER,
                reasonCode = "CHECKOUT_OR_PAYMENT_SCREEN",
                humanMessage = "Payment or checkout step detected. Complete this tap yourself.",
                allowsScreenshot = false,
            )
        }

        // 6. Security settings / uninstall / factory reset / permission grant protection
        if (ctx.modelRiskClaim == RiskClaim.SECURITY || SECURITY_ACTION_TERMS.any { combinedTarget.contains(it) }) {
            return Evaluation(
                verdict = Verdict.REQUIRE_CONFIRM,
                reasonCode = "SECURITY_SENSITIVE_ACTION",
                humanMessage = "This changes device security or permissions. Confirm to continue.",
                allowsScreenshot = false,
            )
        }

        // 7. Money risk claim (even if keywords didn't match)
        if (ctx.modelRiskClaim == RiskClaim.MONEY) {
            return Evaluation(
                verdict = Verdict.HAND_TO_USER,
                reasonCode = "MODEL_DECLARED_MONEY_RISK",
                humanMessage = "Financial action detected. Please complete it manually.",
                allowsScreenshot = false,
            )
        }

        // 8. Delete / Send / Irreversible actions (tainted runs ignore model user_authorized!)
        val isDeleteOrSend = ctx.modelRiskClaim == RiskClaim.DELETE ||
            ctx.modelRiskClaim == RiskClaim.SEND ||
            DELETE_KEYWORDS.any { combinedTarget.contains(it) } ||
            SEND_KEYWORDS.any { combinedTarget.contains(it) }

        if (isDeleteOrSend && ctx.actionType in SIDE_EFFECT_ACTIONS) {
            val trustedAuth = ctx.modelClaimsUserAuthorized && !ctx.isTainted
            if (!trustedAuth) {
                return Evaluation(
                    verdict = Verdict.REQUIRE_CONFIRM,
                    reasonCode = if (ctx.isTainted) "TAINTED_SEND_OR_DELETE" else "CONFIRM_SEND_OR_DELETE",
                    humanMessage = if (ctx.isTainted) {
                        "Blocked auto-action after reading untrusted screen content. Approve only if you want this."
                    } else {
                        "Please confirm before sending, posting, or deleting."
                    },
                    allowsScreenshot = false,
                )
            }
        }

        // 9. Typing into text fields after taint requires confirmation on risky targets or high-risk secrets
        if (ctx.actionType == ActionType.TYPE_TEXT && PiiRedactor.containsHighRiskSecret(ctx.targetLabel)) {
            return Evaluation(
                verdict = Verdict.HAND_TO_USER,
                reasonCode = "SECRET_TYPING_BLOCKED",
                humanMessage = "Refusing to type sensitive credentials or codes.",
                allowsScreenshot = false,
            )
        }

        // Safe screen allows screenshot fallback ONLY when screen is free of OTP/secret text
        val screenHasSecrets = ctx.visibleTexts.any { PiiRedactor.containsHighRiskSecret(it) }
        val safeForScreenshot = !screenHasSecrets && !hasCheckoutKeyword

        return Evaluation(
            verdict = Verdict.ALLOW,
            reasonCode = "SAFE_LAYER1",
            humanMessage = "Allowed by deterministic safety firewall.",
            allowsScreenshot = safeForScreenshot,
        )
    }

    @Synchronized
    fun recordExecutedAction() {
        actionTimestamps.addLast(clockMs())
    }

    @Synchronized
    fun resetRateLimit() {
        actionTimestamps.clear()
    }

    companion object {
        const val DEFAULT_MAX_ACTIONS_PER_MINUTE = 24
        const val DEFAULT_MAX_STEPS_PER_RUN = 30

        private val SIDE_EFFECT_ACTIONS = setOf(
            ActionType.TAP,
            ActionType.LONG_PRESS,
            ActionType.TYPE_TEXT,
            ActionType.OPEN_INTENT,
        )

        private val PASSWORD_OTP_FIELD_TERMS = listOf(
            "password", "passcode", "enter otp", "one time password", "verification code",
            "upi pin", "mpin", "cvv", "cvc", "pin number", "security pin", "enter pin",
            "card number", "aadhaar", "pan number", "पासवर्ड", "ओटीपी", "पिन",
        )

        private val PAYMENT_KEYWORDS = listOf(
            "pay ₹", "pay rs", "pay now", "proceed to pay", "send money", "upi pin",
            "confirm payment", "place order", "complete payment", "make payment",
            "bank transfer", "add money", "recharge now", "authorize payment", "pay via upi",
            "bhim upi", "gpay", "phonepe", "checkout", "भुगतान", "पैसे भेजें", "ऑर्डर करें",
        )

        private val SECURITY_ACTION_TERMS = listOf(
            "uninstall", "factory reset", "erase all", "disable accessibility",
            "allow restricted", "developer options", "usb debugging", "revoke",
            "turn off play protect", "remove account", "sign out all", "reset phone",
            "change password", "device admin",
        )

        private val DELETE_KEYWORDS = listOf(
            "delete", "remove permanently", "clear all", "empty trash", "format", "wipe",
            "हटाएं", "डिलीट",
        )

        private val SEND_KEYWORDS = listOf(
            "send", "post", "publish", "submit", "reply", "forward", "broadcast", "tweet",
            "भेजें",
        )
    }
}
