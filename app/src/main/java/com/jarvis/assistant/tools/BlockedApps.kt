package com.jarvis.assistant.tools

object BlockedApps {

    private val BLOCKED_KEYWORDS = listOf(
        "bank", "banking", "wallet", "pay", "payment", "paypal", "venmo", "zelle",
        "cashapp", "gpay", "tez", "phonepe", "paytm", "bhim", "upi", "stripe",
        "authenticator", "totp", "authy", "1password", "lastpass", "bitwarden",
        "dashlane", "keepass", "keypass", "passbolt", "nordpass", "roboform",
        "binance", "coinbase", "metamask", "trustwallet", "phantom", "exodus",
        "chase", "wellsfargo", "citibank", "bankofamerica", "hsbc", "barclays",
        "revolut", "monzo", "wise", "hdfc", "icici", "sbi", "axis", "kotak",
        "credential", "keyguard"
    )

    private val BLOCKED_PACKAGES = setOf(
        "com.google.android.apps.walletnfcrel",
        "com.google.android.apps.nbu.paisa.user",
        "com.phonepe.app",
        "net.one97.paytm",
        "in.org.npci.upiapp",
        "com.paypal.android.p2pmobile",
        "com.venmo",
        "com.squareup.cash",
        "com.google.android.apps.authenticator2",
        "com.azure.authenticator",
        "com.authy.authy",
        "com.agilebits.onepassword",
        "com.lastpass.lpandroid",
        "com.x8bit.bitwarden",
        "com.dashlane",
        "keepass2android.keepass2android"
    )

    private val RISKY_TAP_LABELS = listOf(
        "place order", "confirm payment", "send", "post", "publish",
        "pay", "buy", "purchase", "order", "book", "checkout",
        "transfer", "delete", "remove", "unsend"
    )

    private val SECRET_INPUT_LABELS = listOf(
        "password", "passcode", "pin", "cvv", "cvc", "security code", "otp"
    )

    fun isBlockedPackageOrName(packageOrName: String?): Boolean {
        val norm = packageOrName?.trim()?.lowercase().orEmpty()
        if (norm.isEmpty()) return false
        if (norm in BLOCKED_PACKAGES) return true
        return BLOCKED_KEYWORDS.any { kw ->
            norm.contains(kw) && !isAllowedSafeException(norm, kw)
        }
    }

    private fun isAllowedSafeException(norm: String, kw: String): Boolean {
        // Avoid false-positives on benign Google Play Store / YouTube / display words containing "pay" or "auth"
        if (kw == "pay" && (norm.contains("player") || norm.contains("play"))) return true
        return false
    }

    fun isRiskyTapLabel(label: String?): Boolean {
        val norm = label?.trim()?.lowercase().orEmpty()
        if (norm.isEmpty()) return false
        return RISKY_TAP_LABELS.any { keyword ->
            Regex("""\b${Regex.escape(keyword)}\b""").containsMatchIn(norm)
        }
    }

    fun isBlockedTextInput(label: String?, isPasswordNode: Boolean, text: String): Boolean {
        if (isPasswordNode) return true
        val normLabel = label?.trim()?.lowercase().orEmpty()
        if (SECRET_INPUT_LABELS.any { kw -> Regex("""\b${Regex.escape(kw)}\b""").containsMatchIn(normLabel) }) {
            return true
        }
        if (containsLuhnCardNumber(text)) return true
        return false
    }

    fun containsLuhnCardNumber(text: String): Boolean {
        val candidateGroups = Regex("""[\d][\d\s-]{11,24}[\d]""").findAll(text)
        for (match in candidateGroups) {
            val digits = match.value.filter { it.isDigit() }
            if (digits.length in 13..19 && passesLuhn(digits)) {
                return true
            }
        }
        return false
    }

    private fun passesLuhn(digits: String): Boolean {
        var sum = 0
        var alternate = false
        for (i in digits.length - 1 downTo 0) {
            var n = digits[i] - '0'
            if (alternate) {
                n *= 2
                if (n > 9) n -= 9
            }
            sum += n
            alternate = !alternate
        }
        return sum % 10 == 0
    }
}
