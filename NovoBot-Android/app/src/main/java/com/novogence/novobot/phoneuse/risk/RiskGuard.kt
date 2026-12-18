package com.novogence.novobot.phoneuse.risk

enum class RiskCategory { MONEY, SECURITY, DELETE, SEND, CHANGE }

data class RiskMatch(val category: RiskCategory, val strong: Boolean)

/**
 * Classifies UI actions into safety risk categories (MONEY, SECURITY, DELETE, SEND, CHANGE)
 * so high-impact actions require explicit user approval before execution.
 */
object RiskGuard {
    private class Keywords(
        englishWords: List<String>,
        wholeEnglish: List<String> = emptyList(),
        exactEnglish: List<String> = emptyList(),
    ) {
        private val patterns = englishWords.map { Regex("""(?<![a-z])""" + body(it)) } +
            wholeEnglish.map { Regex("""(?<![a-z])""" + body(it) + """(?:s|ing)?(?![a-z])""") } +
            exactEnglish.map { Regex("""(?<![a-z])""" + body(it) + """(?![a-z])""") }

        private fun body(phrase: String) = phrase.split(" ").joinToString("""[\s\-_]*""") { Regex.escape(it) }

        fun matches(text: String): Boolean = patterns.any { it.containsMatchIn(text) }
    }

    private val money = Keywords(
        listOf(
            "pay", "buy", "purchase", "check out", "checkout", "start free trial",
            "free trial", "subscribe now", "membership", "place order", "confirm payment",
            "add card", "wire money", "send money",
        ),
        wholeEnglish = listOf("order"),
    )
    private val transferWord = Regex("""(?<![a-z])transfer(?:s|ring)?(?![a-z])""")
    private val transferContext = Regex("""account|money|funds?|balance|bank|wire""")
    private val orderNoise = Regex(
        """(?<![a-z])(?:your|my) orders?(?![a-z])|(?<![a-z])order[\s\-_]*(?:history|status|details?|summary|number|no)(?![a-z])|(?<![a-z])sort[\s\-_]*order(?![a-z])""",
    )
    private val paidSubscribe = Keywords(listOf("subscribe", "top up", "recharge"))

    private const val AMOUNT = """(?:[$€£]\s*[0-9][0-9,.]*|[0-9][0-9,.]*\s*(?:\$|€|£|usd|eur|gbp))"""
    private val amount = Regex(AMOUNT)
    private val priceOnly = Regex("""^\s*""" + AMOUNT + """(?:\s*/\s*\S{1,6})?\s*$""")
    private val affirmative = Regex("""(?<![a-z])(?:ok|yes|confirm|continue|accept|done)(?![a-z])""")

    private val security = Keywords(
        listOf("password", "passcode", "pin code", "sign in", "log in", "sign out", "log out", "device admin", "biometric"),
    )
    private val grant = Keywords(listOf("allow", "permission"))
    private val accessGrant = Keywords(listOf("access", "grant"))
    private val refuseGrant = Keywords(listOf("don't allow", "do not allow", "deny", "not now"))
    private val protectionSwitch = Keywords(listOf("activate", "turn off", "disable"))

    private val delete = Keywords(
        listOf(
            "delete", "remove", "erase", "uninstall", "clear", "move to trash", "move to bin",
            "send to trash", "empty trash", "empty bin", "format sd", "format card",
            "format storage", "format usb", "wipe", "discard", "factory reset",
        ),
        exactEnglish = listOf("reset"),
    )
    private val inputField = Keywords(listOf("search", "text", "query"))
    private val fieldClear = Keywords(listOf("clear"))
    private val history = Keywords(listOf("history", "all", "message", "messages", "everything"))

    private val send = Keywords(
        listOf("send", "submit", "publish"),
        exactEnglish = listOf("post"),
    )
    private val boardWords = Regex("""(?<![a-z])post[\s\-_]*(?:office|box|code|al)(?![a-z])""")
    private val shareLabel = Regex("""^\s*(?:share|share now)\s*$""")

    private val strongMoney = Keywords(listOf("pay", "purchase", "buy", "checkout", "place order"))
    private val strongSecurity = Keywords(listOf("password", "device admin", "factory reset"))
    private val strongDelete = Keywords(
        listOf(
            "delete", "uninstall", "format sd", "format card", "format storage", "format usb",
            "empty trash", "empty bin", "permanently", "wipe",
        ),
    )
    private val irreversibleDelete = Keywords(
        listOf(
            "permanent", "empty trash", "empty bin", "uninstall", "format", "wipe", "factory",
            "delete all", "remove all", "clear all", "erase all", "delete everything",
            "select all", "delete account", "packageinstaller",
        ),
        exactEnglish = listOf("reset"),
    )
    private val strongSend = Keywords(listOf("send"))

    private val permissionControllers = setOf(
        "com.google.android.permissioncontroller",
        "com.android.permissioncontroller",
        "com.samsung.android.permissioncontroller",
    )

    private fun grantPackage(pkg: String): Boolean =
        pkg in permissionControllers || pkg == "com.android.settings" ||
            pkg.startsWith("com.samsung.android.settings") || pkg == "com.google.android.gms"

    private val payPackages = setOf(
        "com.android.vending",
        "com.samsung.android.spay",
        "com.google.android.apps.walletnfcrel",
        "com.paypal.android.p2pmobile",
        "com.venmo",
        "com.squareup.cash",
    )

    private val socialPackages = setOf(
        "com.instagram.android",
        "com.instagram.barcelona",
        "com.facebook.katana",
        "com.twitter.android",
        "com.zhiliaoapp.musically",
        "com.ss.android.ugc.trill",
    )

    fun isPayPackage(packageName: String?): Boolean = packageName?.lowercase() in payPackages

    fun irreversible(vararg texts: String?): Boolean =
        texts.any { t -> t != null && irreversibleDelete.matches(t.lowercase()) }

    private fun isMoneyTransfer(text: String, pay: Boolean): Boolean {
        if (!transferWord.containsMatchIn(text)) return false
        return pay || text.trim().matches(Regex("""transfers?(?:\s+now)?""")) || transferContext.containsMatchIn(text)
    }

    fun classify(label: String, packageName: String? = null, isPassword: Boolean = false): RiskMatch? {
        if (isPassword) return RiskMatch(RiskCategory.SECURITY, strong = true)
        val raw = label.trim().lowercase()
        if (raw.isEmpty()) return null
        val pkg = packageName?.lowercase().orEmpty()
        val pay = pkg in payPackages

        if (priceOnly.matches(raw)) return RiskMatch(RiskCategory.MONEY, strong = true)
        if (amount.containsMatchIn(raw) && affirmative.containsMatchIn(raw)) {
            return RiskMatch(RiskCategory.MONEY, strong = true)
        }
        val cleanMoney = orderNoise.replace(raw, " ")
        if (money.matches(cleanMoney) || isMoneyTransfer(cleanMoney, pay) || (pay && paidSubscribe.matches(raw))) {
            val strong = strongMoney.matches(cleanMoney) || isMoneyTransfer(cleanMoney, pay)
            return RiskMatch(RiskCategory.MONEY, strong = strong)
        }
        if (security.matches(raw)) {
            return RiskMatch(RiskCategory.SECURITY, strong = strongSecurity.matches(raw))
        }
        if (grant.matches(raw) && !refuseGrant.matches(raw)) {
            if (grantPackage(pkg) || accessGrant.matches(raw)) {
                return RiskMatch(RiskCategory.SECURITY, strong = false)
            }
        }
        if (grantPackage(pkg) && protectionSwitch.matches(raw)) {
            return RiskMatch(RiskCategory.SECURITY, strong = false)
        }
        if (delete.matches(raw)) {
            val isFieldClear = fieldClear.matches(raw) && inputField.matches(raw) && !history.matches(raw)
            if (!isFieldClear) {
                return RiskMatch(RiskCategory.DELETE, strong = strongDelete.matches(raw))
            }
        }
        val cleanSend = boardWords.replace(raw, " ")
        if (send.matches(cleanSend) || (pkg in socialPackages && shareLabel.matches(raw))) {
            val cat = if (pay) RiskCategory.MONEY else RiskCategory.SEND
            return RiskMatch(cat, strong = pay || strongSend.matches(cleanSend))
        }
        return null
    }
}
