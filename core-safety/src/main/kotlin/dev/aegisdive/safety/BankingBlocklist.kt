package dev.aegisdive.safety

/**
 * Deterministic Layer-1 hard blocklist for Indian UPI, banking, wallet, brokerage,
 * password manager, authenticator, and virtual-container apps.
 *
 * Security invariants:
 * - Default entries are immutable and can NEVER be removed by the AI or remote content.
 * - Users may ONLY add additional blocked packages (monotonic hardening via [addUserPackage]).
 * - Removing a default entry is intentionally unsupported in code.
 */
class BankingBlocklist(
    initialUserAdditions: Set<String> = emptySet(),
) {
    private val userAdditions: MutableSet<String> = initialUserAdditions
        .map { normalize(it) }
        .filter { it.isNotEmpty() }
        .toMutableSet()

    fun isBlocked(packageName: String?): BlockMatch? {
        val pkg = normalize(packageName ?: return null)
        if (pkg.isEmpty()) return null

        if (pkg in LOWERCASE_DEFAULT_BLOCKED) {
            return BlockMatch(pkg, BlockCategory.DEFAULT_FINANCIAL_OR_SECURITY)
        }
        if (pkg in userAdditions) {
            return BlockMatch(pkg, BlockCategory.USER_ADDED)
        }
        if (CONTAINER_PACKAGE_PATTERNS.any { pkg.contains(it) }) {
            return BlockMatch(pkg, BlockCategory.VIRTUAL_CONTAINER)
        }
        if (FINANCIAL_PACKAGE_PREFIXES.any { pkg.startsWith(it) }) {
            return BlockMatch(pkg, BlockCategory.FINANCIAL_HEURISTIC)
        }
        if (SECURITY_PACKAGE_KEYWORDS.any { pkg.contains(it) }) {
            return BlockMatch(pkg, BlockCategory.SECURITY_HEURISTIC)
        }
        return null
    }

    /** Only adds packages; never weakens default protections. */
    @Synchronized
    fun addUserPackage(packageName: String): Boolean {
        val pkg = normalize(packageName)
        if (pkg.length !in 3..150 || !pkg.contains('.') || !PACKAGE_REGEX.matches(pkg)) return false
        return userAdditions.add(pkg)
    }

    @Synchronized
    fun removeUserPackage(packageName: String): Boolean {
        val pkg = normalize(packageName)
        if (pkg in LOWERCASE_DEFAULT_BLOCKED) return false
        return userAdditions.remove(pkg)
    }

    @Synchronized
    fun userPackages(): Set<String> = userAdditions.toSet()

    fun allDefaultPackages(): Set<String> = LOWERCASE_DEFAULT_BLOCKED

    private fun normalize(pkg: String): String = pkg.trim().lowercase()

    enum class BlockCategory {
        DEFAULT_FINANCIAL_OR_SECURITY,
        USER_ADDED,
        VIRTUAL_CONTAINER,
        FINANCIAL_HEURISTIC,
        SECURITY_HEURISTIC,
    }

    data class BlockMatch(
        val packageName: String,
        val category: BlockCategory,
    )

    companion object {
        private val PACKAGE_REGEX = Regex("^[a-z0-9_]+(\\.[a-z0-9_]+)+$")

        /** Core Indian UPI, Banking, Wallet, Lending, Brokerage, Password & 2FA apps. */
        val DEFAULT_BLOCKED_PACKAGES: Set<String> = setOf(
            // Synthetic test-sandbox banking package (for emulator & Robolectric verification)
            "dev.aegisdive.sandbox.bank",

            // UPI & Payment Wallets (India)
            "com.google.android.apps.nbu.paisa.user", // Google Pay (India)
            "com.phonepe.app",                        // PhonePe
            "net.one97.paytm",                        // Paytm
            "in.org.npci.upiapp",                     // BHIM
            "in.amazon.mShop.android.shopping.pay",   // Amazon Pay shortcut pkg (if standalone)
            "com.dreamplug.androidapp",               // CRED
            "com.mobikwik_new",                       // MobiKwik
            "com.freecharge.android",                 // Freecharge
            "com.naviapp",                            // Navi
            "com.slice.pay",                          // slice
            "com.super.money",                        // super.money
            "com.whatsapp.w4b",                       // WhatsApp Business (optional strict? keep user-removable later? leave in banking block only if payments - keep normal WA unblocked)
            "com.bharatpe.app",                       // BharatPe
            "com.paypal.android.p2pmobile",           // PayPal
            "com.fampay.in",                          // FamPay

            // Major Indian Banks
            "com.sbi.lotusintouch",                   // YONO SBI
            "com.sbi.SBIFreedomPlus",                 // YONO Lite SBI
            "com.csam.icici.bank.imobile",            // iMobile Pay (ICICI)
            "com.snapwork.hdfc",                      // HDFC Bank MobileBanking
            "com.hdfcbank.payzapp",                   // PayZapp
            "com.axis.mobile",                        // Axis Mobile
            "com.msf.kbank.mobile",                   // Kotak Mobile Banking
            "com.fss.pnbpsp",                         // PNB One
            "com.bankofbaroda.mconnect",              // bob World
            "com.infrasoft.uboi",                     // Union Bank Vyom
            "com.canarabank.mobility",                // Canara ai1
            "com.idfcfirstbank.optimus",              // IDFC FIRST
            "com.ifs.indusmobile",                    // IndusMobile
            "com.Version1",                           // Federal Bank FedMobile
            "com.rbl.rblmobank",                      // RBL MoBank
            "com.au.bank",                            // AU 0101
            "in.gov.umang.negd.g2c",                  // UMANG (govt IDs & PF)
            "com.digilocker.android",                 // DigiLocker (Aadhaar/PAN)
            "in.gov.uidai.mAadhaarPlus",              // mAadhaar

            // Investing, Crypto & Insurance
            "com.nextbillion.groww",                  // Groww
            "com.zerodha.kite3",                      // Zerodha Kite
            "com.zerodha.coin",                       // Zerodha Coin
            "in.upstox.app",                          // Upstox
            "com.angelbroking.smartapi",              // Angel One
            "com.msf.angelmobile",                    // Angel One
            "com.icicidirect.markets",                // ICICI Direct
            "com.etmoney",                            // ET Money
            "com.kuvera.android",                     // Kuvera
            "com.indmoney.wealth",                    // INDmoney
            "com.coinbase.android",                   // Coinbase
            "com.binance.dev",                        // Binance
            "com.coindcx.btc",                        // CoinDCX

            // Password Managers, Authenticators & System Security
            "com.x8bit.bitwarden",                    // Bitwarden
            "com.onepassword.android",                // 1Password
            "com.lastpass.lpandroid",                 // LastPass
            "com.dashlane",                           // Dashlane
            "keepass2android.keepass2android",        // KeePass2Android
            "com.google.android.apps.authenticator2", // Google Authenticator
            "com.authy.authy",                        // Authy
            "com.azure.authenticator",                // Microsoft Authenticator
            "com.duosecurity.duomobile",              // Duo Mobile
            "com.android.vending",                    // Google Play Store (prevent silent purchases/installs)
            "com.xiaomi.mipicks",                     // Xiaomi GetApps (HyperOS store)
            "com.android.packageinstaller",           // APK installer (prevent silent sideloading)
            "com.google.android.packageinstaller",    // Google package installer
            "com.miui.securitycenter",                // HyperOS Security Center (prevent disabling security)
            "com.google.android.gms.auth",            // Google auth dialogs
        )

        private val LOWERCASE_DEFAULT_BLOCKED: Set<String> =
            DEFAULT_BLOCKED_PACKAGES.map { it.lowercase() }.toSet()

        /** Prefix heuristics catching regional/co-op bank & UPI apps not listed above. */
        private val FINANCIAL_PACKAGE_PREFIXES = listOf(
            "com.sbi.",
            "com.hdfc",
            "com.icici",
            "com.axis.",
            "com.kotak",
            "in.org.npci.",
            "com.npci.",
            "com.upi.",
            "com.phonepe.",
            "net.one97.paytm",
            "com.paytm.",
            "com.bank",
        )

        private val SECURITY_PACKAGE_KEYWORDS = listOf(
            "authenticator",
            "password",
            "keypass",
            "keepass",
            "bitwarden",
            "onepassword",
            "netbanking",
            "mobilebanking",
            "upiapp",
            "digilocker",
            "maadhaar",
        )

        /**
         * Detects nested Android virtual containers / dual-space cloners that can hide
         * the real foreground app identity (arXiv:2612.40648 Section 3.6 Case 4).
         */
        private val CONTAINER_PACKAGE_PATTERNS = listOf(
            "parallel.space",
            "dualspace",
            "multiple.accounts",
            "virtualxposed",
            "lbe.parallel",
            "excelliance.multiaccounts",
            "vmos",
            "vphone",
            "island",
            "shelter",
        )
    }
}
