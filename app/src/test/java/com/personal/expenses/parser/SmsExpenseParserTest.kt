package com.personal.expenses.parser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SmsExpenseParserTest {
    @Test
    fun parsesCardPurchaseAsExpense() {
        val tx = SmsExpenseParser.parseExpenseSms(
            "Purchase of AED 42.50 at Carrefour using your card. Transaction ID: ABC123", 1000L
        )
        assertEquals(TxType.EXPENSE, tx?.type)
        assertEquals(42.50, tx?.amount ?: 0.0, 0.001)
        assertEquals("Carrefour", tx?.merchant)
        assertEquals("ABC123", tx?.externalId)
        assertEquals("بقالة ومواد غذائية", tx?.categoryName)
    }

    @Test
    fun parsesSalaryAsIncome() {
        val tx = SmsExpenseParser.parseExpenseSms(
            "Your salary of AED 12,500.00 has been credited to your account", 2000L
        )
        assertEquals(TxType.INCOME, tx?.type)
        assertEquals(12500.00, tx?.amount ?: 0.0, 0.001)
        assertEquals("دخل", tx?.categoryName)
    }

    @Test
    fun parsesArabicDepositWithThousandsSeparator() {
        val tx = SmsExpenseParser.parseExpenseSms("تم إيداع مبلغ 1,250.00 AED في حسابك", 3000L)
        assertEquals(TxType.INCOME, tx?.type)
        assertEquals(1250.00, tx?.amount ?: 0.0, 0.001)
    }

    @Test
    fun parsesExactBankArabicDepositWithBalanceAsIncome() {
        val tx = SmsExpenseParser.parseExpenseSms(
            "إيداع 7000.00AED في حسابك *028 الرصيد هو 5258.86AED", 7000L
        )
        assertEquals(TxType.INCOME, tx?.type)
        assertEquals(7000.00, tx?.amount ?: 0.0, 0.001)
        assertEquals("دخل", tx?.categoryName)
        assertEquals("إيداع وارد", tx?.merchant)
    }

    @Test
    fun parsesArabicDebitAndDirhamSymbol() {
        val tx = SmsExpenseParser.parseExpenseSms("تم خصم 75.50 د.إ من حسابك لدى ADNOC", 3500L)
        assertEquals(TxType.EXPENSE, tx?.type)
        assertEquals(75.50, tx?.amount ?: 0.0, 0.001)
        assertEquals("الوقود والمواصلات", tx?.categoryName)
    }

    @Test
    fun parsesGenericCardPaymentAndMerchant() {
        val tx = SmsExpenseParser.parseExpenseSms("Your card was used for payment of AED 99.00 at Talabat.", 3600L)
        assertEquals(TxType.EXPENSE, tx?.type)
        assertEquals(99.0, tx?.amount ?: 0.0, 0.001)
        assertEquals("Talabat", tx?.merchant)
        assertEquals("مطاعم ومشروبات", tx?.categoryName)
    }

    @Test
    fun ignoresDeclinedOtpAndBalanceMessages() {
        assertNull(SmsExpenseParser.parseExpenseSms("Your card transaction was declined AED 20.00", 4000L))
        assertNull(SmsExpenseParser.parseExpenseSms("Your OTP is 123456", 4000L))
        assertNull(SmsExpenseParser.parseExpenseSms("Your account balance is AED 500.00", 4000L))
    }

    @Test
    fun ignoresMessagesWithAmountButNoTransactionSignal() {
        assertNull(SmsExpenseParser.parseExpenseSms("AED 250.00 is your available balance", 5000L))
    }
}
