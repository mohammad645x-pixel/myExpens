package com.personal.expenses

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.personal.expenses.data.*
import com.personal.expenses.limits.LimitStatus
import com.personal.expenses.parser.LimitPeriod
import com.personal.expenses.parser.TxType
import com.personal.expenses.sms.SmsReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.*

private val CharcoalBg = Color(0xFF0F1216)
private val CharcoalSurface = Color(0xFF171C22)
private val CharcoalCard = Color(0xFF1E252E)
private val CharcoalBorder = Color(0xFF2C3542)
private val EmeraldAccent = Color(0xFF22C55E)
private val AmberAccent = Color(0xFFF59E0B)
private val CoralAccent = Color(0xFFEF4444)
private val TextPrimary = Color(0xFFF3F6FA)
private val TextSecondary = Color(0xFF9AA6B2)

private val DirhamFlowDarkColors = darkColorScheme(
    primary = EmeraldAccent,
    onPrimary = Color(0xFF071A0E),
    secondary = AmberAccent,
    onSecondary = Color(0xFF1E1403),
    background = CharcoalBg,
    onBackground = TextPrimary,
    surface = CharcoalSurface,
    onSurface = TextPrimary,
    surfaceVariant = CharcoalCard,
    onSurfaceVariant = TextSecondary,
    outline = CharcoalBorder
)

private enum class AppTab(val label: String, val badge: String) {
    HOME("الرئيسية", "⌂"),
    TRANSACTIONS("العمليات", "⇄"),
    LIMITS("الميزانيات", "▤"),
    ANALYTICS("التحليلات", "◔"),
    SETTINGS("الإعدادات", "⚙")
}

private object MerchantRuleStore {
    private const val PREFS_NAME = "dirhamflow_rules_final_v1"
    private val cache = mutableMapOf<String, String>()

    fun normalize(raw: String): String {
        val cleaned = raw.trim()
            .lowercase(Locale.ROOT)
            .replace(Regex("[0-9*#/_-]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        return if (cleaned.length >= 2) cleaned else raw.trim().lowercase(Locale.ROOT)
    }

    fun getAllRules(context: Context): Map<String, String> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val out = mutableMapOf<String, String>()
        for ((k, v) in prefs.all) {
            if (v is String) out[k] = v
        }
        out.putAll(cache)
        return out
    }

    fun getSavedCategory(context: Context, merchant: String): String? {
        val key = normalize(merchant)
        if (key.isBlank()) return null
        cache[key]?.let { return it }

        val rules = getAllRules(context)
        rules[key]?.let {
            cache[key] = it
            return it
        }

        val matched = rules.entries.firstOrNull { (savedKey, _) ->
            savedKey.length >= 3 && (key.contains(savedKey) || savedKey.contains(key))
        }?.value

        if (matched != null) cache[key] = matched
        return matched
    }

    fun saveCategoryRule(context: Context, merchant: String, categoryName: String) {
        val key = normalize(merchant)
        if (key.isBlank()) return
        cache[key] = categoryName
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(key, categoryName).commit()
    }
}

private object DeletedTransactionStore {
    private const val PREFS_NAME = "dirhamflow_deleted_tx_v1"
    private val deletedKeys = mutableSetOf<String>()

    fun keyFor(tx: TransactionEntity): String {
        val ext = tx.externalId?.trim().orEmpty()
        return if (ext.isNotBlank()) {
            "ext:$ext"
        } else {
            "tx:${tx.id}|${tx.dateMillis}|${String.format(Locale.US, "%.2f", tx.amount)}|${tx.merchant.trim().lowercase(Locale.ROOT)}"
        }
    }

    fun loadDeleted(context: Context): Set<String> {
        if (deletedKeys.isNotEmpty()) return deletedKeys
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.getStringSet("keys", emptySet())?.let { deletedKeys.addAll(it) }
        return deletedKeys
    }

    fun isDeleted(context: Context, tx: TransactionEntity): Boolean {
        val all = loadDeleted(context)
        if (keyFor(tx) in all) return true
        val ext = tx.externalId?.trim().orEmpty()
        if (ext.isNotBlank() && "ext:$ext" in all) return true
        val fallbackKey = "tx:${tx.id}|${tx.dateMillis}|${String.format(Locale.US, "%.2f", tx.amount)}|${tx.merchant.trim().lowercase(Locale.ROOT)}"
        return fallbackKey in all
    }

    fun markDeleted(context: Context, tx: TransactionEntity) {
        val all = loadDeleted(context).toMutableSet()
        all.add(keyFor(tx))
        tx.externalId?.trim()?.takeIf { it.isNotBlank() }?.let { all.add("ext:$it") }
        all.add("tx:${tx.id}|${tx.dateMillis}|${String.format(Locale.US, "%.2f", tx.amount)}|${tx.merchant.trim().lowercase(Locale.ROOT)}")
        deletedKeys.clear()
        deletedKeys.addAll(all)
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putStringSet("keys", all).commit()
    }
}

private object IgnoredSmsFilter {
    private const val PREFS_NAME = "dirhamflow_ignored_patterns_v1"

    private val defaultBlockedPhrases = listOf(
        "otp",
        "one time password",
        "declined",
        "was declined",
        "insufficient",
        "insufficient balance",
        "failed",
        "not completed",
        "unsuccessful",
        "reversed",
        "cancelled",
        "canceled",
        "expired",
        "reminder",
        "due on",
        "statement is ready"
    )

    fun getBlockedPhrases(context: Context): List<String> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val custom = prefs.getStringSet("phrases", emptySet()).orEmpty()
        return (defaultBlockedPhrases + custom.map { it.lowercase(Locale.ROOT).trim() })
            .filter { it.isNotBlank() }
            .distinct()
    }

    fun addBlockedPhrase(context: Context, phrase: String) {
        val cleaned = phrase.trim().lowercase(Locale.ROOT)
        if (cleaned.length < 2) return
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val current = prefs.getStringSet("phrases", emptySet()).orEmpty().toMutableSet()
        current.add(cleaned)
        prefs.edit().putStringSet("phrases", current).commit()
    }

    fun isBlockedText(context: Context, sampleText: String): Boolean {
        val lower = sampleText.lowercase(Locale.ROOT)
        return getBlockedPhrases(context).any { phrase -> lower.contains(phrase) }
    }

    fun isBlockedTransaction(context: Context, tx: TransactionEntity): Boolean {
        val combined = "${tx.merchant} ${tx.categoryName} ${tx.externalId.orEmpty()}"
        return isBlockedText(context, combined) || tx.amount <= 0.0
    }
}

private fun formatAed(amount: Double): String {
    return String.format(Locale.US, "%.2f AED", amount)
}

@Composable
private fun DirhamFlowLogoBadge() {
    Box(
        modifier = Modifier
            .size(38.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(EmeraldAccent.copy(alpha = 0.16f))
            .border(1.dp, EmeraldAccent.copy(alpha = 0.45f), RoundedCornerShape(12.dp)),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = "DF",
            color = EmeraldAccent,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.ExtraBold
        )
    }
}

@Composable
private fun ArabicBidiText(
    text: String,
    modifier: Modifier = Modifier,
    style: androidx.compose.ui.text.TextStyle = LocalTextStyle.current,
    color: Color = TextPrimary,
    fontWeight: FontWeight? = null,
    maxLines: Int = Int.MAX_VALUE
) {
    val mergedStyle = style.merge(
        androidx.compose.ui.text.TextStyle(
            textDirection = TextDirection.ContentOrRtl,
            fontWeight = fontWeight ?: style.fontWeight
        )
    )
    Text(
        text = text,
        modifier = modifier,
        style = mergedStyle,
        color = color,
        maxLines = maxLines
    )
}


@Composable
private fun TransactionRow(tx: TransactionEntity, onClick: () -> Unit, onDelete: () -> Unit) {
    val income = tx.type == TxType.INCOME
    val dateText = remember(tx.dateMillis) { SimpleDateFormat("dd MMM • HH:mm", Locale.US).format(Date(tx.dateMillis)) }
    Card(onClick = onClick, shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = CharcoalCard), modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 13.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.size(42.dp).clip(CircleShape).background(if (income) EmeraldAccent.copy(alpha = 0.15f) else CharcoalSurface), contentAlignment = Alignment.Center) {
                Text(if (income) "↓" else "↑", color = if (income) EmeraldAccent else TextSecondary, fontWeight = FontWeight.Bold)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                ArabicBidiText(tx.merchant.ifBlank { "عملية مالية" }, fontWeight = FontWeight.SemiBold, maxLines = 1)
                ArabicBidiText(tx.categoryName + " • " + dateText, color = TextSecondary, style = MaterialTheme.typography.labelSmall, maxLines = 1)
            }
            Column(horizontalAlignment = Alignment.End) {
                Text((if (income) "+" else "−") + formatAed(tx.amount), color = if (income) EmeraldAccent else TextPrimary, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
                TextButton(onClick = onDelete, contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp)) { ArabicBidiText("حذف", color = CoralAccent, style = MaterialTheme.typography.labelSmall) }
            }
        }
    }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Protect financial data from screenshots and the Android Recents preview.
        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE
        )
        val db = ExpenseDatabase.getInstance(this)
        val repo = BudgetRepository(db.expenseDao())
        val smsReader = SmsReader(this)

        setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                MaterialTheme(colorScheme = DirhamFlowDarkColors) {
                    ExpenseAppScreen(
                        dao = db.expenseDao(),
                        repo = repo,
                        smsReader = smsReader
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExpenseAppScreen(
    dao: ExpenseDao,
    repo: BudgetRepository,
    smsReader: SmsReader
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val rawTransactions by dao.observeAllTransactions().collectAsState(initial = emptyList())
    val categoryLimits by dao.observeCategoryLimits().collectAsState(initial = emptyList())
    val settings by dao.observeSettings().collectAsState(initial = null)

    var ruleVersion by remember { mutableIntStateOf(0) }

    val transactions = remember(rawTransactions, ruleVersion) {
        rawTransactions
            .filterNot { DeletedTransactionStore.isDeleted(context, it) }
            .filterNot { IgnoredSmsFilter.isBlockedTransaction(context, it) }
            .map { tx ->
                val savedCategory = MerchantRuleStore.getSavedCategory(context, tx.merchant)
                if (!savedCategory.isNullOrBlank() && savedCategory != tx.categoryName) {
                    tx.copy(categoryName = savedCategory)
                } else {
                    tx
                }
            }
    }

    var selectedTab by remember { mutableStateOf(AppTab.HOME) }
    var isScanning by remember { mutableStateOf(false) }
    var dailyStatus by remember { mutableStateOf<LimitStatus?>(null) }
    var categoryStatuses by remember { mutableStateOf<List<LimitStatus>>(emptyList()) }
    var statusMessage by remember { mutableStateOf("DirhamFlow • جاهز محلياً بدون إنترنت") }
    var pendingTransferReview by remember { mutableStateOf<Pair<TransactionEntity, TransactionEntity>?>(null) }
    var pendingTransferScanMaxDate by remember { mutableLongStateOf(0L) }
    val transferReviewPrefs = remember {
        context.getSharedPreferences("dirhamflow_transfer_review_v1", Context.MODE_PRIVATE)
    }

    var showDailyDialog by remember { mutableStateOf(false) }
    var dailyInput by remember { mutableStateOf("") }

    var editingCategory by remember { mutableStateOf<CategoryLimitEntity?>(null) }
    var categoryLimitInput by remember { mutableStateOf("") }

    var selectedCategoryDetail by remember { mutableStateOf<String?>(null) }
    var movingTransaction by remember { mutableStateOf<TransactionEntity?>(null) }
    var deletingTransaction by remember { mutableStateOf<TransactionEntity?>(null) }

    var hasSmsPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS) ==
                PackageManager.PERMISSION_GRANTED
        )
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasSmsPermission = granted
        statusMessage = if (granted) {
            "تم منح إذن الرسائل. اضغط فحص SMS الآن."
        } else {
            "لم يُمنح إذن الرسائل. يمكنك تفعيله من إعدادات التطبيق."
        }
    }

    suspend fun refreshStatuses() {
        dailyStatus = repo.computeDailyGeneralStatus()
        categoryStatuses = repo.computeCategoryStatuses()
    }

    suspend fun moveTransactionToCategory(tx: TransactionEntity, targetCategory: String) {
        withContext(Dispatchers.IO) {
            MerchantRuleStore.saveCategoryRule(context, tx.merchant, targetCategory)
            try {
                dao.updateTransaction(tx.copy(categoryName = targetCategory))
            } catch (_: Throwable) {
            }
        }
        ruleVersion++
        refreshStatuses()
        statusMessage = "تم نقل (${tx.merchant}) إلى $targetCategory وحُفظ للمرة القادمة"
    }

    suspend fun deleteTransactionItem(tx: TransactionEntity, blockMerchantToo: Boolean = false) {
        withContext(Dispatchers.IO) {
            DeletedTransactionStore.markDeleted(context, tx)
            if (blockMerchantToo && tx.merchant.isNotBlank()) {
                IgnoredSmsFilter.addBlockedPhrase(context, tx.merchant.trim().lowercase(Locale.ROOT))
            }
            dao.deleteTransaction(tx)
        }
        ruleVersion++
        refreshStatuses()
        statusMessage = if (blockMerchantToo) {
            "تم حذف (${tx.merchant}) وحظر هذا النمط مستقبلاً"
        } else {
            "تم حذف عملية (${tx.merchant} • ${formatAed(tx.amount)})"
        }
    }

    suspend fun resolveTransferReview(confirmedInternalTransfer: Boolean) {
        val pair = pendingTransferReview ?: return
        if (confirmedInternalTransfer) {
            // Delete the exact already-saved side(s) of this reviewed pair.
            // Newly parsed SMS transactions have id=0 and were never inserted.
            if (pair.first.id > 0L) dao.deleteTransaction(pair.first)
            if (pair.second.id > 0L) dao.deleteTransaction(pair.second)
        } else {
            for (tx in listOf(pair.first, pair.second)) {
                val existsByExt = tx.externalId?.let { dao.countByExternalId(it) > 0 } ?: false
                val existsExact = dao.countExactDuplicate(tx.amount, tx.merchant, tx.dateMillis) > 0
                if (!existsByExt && !existsExact) dao.insertTransaction(tx)
            }
        }
        transferReviewPrefs.edit().putBoolean("recent_recheck_done", true).apply()
        val current = dao.getSettingsOnce() ?: BudgetSettingsEntity()
        dao.saveSettings(current.copy(lastSmsScanMillis = pendingTransferScanMaxDate))
        pendingTransferReview = null
        ruleVersion++
        refreshStatuses()
        statusMessage = if (confirmedInternalTransfer) {
            "تم تأكيد التحويل الداخلي واستبعاده من الدخل والمصروفات"
        } else {
            "تم تسجيل السحب والإيداع كعمليتين منفصلتين"
        }
    }

    suspend fun syncSmsNow() {
        if (!hasSmsPermission) {
            permissionLauncher.launch(Manifest.permission.READ_SMS)
            return
        }
        if (pendingTransferReview != null) {
            statusMessage = "يرجى تأكيد التحويل المشتبه به أولاً"
            return
        }
        isScanning = true
        try {
            val currentSettings = dao.getSettingsOnce() ?: BudgetSettingsEntity()
            val recheckDone = transferReviewPrefs.getBoolean("recent_recheck_done", false)
            val recheckWindowStart = System.currentTimeMillis() - 7L * 24L * 60L * 60L * 1000L
            val scanSinceMillis = if (recheckDone) currentSettings.lastSmsScanMillis
                else minOf(currentSettings.lastSmsScanMillis, recheckWindowStart)
            val parsedList = smsReader.readNewExpenseTransactions(scanSinceMillis)
            var addedCount = 0
            var skippedCount = 0
            var maxDate = currentSettings.lastSmsScanMillis

            var suspectedPair: Pair<TransactionEntity, TransactionEntity>? = null
            var pairedIndexes: Set<Int> = emptySet()
            val tenMinutesMillis = 10L * 60L * 1000L

            fun isWalletDeposit(tx: TransactionEntity): Boolean =
                tx.type == TxType.INCOME &&
                    tx.rawSms.orEmpty().contains("e& money", ignoreCase = true) &&
                    tx.rawSms.orEmpty().contains("deposit", ignoreCase = true)

            fun isAccountDebit(tx: TransactionEntity): Boolean =
                tx.type == TxType.EXPENSE &&
                    tx.rawSms.orEmpty().contains("تم خصم") &&
                    tx.rawSms.orEmpty().contains("من حسابك")

            for (i in parsedList.indices) {
                val current = parsedList[i]
                val walletDeposit = isWalletDeposit(current)
                val accountDebit = isAccountDebit(current)
                if (!walletDeposit && !accountDebit) continue

                val parsedMatchIndex = parsedList.indices.firstOrNull { j ->
                    j != i &&
                        parsedList[j].type != current.type &&
                        kotlin.math.abs(parsedList[j].amount - current.amount) < 0.01 &&
                        kotlin.math.abs(parsedList[j].dateMillis - current.dateMillis) <= tenMinutesMillis &&
                        if (walletDeposit) isAccountDebit(parsedList[j]) else isWalletDeposit(parsedList[j])
                }

                if (parsedMatchIndex != null) {
                    val other = parsedList[parsedMatchIndex]
                    val debit = if (current.type == TxType.EXPENSE) current else other
                    val credit = if (current.type == TxType.INCOME) current else other
                    suspectedPair = debit to credit
                    pairedIndexes = setOf(i, parsedMatchIndex)
                    break
                }

                // Also match a counterpart imported during an earlier SMS scan.
                val savedMatch = rawTransactions
                    .filter { saved ->
                        saved.type != current.type &&
                            kotlin.math.abs(saved.amount - current.amount) < 0.01 &&
                            kotlin.math.abs(saved.dateMillis - current.dateMillis) <= tenMinutesMillis &&
                            !DeletedTransactionStore.isDeleted(context, saved) &&
                            !IgnoredSmsFilter.isBlockedTransaction(context, saved) &&
                            if (walletDeposit) {
                                saved.type == TxType.EXPENSE &&
                                    saved.merchant in setOf("عملية بنكية", "خصم من حساب بنكي")
                            } else {
                                saved.type == TxType.INCOME &&
                                    saved.merchant in setOf("إيداع وارد", "تحويل وارد")
                            }
                    }
                    .minByOrNull { kotlin.math.abs(it.dateMillis - current.dateMillis) }

                if (savedMatch != null) {
                    val debit = if (current.type == TxType.EXPENSE) current else savedMatch
                    val credit = if (current.type == TxType.INCOME) current else savedMatch
                    suspectedPair = debit to credit
                    pairedIndexes = setOf(i)
                    break
                }
            }

            val pairedIndexes = suspectedPair?.let { setOf(it.first, it.second) }.orEmpty()
            for ((index, rawTx) in parsedList.withIndex()) {
                if (rawTx.dateMillis > maxDate) {
                    maxDate = rawTx.dateMillis
                }
                if (index in pairedIndexes) continue
                if (
                    DeletedTransactionStore.isDeleted(context, rawTx) ||
                    IgnoredSmsFilter.isBlockedTransaction(context, rawTx)
                ) {
                    skippedCount++
                    continue
                }

                val savedCategory = MerchantRuleStore.getSavedCategory(context, rawTx.merchant)
                val tx = if (!savedCategory.isNullOrBlank()) rawTx.copy(categoryName = savedCategory) else rawTx

                val existsByExt = tx.externalId?.let { dao.countByExternalId(it) > 0 } ?: false
                val existsExact = dao.countExactDuplicate(tx.amount, tx.merchant, tx.dateMillis) > 0
                if (!existsByExt && !existsExact) {
                    val insertedId = dao.insertTransaction(tx)
                    if (insertedId != -1L) addedCount++
                }
            }

            if (suspectedPair != null) {
                val (debit, credit) = suspectedPair
                pendingTransferReview = debit to credit
                pendingTransferScanMaxDate = maxDate
                val earliestPairDate = minOf(debit.dateMillis, credit.dateMillis)
                // Keep the scan cursor before the suspected pair until the user chooses.
                dao.saveSettings(
                    currentSettings.copy(
                        lastSmsScanMillis = (earliestPairDate - 1L).coerceAtLeast(currentSettings.lastSmsScanMillis)
                    )
                )
                statusMessage = "أُضيف $addedCount • اُستبعد $skippedCount • يوجد تحويل يحتاج تأكيدك"
            } else {
                dao.saveSettings(currentSettings.copy(lastSmsScanMillis = maxDate))
                transferReviewPrefs.edit().putBoolean("recent_recheck_done", true).apply()
                statusMessage = "أُضيف $addedCount • اُستبعد $skippedCount"
            }
            ruleVersion++
            refreshStatuses()
        } finally {
            isScanning = false
        }
    }

    LaunchedEffect(Unit) {
        repo.ensureDefaultsInitialized()
        refreshStatuses()
    }

    LaunchedEffect(transactions, categoryLimits, settings) {
        refreshStatuses()
    }

    val totalIncome = transactions.filter { it.type == TxType.INCOME }.sumOf { it.amount }
    val totalExpense = transactions.filter { it.type != TxType.INCOME }.sumOf { it.amount }
    val monthTransactions = remember(transactions) {
        val cal = Calendar.getInstance()
        val year = cal.get(Calendar.YEAR)
        val month = cal.get(Calendar.MONTH)
        transactions.filter {
            val date = Calendar.getInstance().apply { timeInMillis = it.dateMillis }
            date.get(Calendar.YEAR) == year && date.get(Calendar.MONTH) == month
        }
    }
    val monthIncome = monthTransactions.filter { it.type == TxType.INCOME }.sumOf { it.amount }
    val monthExpense = monthTransactions.filter { it.type != TxType.INCOME }.sumOf { it.amount }
    val currentBalance = totalIncome - totalExpense
    var transactionSearch by remember { mutableStateOf("") }
    var transactionFilter by remember { mutableStateOf("الكل") }
    val filteredTransactions = remember(transactions, transactionSearch, transactionFilter) {
        transactions.filter { tx ->
            val textMatch = transactionSearch.isBlank() ||
                tx.merchant.contains(transactionSearch, true) ||
                tx.categoryName.contains(transactionSearch, true) ||
                tx.amount.toString().contains(transactionSearch)
            val typeMatch = when (transactionFilter) {
                "الدخل" -> tx.type == TxType.INCOME
                "المصروف" -> tx.type != TxType.INCOME
                else -> true
            }
            textMatch && typeMatch
        }
    }

    Scaffold(
        containerColor = CharcoalBg,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = CharcoalBg, titleContentColor = TextPrimary),
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        DirhamFlowLogoBadge()
                        Column {
                            Text("DirhamFlow", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                            ArabicBidiText(
                                when (selectedTab) {
                                    AppTab.HOME -> "نظرة عامة على أموالك"
                                    AppTab.TRANSACTIONS -> "سجل الدخل والمصروفات"
                                    AppTab.LIMITS -> "إدارة الميزانيات"
                                    AppTab.ANALYTICS -> "ملخصك المالي"
                                    AppTab.SETTINGS -> "إعدادات التطبيق"
                                },
                                style = MaterialTheme.typography.labelSmall, color = TextSecondary
                            )
                        }
                    }
                },
                actions = {
                    if (selectedTab == AppTab.HOME || selectedTab == AppTab.TRANSACTIONS) {
                        IconButton(onClick = { scope.launch { syncSmsNow() } }, enabled = !isScanning) {
                            if (isScanning) CircularProgressIndicator(Modifier.size(20.dp), color = EmeraldAccent, strokeWidth = 2.dp)
                            else Icon(Icons.Default.Refresh, contentDescription = "فحص الرسائل", tint = EmeraldAccent)
                        }
                    }
                }
            )
        },
        bottomBar = {
            NavigationBar(containerColor = CharcoalSurface, tonalElevation = 0.dp) {
                AppTab.entries.forEach { tab ->
                    NavigationBarItem(
                        selected = selectedTab == tab,
                        onClick = { selectedTab = tab },
                        icon = { Text(tab.badge, color = if (selectedTab == tab) EmeraldAccent else TextSecondary, fontWeight = FontWeight.Bold) },
                        label = { ArabicBidiText(tab.label, color = if (selectedTab == tab) EmeraldAccent else TextSecondary, style = MaterialTheme.typography.labelSmall) },
                        alwaysShowLabel = true
                    )
                }
            }
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(13.dp)
        ) {
            when (selectedTab) {
                AppTab.HOME -> {
                    item {
                        Card(shape = RoundedCornerShape(22.dp), colors = CardDefaults.cardColors(containerColor = Color(0xFF173B36)), modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                ArabicBidiText("الرصيد الصافي المسجل", color = Color(0xFFB9D8CE))
                                Text(formatAed(currentBalance), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.ExtraBold, color = Color.White)
                                ArabicBidiText("إجمالي الدخل ناقص إجمالي المصروفات", color = Color(0xFFB9D8CE), style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                    item {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Card(Modifier.weight(1f), shape = RoundedCornerShape(17.dp), colors = CardDefaults.cardColors(containerColor = CharcoalCard)) {
                                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    ArabicBidiText("الدخل هذا الشهر", color = TextSecondary, style = MaterialTheme.typography.labelMedium)
                                    Text("+" + formatAed(monthIncome), color = EmeraldAccent, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                                }
                            }
                            Card(Modifier.weight(1f), shape = RoundedCornerShape(17.dp), colors = CardDefaults.cardColors(containerColor = CharcoalCard)) {
                                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    ArabicBidiText("المصروف هذا الشهر", color = TextSecondary, style = MaterialTheme.typography.labelMedium)
                                    Text("-" + formatAed(monthExpense), color = CoralAccent, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                                }
                            }
                        }
                    }
                    item {
                        Card(shape = RoundedCornerShape(18.dp), colors = CardDefaults.cardColors(containerColor = CharcoalCard), modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                ArabicBidiText("مقارنة الدخل والمصروف", fontWeight = FontWeight.Bold)
                                val maxAmount = maxOf(monthIncome, monthExpense, 1.0)
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    ArabicBidiText("الدخل", modifier = Modifier.width(52.dp), color = TextSecondary, style = MaterialTheme.typography.labelSmall)
                                    LinearProgressIndicator(progress = { (monthIncome / maxAmount).toFloat() }, modifier = Modifier.weight(1f).height(8.dp), color = EmeraldAccent, trackColor = CharcoalBg)
                                }
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    ArabicBidiText("المصروف", modifier = Modifier.width(52.dp), color = TextSecondary, style = MaterialTheme.typography.labelSmall)
                                    LinearProgressIndicator(progress = { (monthExpense / maxAmount).toFloat() }, modifier = Modifier.weight(1f).height(8.dp), color = CoralAccent, trackColor = CharcoalBg)
                                }
                            }
                        }
                    }
                    item {
                        Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                            Button(onClick = { scope.launch { syncSmsNow() } }, enabled = !isScanning, modifier = Modifier.weight(1f).height(50.dp), shape = RoundedCornerShape(14.dp), colors = ButtonDefaults.buttonColors(containerColor = EmeraldAccent, contentColor = Color(0xFF071A0E))) {
                                Icon(Icons.Default.Refresh, contentDescription = null)
                                Spacer(Modifier.width(5.dp))
                                ArabicBidiText(if (isScanning) "جاري الفحص" else "فحص رسائل البنك", color = Color(0xFF071A0E), fontWeight = FontWeight.Bold)
                            }
                            OutlinedButton(onClick = { selectedTab = AppTab.TRANSACTIONS }, modifier = Modifier.weight(1f).height(50.dp), shape = RoundedCornerShape(14.dp)) {
                                ArabicBidiText("كل العمليات", color = EmeraldAccent, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                    item {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            ArabicBidiText("أحدث العمليات", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                            TextButton(onClick = { selectedTab = AppTab.TRANSACTIONS }) { ArabicBidiText("عرض الكل", color = EmeraldAccent) }
                        }
                    }
                    if (transactions.isEmpty()) {
                        item {
                            Card(colors = CardDefaults.cardColors(containerColor = CharcoalCard), shape = RoundedCornerShape(16.dp)) {
                                Column(Modifier.fillMaxWidth().padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text("↔", color = EmeraldAccent, style = MaterialTheme.typography.headlineLarge)
                                    ArabicBidiText("لا توجد عمليات بعد", fontWeight = FontWeight.Bold)
                                    ArabicBidiText("افحص رسائل البنك لاستيراد عملياتك", color = TextSecondary, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    } else {
                        items(transactions.take(5), key = { "home-" + it.id }) { tx ->
                            TransactionRow(tx, { movingTransaction = tx }, { deletingTransaction = tx })
                        }
                    }
                    item {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            ArabicBidiText("حد الإنفاق اليومي", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                            TextButton(onClick = { dailyInput = (settings?.dailyGeneralLimit ?: 150.0).toString(); showDailyDialog = true }) { ArabicBidiText("تعديل", color = EmeraldAccent) }
                        }
                        dailyStatus?.let { st ->
                            val ratio = if (st.limit > 0.0) (st.spent / st.limit).toFloat().coerceIn(0f, 1f) else 0f
                            Card(colors = CardDefaults.cardColors(containerColor = CharcoalCard), shape = RoundedCornerShape(16.dp)) {
                                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(formatAed(st.spent), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                                    LinearProgressIndicator(progress = { ratio }, modifier = Modifier.fillMaxWidth(), color = EmeraldAccent, trackColor = CharcoalBg)
                                    ArabicBidiText("الحد: " + formatAed(st.limit) + "   •   المتبقي: " + formatAed(st.remaining), color = TextSecondary, style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                }
                AppTab.TRANSACTIONS -> {
                    item {
                        ArabicBidiText("كل العمليات (" + transactions.size + ")", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        OutlinedTextField(
                            value = transactionSearch, onValueChange = { transactionSearch = it },
                            modifier = Modifier.fillMaxWidth(), singleLine = true, shape = RoundedCornerShape(14.dp),
                            placeholder = { ArabicBidiText("ابحث باسم المتجر أو التصنيف أو المبلغ", color = TextSecondary) },
                            colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = EmeraldAccent, unfocusedBorderColor = CharcoalBorder, focusedTextColor = TextPrimary, unfocusedTextColor = TextPrimary, cursorColor = EmeraldAccent)
                        )
                    }
                    item {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf("الكل", "المصروف", "الدخل").forEach { f ->
                                FilterChip(selected = transactionFilter == f, onClick = { transactionFilter = f }, label = { ArabicBidiText(f) })
                            }
                        }
                    }
                    if (filteredTransactions.isEmpty()) {
                        item { ArabicBidiText("لا توجد نتائج مطابقة للبحث.", color = TextSecondary, modifier = Modifier.padding(16.dp)) }
                    } else {
                        items(filteredTransactions, key = { "tx-" + it.id }) { tx ->
                            TransactionRow(tx, { movingTransaction = tx }, { deletingTransaction = tx })
                        }
                    }
                }
                AppTab.LIMITS -> {
                    item {
                        ArabicBidiText("الميزانيات", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        ArabicBidiText("راقب استهلاكك مقارنة بالحدود التي حددتها", color = TextSecondary, style = MaterialTheme.typography.bodySmall)
                    }
                    dailyStatus?.let { st ->
                        item {
                            val ratio = if (st.limit > 0.0) (st.spent / st.limit).toFloat().coerceIn(0f, 1f) else 0f
                            val warning = st.usagePercent >= (settings?.warningThresholdPercent ?: 80)
                            Card(colors = CardDefaults.cardColors(containerColor = CharcoalCard), shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                        ArabicBidiText("الميزانية اليومية العامة", fontWeight = FontWeight.Bold)
                                        TextButton(onClick = { dailyInput = (settings?.dailyGeneralLimit ?: 150.0).toString(); showDailyDialog = true }) {
                                            Icon(Icons.Default.Edit, contentDescription = null, tint = EmeraldAccent, modifier = Modifier.size(16.dp))
                                            ArabicBidiText("تعديل", color = EmeraldAccent)
                                        }
                                    }
                                    Text(formatAed(st.spent) + " / " + formatAed(st.limit), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                                    LinearProgressIndicator(progress = { ratio }, modifier = Modifier.fillMaxWidth().height(8.dp), color = if (warning) CoralAccent else EmeraldAccent, trackColor = CharcoalBg)
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        ArabicBidiText("المتبقي: " + formatAed(st.remaining), color = if (warning) CoralAccent else TextSecondary, style = MaterialTheme.typography.labelSmall)
                                        ArabicBidiText(st.usagePercent.toInt().toString() + "% مستخدم", color = if (warning) CoralAccent else EmeraldAccent, style = MaterialTheme.typography.labelSmall)
                                    }
                                    if (warning) ArabicBidiText("اقتربت من الحد اليومي المحدد.", color = CoralAccent, style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                    if (categoryLimits.isEmpty()) {
                        item {
                            Card(colors = CardDefaults.cardColors(containerColor = CharcoalCard), shape = RoundedCornerShape(16.dp)) {
                                Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    ArabicBidiText("لا توجد ميزانيات للتصنيفات بعد", fontWeight = FontWeight.SemiBold)
                                    ArabicBidiText("يمكنك إضافة حدود للتصنيفات من إعدادات الحدود الحالية داخل التطبيق.", color = TextSecondary, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                    items(categoryLimits.filter { it.isEnabled }, key = { "limit-" + it.categoryName }) { rule ->
                        val cal = Calendar.getInstance()
                        val start = Calendar.getInstance().apply {
                            if (rule.period == LimitPeriod.MONTHLY) {
                                set(Calendar.DAY_OF_MONTH, 1)
                                set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
                            } else {
                                set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
                            }
                        }.timeInMillis
                        val spent = transactions.filter {
                            it.categoryName == rule.categoryName && it.type != TxType.INCOME && it.dateMillis >= start && it.dateMillis <= cal.timeInMillis
                        }.sumOf { it.amount }
                        val ratio = if (rule.limitAmount > 0.0) (spent / rule.limitAmount).toFloat().coerceIn(0f, 1f) else 0f
                        val over = spent > rule.limitAmount
                        val periodLabel = if (rule.period == LimitPeriod.MONTHLY) "هذا الشهر" else "اليوم"
                        Card(shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = CharcoalCard), modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(15.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                        ArabicBidiText(rule.categoryName, fontWeight = FontWeight.SemiBold)
                                        ArabicBidiText(periodLabel + " • " + formatAed(spent) + " من " + formatAed(rule.limitAmount), color = TextSecondary, style = MaterialTheme.typography.bodySmall)
                                    }
                                    IconButton(onClick = { editingCategory = rule; categoryLimitInput = rule.limitAmount.toString() }) {
                                        Icon(Icons.Default.Edit, contentDescription = "تعديل الميزانية", tint = EmeraldAccent)
                                    }
                                }
                                LinearProgressIndicator(progress = { ratio }, modifier = Modifier.fillMaxWidth().height(7.dp), color = if (over) CoralAccent else EmeraldAccent, trackColor = CharcoalBg)
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    ArabicBidiText(if (over) "تجاوزت الميزانية" else "المتبقي: " + formatAed((rule.limitAmount - spent).coerceAtLeast(0.0)), color = if (over) CoralAccent else TextSecondary, style = MaterialTheme.typography.labelSmall)
                                    ArabicBidiText((spent / rule.limitAmount.coerceAtLeast(1.0) * 100).toInt().toString() + "%", color = if (over) CoralAccent else EmeraldAccent, style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                }
                AppTab.ANALYTICS -> {
                    val currentMonthExpenses = monthTransactions.filter { it.type != TxType.INCOME }
                    val categoryBreakdown = currentMonthExpenses.groupBy { it.categoryName }
                        .mapValues { entry -> entry.value.sumOf { it.amount } }
                        .toList().sortedByDescending { it.second }.take(7)
                    val previousMonthStart = Calendar.getInstance().apply {
                        set(Calendar.DAY_OF_MONTH, 1)
                        add(Calendar.MONTH, -1)
                        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
                    }.timeInMillis
                    val currentMonthStart = Calendar.getInstance().apply {
                        set(Calendar.DAY_OF_MONTH, 1)
                        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
                    }.timeInMillis
                    val previousMonthExpenses = transactions.filter {
                        it.type != TxType.INCOME && it.dateMillis >= previousMonthStart && it.dateMillis < currentMonthStart
                    }.sumOf { it.amount }
                    val maxCategoryAmount = categoryBreakdown.maxOfOrNull { it.second } ?: 1.0
                    item {
                        ArabicBidiText("التحليلات", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        ArabicBidiText("أداءك المالي خلال الشهر الحالي", color = TextSecondary, style = MaterialTheme.typography.bodySmall)
                    }
                    item {
                        Card(colors = CardDefaults.cardColors(containerColor = CharcoalCard), shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(17.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                ArabicBidiText("ملخص هذا الشهر", color = TextSecondary, style = MaterialTheme.typography.labelMedium)
                                Text(formatAed(monthExpense), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.ExtraBold, color = CoralAccent)
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Column {
                                        ArabicBidiText("الدخل", color = TextSecondary, style = MaterialTheme.typography.labelSmall)
                                        Text(formatAed(monthIncome), color = EmeraldAccent, fontWeight = FontWeight.Bold)
                                    }
                                    Column(horizontalAlignment = Alignment.End) {
                                        ArabicBidiText("صافي الشهر", color = TextSecondary, style = MaterialTheme.typography.labelSmall)
                                        Text(formatAed(monthIncome - monthExpense), color = TextPrimary, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        }
                    }
                    item {
                        val difference = monthExpense - previousMonthExpenses
                        val percent = if (previousMonthExpenses > 0.0) (difference / previousMonthExpenses * 100).toInt() else 0
                        Card(colors = CardDefaults.cardColors(containerColor = CharcoalCard), shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                                ArabicBidiText("مقارنة بالشهر السابق", fontWeight = FontWeight.Bold)
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Column {
                                        ArabicBidiText("الشهر السابق", color = TextSecondary, style = MaterialTheme.typography.labelSmall)
                                        Text(formatAed(previousMonthExpenses), fontWeight = FontWeight.SemiBold)
                                    }
                                    Column(horizontalAlignment = Alignment.End) {
                                        ArabicBidiText("هذا الشهر", color = TextSecondary, style = MaterialTheme.typography.labelSmall)
                                        Text(formatAed(monthExpense), fontWeight = FontWeight.SemiBold)
                                    }
                                }
                                ArabicBidiText(
                                    when {
                                        previousMonthExpenses <= 0.0 && monthExpense <= 0.0 -> "لا توجد مصروفات مسجلة للمقارنة."
                                        previousMonthExpenses <= 0.0 -> "بدأ تسجيل المصروفات هذا الشهر."
                                        difference > 0.0 -> "المصروفات أعلى بنسبة " + percent + "% من الشهر السابق."
                                        difference < 0.0 -> "المصروفات أقل بنسبة " + (-percent) + "% من الشهر السابق."
                                        else -> "مصروفاتك مساوية للشهر السابق."
                                    },
                                    color = when { difference > 0.0 -> CoralAccent; difference < 0.0 -> EmeraldAccent; else -> TextSecondary },
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                        }
                    }
                    item {
                        Card(colors = CardDefaults.cardColors(containerColor = CharcoalCard), shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                ArabicBidiText("توزيع المصروفات حسب التصنيف", fontWeight = FontWeight.Bold)
                                if (categoryBreakdown.isEmpty()) {
                                    ArabicBidiText("ستظهر تفاصيل التصنيفات بعد تسجيل عمليات المصروف.", color = TextSecondary, style = MaterialTheme.typography.bodySmall)
                                } else {
                                    categoryBreakdown.forEach { (category, amount) ->
                                        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                                ArabicBidiText(category, style = MaterialTheme.typography.bodySmall)
                                                Text(formatAed(amount), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                                            }
                                            LinearProgressIndicator(progress = { (amount / maxCategoryAmount).toFloat().coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth().height(6.dp), color = EmeraldAccent, trackColor = CharcoalBg)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                AppTab.SETTINGS -> {
                    item {
                        ArabicBidiText("الإعدادات", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        Card(colors = CardDefaults.cardColors(containerColor = CharcoalCard), shape = RoundedCornerShape(18.dp)) {
                            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                ArabicBidiText("يعمل التطبيق محلياً على جهازك دون اتصال بالإنترنت.", color = TextSecondary)
                                ArabicBidiText("حماية الشاشة: مفعّلة", color = EmeraldAccent)
                                ArabicBidiText("إذن قراءة الرسائل: " + if (hasSmsPermission) "ممنوح" else "غير ممنوح", color = TextSecondary)
                                Button(onClick = { scope.launch { syncSmsNow() } }, enabled = !isScanning, modifier = Modifier.fillMaxWidth()) {
                                    ArabicBidiText(if (hasSmsPermission) "فحص رسائل البنك" else "منح إذن قراءة الرسائل", color = Color(0xFF071A0E), fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    pendingTransferReview?.let { pair ->
        AlertDialog(
            containerColor = CharcoalCard,
            onDismissRequest = { },
            title = {
                ArabicBidiText(
                    "اشتباه بتحويل بين حساباتك",
                    style = MaterialTheme.typography.titleLarge,
                    color = AmberAccent,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ArabicBidiText(
                        "تم العثور على سحب وإيداع بالمبلغ نفسه خلال 10 دقائق.",
                        color = TextPrimary
                    )
                    ArabicBidiText("المبلغ: ${formatAed(pair.first.amount)}", color = EmeraldAccent, fontWeight = FontWeight.Bold)
                    ArabicBidiText("السحب: ${pair.first.merchant}", color = TextSecondary)
                    ArabicBidiText("الإيداع: ${pair.second.merchant}", color = TextSecondary)
                    ArabicBidiText("هل هذه عملية تحويل بين حسابين تملكهما؟", color = TextPrimary)
                }
            },
            confirmButton = {
                TextButton(onClick = { scope.launch { resolveTransferReview(true) } }) {
                    ArabicBidiText("نعم، تحويل داخلي", color = EmeraldAccent, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { scope.launch { resolveTransferReview(false) } }) {
                    ArabicBidiText("لا، سجّل العمليتين", color = AmberAccent)
                }
            }
        )
    }

    selectedCategoryDetail?.let { categoryName ->
        val categoryTxs = transactions.filter { it.categoryName == categoryName }
        val categorySpent = categoryTxs
            .filter { it.type != TxType.INCOME }
            .sumOf { it.amount }

        AlertDialog(
            containerColor = CharcoalCard,
            onDismissRequest = { selectedCategoryDetail = null },
            title = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    ArabicBidiText(
                        text = categoryName,
                        style = MaterialTheme.typography.titleLarge,
                        color = TextPrimary,
                        fontWeight = FontWeight.Bold
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        ArabicBidiText(
                            text = "إجمالي الصرف في الفئة:",
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary
                        )
                        Text(
                            text = formatAed(categorySpent),
                            style = MaterialTheme.typography.bodySmall,
                            color = EmeraldAccent,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    ArabicBidiText(
                        text = "اضغط على المصروف لنقله أو على أيقونة الحذف لإزالته",
                        style = MaterialTheme.typography.labelSmall,
                        color = TextSecondary
                    )
                }
            },
            text = {
                if (categoryTxs.isEmpty()) {
                    ArabicBidiText(
                        text = "لا توجد مصروفات مسجلة ضمن هذه الفئة.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextSecondary
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier.heightIn(max = 360.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(categoryTxs, key = { it.id }) { tx ->
                            val isIncome = tx.type == TxType.INCOME
                            val sign = if (isIncome) "+" else "-"
                            val amountColor = if (isIncome) EmeraldAccent else TextPrimary
                            val dateStr = remember(tx.dateMillis) {
                                SimpleDateFormat("dd MMM • HH:mm", Locale.US).format(Date(tx.dateMillis))
                            }

                            Card(
                                onClick = {
                                    selectedCategoryDetail = null
                                    movingTransaction = tx
                                },
                                shape = RoundedCornerShape(12.dp),
                                colors = CardDefaults.cardColors(containerColor = CharcoalSurface),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(2.dp)
                                    ) {
                                        ArabicBidiText(
                                            text = "${tx.merchant} ✎",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = TextPrimary,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1
                                        )
                                        Text(
                                            text = dateStr,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = TextSecondary,
                                            maxLines = 1
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = "$sign${formatAed(tx.amount)}",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = amountColor,
                                            fontWeight = FontWeight.Bold
                                        )
                                        IconButton(onClick = {
                                            selectedCategoryDetail = null
                                            deletingTransaction = tx
                                        }) {
                                            Icon(
                                                imageVector = Icons.Default.Delete,
                                                contentDescription = "حذف العملية",
                                                tint = CoralAccent
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { selectedCategoryDetail = null }) {
                    ArabicBidiText("إغلاق", color = EmeraldAccent)
                }
            }
        )
    }

    deletingTransaction?.let { tx ->
        AlertDialog(
            containerColor = CharcoalCard,
            onDismissRequest = { deletingTransaction = null },
            title = {
                ArabicBidiText(
                    text = "تأكيد حذف العملية",
                    style = MaterialTheme.typography.titleMedium,
                    color = TextPrimary,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                ArabicBidiText(
                    text = "هل تريد حذف (${tx.merchant}) بقيمة ${formatAed(tx.amount)}؟",
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextSecondary
                )
            },
            confirmButton = {
                Column(horizontalAlignment = Alignment.End) {
                    TextButton(onClick = {
                        scope.launch {
                            deleteTransactionItem(tx, blockMerchantToo = true)
                            deletingTransaction = null
                        }
                    }) {
                        ArabicBidiText("حذف ومنع مستقبلاً", color = CoralAccent, fontWeight = FontWeight.Bold)
                    }
                    TextButton(onClick = {
                        scope.launch {
                            deleteTransactionItem(tx, blockMerchantToo = false)
                            deletingTransaction = null
                        }
                    }) {
                        ArabicBidiText("حذف هذه العملية فقط", color = AmberAccent, fontWeight = FontWeight.SemiBold)
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { deletingTransaction = null }) {
                    ArabicBidiText("إلغاء", color = TextSecondary)
                }
            }
        )
    }

    movingTransaction?.let { tx ->
        val availableCategories = remember(categoryLimits, tx.categoryName) {
            val fromRules = categoryLimits.map { it.categoryName }
            if (tx.categoryName !in fromRules) listOf(tx.categoryName) + fromRules else fromRules
        }

        AlertDialog(
            containerColor = CharcoalCard,
            onDismissRequest = { movingTransaction = null },
            title = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    ArabicBidiText(
                        text = "نقل المصروف إلى فئة أخرى",
                        style = MaterialTheme.typography.titleMedium,
                        color = TextPrimary,
                        fontWeight = FontWeight.Bold
                    )
                    ArabicBidiText(
                        text = "${tx.merchant} • ${formatAed(tx.amount)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary,
                        maxLines = 1
                    )
                }
            },
            text = {
                LazyColumn(
                    modifier = Modifier.heightIn(max = 320.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(availableCategories, key = { it }) { catName ->
                        val isCurrent = catName == tx.categoryName
                        val borderColor = if (isCurrent) EmeraldAccent else CharcoalBorder
                        val bgColor = if (isCurrent) EmeraldAccent.copy(alpha = 0.14f) else CharcoalSurface

                        Card(
                            onClick = {
                                scope.launch {
                                    moveTransactionToCategory(tx, catName)
                                    movingTransaction = null
                                }
                            },
                            shape = RoundedCornerShape(12.dp),
                            colors = CardDefaults.cardColors(containerColor = bgColor),
                            modifier = Modifier
                                .fillMaxWidth()
                                .border(1.dp, borderColor, RoundedCornerShape(12.dp))
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                ArabicBidiText(
                                    text = catName,
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = if (isCurrent) EmeraldAccent else TextPrimary,
                                    fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal
                                )
                                if (isCurrent) {
                                    ArabicBidiText(
                                        text = "الحالية",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = EmeraldAccent,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { movingTransaction = null }) {
                    ArabicBidiText("إلغاء", color = TextSecondary)
                }
            }
        )
    }

    if (showDailyDialog) {
        AlertDialog(
            containerColor = CharcoalCard,
            onDismissRequest = { showDailyDialog = false },
            title = { ArabicBidiText("تعديل الحد اليومي العام (AED)", color = TextPrimary) },
            text = {
                OutlinedTextField(
                    value = dailyInput,
                    onValueChange = { dailyInput = it },
                    singleLine = true
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val value = dailyInput.toDoubleOrNull()
                    if (value != null && value >= 0.0) {
                        scope.launch {
                            repo.updateDailyGeneralLimit(value, enabled = true)
                            refreshStatuses()
                            statusMessage = "تم تحديث الحد اليومي إلى ${formatAed(value)}"
                        }
                    }
                    showDailyDialog = false
                }) { ArabicBidiText("حفظ", color = EmeraldAccent) }
            },
            dismissButton = {
                TextButton(onClick = { showDailyDialog = false }) { ArabicBidiText("إلغاء", color = TextSecondary) }
            }
        )
    }

    editingCategory?.let { rule ->
        AlertDialog(
            containerColor = CharcoalCard,
            onDismissRequest = { editingCategory = null },
            title = { ArabicBidiText("تعديل حد: ${rule.categoryName}", color = TextPrimary) },
            text = {
                OutlinedTextField(
                    value = categoryLimitInput,
                    onValueChange = { categoryLimitInput = it },
                    singleLine = true
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val value = categoryLimitInput.toDoubleOrNull()
                    if (value != null && value >= 0.0) {
                        scope.launch {
                            repo.updateCategoryLimit(
                                categoryName = rule.categoryName,
                                newLimit = value,
                                period = rule.period,
                                enabled = true
                            )
                            refreshStatuses()
                            statusMessage = "تم تحديث حد ${rule.categoryName} إلى ${formatAed(value)}"
                        }
                    }
                    editingCategory = null
                }) { ArabicBidiText("حفظ", color = EmeraldAccent) }
            },
            dismissButton = {
                TextButton(onClick = { editingCategory = null }) { ArabicBidiText("إلغاء", color = TextSecondary) }
            }
        )
    }
}
