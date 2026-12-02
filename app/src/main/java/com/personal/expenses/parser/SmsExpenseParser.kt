package com.personal.expenses.parser

enum class TxType { EXPENSE, INCOME }
enum class LimitPeriod { DAILY, MONTHLY }

data class ParsedTransaction(
    val type: TxType,
    val amount: Double,
    val merchant: String,
    val dateMillis: Long,
    val categoryName: String,
    val externalId: String?,
    val rawBody: String
)

object SmsExpenseParser {

    private val categoryKeywords: Map<String, List<String>> = mapOf(
        "بقالة ومواد غذائية" to listOf("baqala", "grocery", "supermarket", "minimart", "market", "carrefour", "lulu", "union coop", "spinneys", "بقالة", "تموين"),
        "مطاعم ومشروبات" to listOf("cafe", "coffee", "restaurant", "bakery", "kitchen", "talabat", "deliveroo", "noon food", "مطعم", "كافيه", "قهوة"),
        "الوقود والمواصلات" to listOf("adnoc", "enoc", "eppco", "emarat", "fuel", "parking", "salik", "darb", "careem", "uber", "وقود", "بترول", "مواقف"),
        "فواتير وخدمات" to listOf("etisalat", "e&", "du", "taqa", "dewa", "fewa", "sewa", "bill", "اتصالات", "كهرباء", "ماء"),
        "التزامات وتحويلات" to listOf("transfer", "loan", "installment", "تم خصم", "تحويل", "قسط"),
        "تسوق شخصي وصحة" to listOf("pharmacy", "clinic", "hospital", "mall", "amazon", "noon", "صيدلية", "عيادة", "مستشفى")
    )

    private val amountRegex = Regex(
        """(?:AED|د\.?\s?إ|درهم(?:\s+إماراتي)?)\s*([0-9][0-9,]*(?:\.[0-9]{1,2})?)|([0-9][0-9,]*(?:\.[0-9]{1,2})?)\s*(?:AED|د\.?\s?إ|درهم(?:\s+إماراتي)?)""",
        RegexOption.IGNORE_CASE
    )

    private val idRegex = Regex(
        """(?:transaction|txn|reference|ref(?:erence)?\s*(?:no|number|#)?|رقم العملية|رقم المرجع)\s*[:#-]?\s*([A-Za-z0-9_-]{5,})""",
        RegexOption.IGNORE_CASE
    )

    fun parseExpenseSms(body: String, fallbackTimeMillis: Long): ParsedTransaction? {
        val text = body.trim()
        if (text.isEmpty()) return null
        val lower = text.lowercase()

        val isOtp = listOf("otp", "one time password", "verification code", "رمز التحقق", "رمز التأكيد")
            .any { lower.contains(it) }
        val isFailed = listOf("declined", "was declined", "insufficient", "failed", "not completed",
            "unsuccessful", "reversed", "cancelled", "canceled", "pending", "مرفوض", "فشل",
            "قيد المعالجة", "ملغاة", "ملغي").any { lower.contains(it) }
        val isBalanceOnly = (lower.contains("balance") || text.contains("الرصيد")) &&
            !hasAny(lower, "purchase", "paid", "debited", "تم خصم", "شراء", "خصم",
                "credited", "credit", "deposit", "إيداع", "ايداع", "تم إيداع", "تم ايداع",
                "راتب", "تحويل وارد", "تم استلام", "استلمت")
        if (isOtp || isFailed || isBalanceOnly) return null

        val amount = amountRegex.find(text)?.let { match ->
            (match.groupValues[1].ifEmpty { match.groupValues[2] }).replace(",", "").toDoubleOrNull()
        } ?: return null
        if (amount <= 0.0) return null

        val txId = idRegex.find(text)?.groupValues?.get(1)
        val isIncome = hasAny(lower, "salary", "payroll", "credited", "credit to your account",
            "deposit", "received", "incoming transfer", "تم إيداع", "تم ايداع", "إيداع",
            "ايداع", "تم إضافة", "راتب", "تحويل وارد", "استلمت", "تم استلام", "تم إضافة مبلغ")

        if (isIncome) {
            val source = when {
                lower.contains("e& money") && lower.contains("deposit") -> "إيداع e& money"
                hasAny(lower, "salary", "payroll") || text.contains("راتب") -> "راتب"
                hasAny(lower, "transfer", "تحويل", "received", "استلمت") -> "تحويل وارد"
                else -> "إيداع وارد"
            }
            return ParsedTransaction(TxType.INCOME, amount, source, fallbackTimeMillis, "دخل", txId, text)
        }

        val isExpense = hasAny(lower, "purchase", "purchased", "spent", "debit", "debited",
            "payment", "paid", "pos", "withdrawal", "cash withdrawal", "تم خصم", "خصم",
            "شراء", "سحب", "عملية شراء", "استخدام البطاقة", "تمت عملية")
        if (!isExpense) return null

        val merchant = if (text.contains("تم خصم") && text.contains("من حسابك")) {
            "خصم من حساب بنكي"
        } else {
            extractMerchant(text, lower)
        }
        val category = detectCategory(merchant, lower)
        return ParsedTransaction(TxType.EXPENSE, amount, merchant, fallbackTimeMillis, category, txId, text)
    }

    private fun extractMerchant(text: String, lower: String): String {
        val patterns = listOf(
            Regex("""\bat\s+(.+?)(?:\s+using\b|\s+on\b|\s+at\b|[,.]|$)""", RegexOption.IGNORE_CASE),
            Regex("""(?:merchant|لدى|التاجر)\s*[:：]?\s*([^,،.]+)""", RegexOption.IGNORE_CASE),
            Regex("""(?:تم خصم|شراء من|عملية شراء لدى)\s*([^,،.]+)""", RegexOption.IGNORE_CASE)
        )
        for (pattern in patterns) {
            val candidate = pattern.find(text)?.groupValues?.getOrNull(1)?.trim()
            if (!candidate.isNullOrBlank() && candidate.length <= 60) return candidate
        }
        return when {
            hasAny(lower, "atm", "cash withdrawal", "سحب نقدي", "صراف") -> "سحب نقدي"
            hasAny(lower, "online", "e-commerce", "إنترنت") -> "شراء إلكتروني"
            else -> "عملية بنكية"
        }
    }

    private fun detectCategory(merchant: String, fullLowerText: String): String {
        val target = "${merchant.lowercase()} $fullLowerText"
        for ((category, keywords) in categoryKeywords) {
            if (keywords.any { target.contains(it.lowercase()) }) return category
        }
        return "أخرى / غير مصنف"
    }

    private fun hasAny(text: String, vararg terms: String): Boolean =
        terms.any { text.contains(it.lowercase()) }
}
