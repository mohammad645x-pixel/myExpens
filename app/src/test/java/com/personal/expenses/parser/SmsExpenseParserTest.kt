package com.personal.expenses.parser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SmsExpenseParserTest {
    @Test
    fun parsesCardPurchaseAsExpense() {
        val tx = SmsExpenseParser.parseExpenseSms(
            "Purchase of AED 42.50 at Carrefour using your card. Transaction ID: ABC123",
            1000L
        )
        assertEquals(TxType.EXPENSE, tx?.type)
        assertEquals(42.50, tx?.amount ?: 0.0, 0.001)
        assertEquals("Carrefour", tx?.merchant)
        assertEquals("ABC123", tx?.externalId)
    }

    @Test
    fun parsesSalaryAsIncome() {
        val tx = SmsExpenseParser.parseExpenseSms(
            "Your salary of AED 12,500.00 has been credited to your account",
            2000L
        )
        assertEquals(TxType.INCOME, tx?.type)
        assertEquals(12500.00, tx?.amount ?: 0.0, 0.001)
        assertEquals("دخل", tx?.categoryName)
    }

    @Test
    fun parsesArabicDepositWithThousandsSeparator() {
        val tx = SmsExpenseParser.parseExpenseSms(
            "تم إيداع مبلغ 1,250.00 AED في حسابك",
            3000L
        )
        assertEquals(TxType.INCOME, tx?.type)
        assertEquals(1250.00, tx?.amount ?: 0.0, 0.001)
    }

    @Test
    fun ignoresDeclinedAndOtpMessages() {
        assertNull(SmsExpenseParser.parseExpenseSms("Your card transaction was declined", 4000L))
        assertNull(SmsExpenseParser.parseExpenseSms("Your OTP is 123456", 4000L))
    }
}
