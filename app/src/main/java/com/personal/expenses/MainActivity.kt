package com.personal.expenses

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.ReceiptLong
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.personal.expenses.data.*
import com.personal.expenses.limits.LimitStatus
import com.personal.expenses.parser.LimitPeriod
import com.personal.expenses.parser.TxType
import com.personal.expenses.sms.SmsReader
import kotlinx.coroutines.launch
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

private val ExpenTrackDarkColors = darkColorScheme(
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

private enum class AppTab(val label: String) {
    HOME("الرئيسية"),
    TRANSACTIONS("العمليات"),
    LIMITS("الحدود")
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val db = ExpenseDatabase.getInstance(this)
        val repo = BudgetRepository(db.expenseDao())
        val smsReader = SmsReader(this)

        setContent {
            MaterialTheme(colorScheme = ExpenTrackDarkColors) {
                ExpenseAppScreen(
                    dao = db.expenseDao(),
                    repo = repo,
                    smsReader = smsReader
                )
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

    val transactions by dao.observeAllTransactions().collectAsState(initial = emptyList())
    val categoryLimits by dao.observeCategoryLimits().collectAsState(initial = emptyList())
    val settings by dao.observeSettings().collectAsState(initial = null)

    var selectedTab by remember { mutableStateOf(AppTab.HOME) }
    var isScanning by remember { mutableStateOf(false) }
    var dailyStatus by remember { mutableStateOf<LimitStatus?>(null) }
    var categoryStatuses by remember { mutableStateOf<List<LimitStatus>>(emptyList()) }
    var statusMessage by remember { mutableStateOf("ExpenTrack • جاهز محلياً بدون إنترنت") }

    var showDailyDialog by remember { mutableStateOf(false) }
    var dailyInput by remember { mutableStateOf("") }

    var showDepositDialog by remember { mutableStateOf(false) }
    var depositAmountInput by remember { mutableStateOf("") }
    var depositNoteInput by remember { mutableStateOf("إيداع يدوي") }

    var editingCategory by remember { mutableStateOf<CategoryLimitEntity?>(null) }
    var categoryLimitInput by remember { mutableStateOf("") }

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

    suspend fun syncSmsNow() {
        if (!hasSmsPermission) {
            permissionLauncher.launch(Manifest.permission.READ_SMS)
            return
        }
        isScanning = true
        try {
            val currentSettings = dao.getSettingsOnce() ?: BudgetSettingsEntity()
            val parsedList = smsReader.readNewExpenseTransactions(currentSettings.lastSmsScanMillis)
            var addedCount = 0
            var maxDate = currentSettings.lastSmsScanMillis

            for (tx in parsedList) {
                val existsByExt = tx.externalId?.let { dao.countByExternalId(it) > 0 } ?: false
                val existsExact = dao.countExactDuplicate(tx.amount, tx.merchant, tx.dateMillis) > 0
                if (!existsByExt && !existsExact) {
                    val insertedId = dao.insertTransaction(tx)
                    if (insertedId != -1L) addedCount++
                }
                if (tx.dateMillis > maxDate) {
                    maxDate = tx.dateMillis
                }
            }

            dao.saveSettings(currentSettings.copy(lastSmsScanMillis = maxDate))
            refreshStatuses()
            statusMessage = "تم الفحص: أُضيفت $addedCount عملية جديدة."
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

    Scaffold(
        containerColor = CharcoalBg,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = CharcoalBg,
                    titleContentColor = TextPrimary
                ),
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(EmeraldAccent.copy(alpha = 0.16f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.AccountBalanceWallet,
                                contentDescription = null,
                                tint = EmeraldAccent,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Column {
                            Text(
                                text = "ExpenTrack",
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = statusMessage,
                                style = MaterialTheme.typography.labelSmall,
                                color = TextSecondary,
                                maxLines = 1
                            )
                        }
                    }
                }
            )
        },
        bottomBar = {
            NavigationBar(
                containerColor = CharcoalSurface,
                tonalElevation = 0.dp
            ) {
                NavigationBarItem(
                    selected = selectedTab == AppTab.HOME,
                    onClick = { selectedTab = AppTab.HOME },
                    icon = { Icon(Icons.Outlined.Home, contentDescription = null) },
                    label = { Text(AppTab.HOME.label) }
                )
                NavigationBarItem(
                    selected = selectedTab == AppTab.TRANSACTIONS,
                    onClick = { selectedTab = AppTab.TRANSACTIONS },
                    icon = { Icon(Icons.Outlined.ReceiptLong, contentDescription = null) },
                    label = { Text(AppTab.TRANSACTIONS.label) }
                )
                NavigationBarItem(
                    selected = selectedTab == AppTab.LIMITS,
                    onClick = { selectedTab = AppTab.LIMITS },
                    icon = { Icon(Icons.Outlined.Tune, contentDescription = null) },
                    label = { Text(AppTab.LIMITS.label) }
                )
            }
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            contentPadding = PaddingValues(bottom = 20.dp)
        ) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = { scope.launch { syncSmsNow() } },
                        enabled = !isScanning,
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = EmeraldAccent,
                            contentColor = Color(0xFF071A0E)
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = if (isScanning) "جاري الفحص..." else "فحص SMS",
                            fontWeight = FontWeight.Bold
                        )
                    }

                    OutlinedButton(
                        onClick = {
                            depositAmountInput = ""
                            depositNoteInput = "إيداع يدوي"
                            showDepositDialog = true
                        },
                        shape = RoundedCornerShape(14.dp),
                        border = ButtonDefaults.outlinedButtonBorder.copy(
                            brush = SolidColor(CharcoalBorder)
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Add,
                            contentDescription = null,
                            tint = TextPrimary,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("إيداع يدوي", color = TextPrimary, fontWeight = FontWeight.SemiBold)
                    }
                }
            }

            if (selectedTab == AppTab.HOME || selectedTab == AppTab.LIMITS) {
                item {
                    dailyStatus?.let { st ->
                        val ratio = if (st.limit > 0.0) (st.spent / st.limit).toFloat().coerceIn(0f, 1f) else 0f
                        val barColor = when {
                            st.usagePercent >= 90.0 -> CoralAccent
                            st.usagePercent >= 70.0 -> AmberAccent
                            else -> EmeraldAccent
                        }

                        Card(
                            shape = RoundedCornerShape(20.dp),
                            colors = CardDefaults.cardColors(containerColor = CharcoalCard),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(18.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "مصروف اليوم والحد العام",
                                        style = MaterialTheme.typography.titleMedium,
                                        color = TextSecondary,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    TextButton(onClick = {
                                        dailyInput = (settings?.dailyGeneralLimit ?: 150.0).toString()
                                        showDailyDialog = true
                                    }) {
                                        Text("تعديل الحد", color = EmeraldAccent)
                                    }
                                }

                                Text(
                                    text = "${String.format("%.2f", st.spent)} AED",
                                    style = MaterialTheme.typography.headlineMedium,
                                    color = TextPrimary,
                                    fontWeight = FontWeight.Bold
                                )

                                LinearProgressIndicator(
                                    progress = { ratio },
                                    color = barColor,
                                    trackColor = CharcoalBg,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(8.dp)
                                        .clip(CircleShape)
                                )

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = "الحد: ${String.format("%.2f", st.limit)} AED",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = TextSecondary
                                    )
                                    Text(
                                        text = "المتبقي: ${String.format("%.2f", st.remaining)} AED (${st.usagePercent.toInt()}%)",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = barColor,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (selectedTab == AppTab.LIMITS) {
                item {
                    Text(
                        text = "حدود الفئات",
                        style = MaterialTheme.typography.titleMedium,
                        color = TextPrimary,
                        fontWeight = FontWeight.Bold
                    )
                }

                items(categoryLimits, key = { it.categoryName }) { rule ->
                    val status = categoryStatuses.find { it.label == rule.categoryName }
                    val spentVal = status?.spent ?: 0.0
                    val ratio = if (rule.limitAmount > 0.0) (spentVal / rule.limitAmount).toFloat().coerceIn(0f, 1f) else 0f
                    val periodLabel = if (rule.period == LimitPeriod.DAILY) "يومي" else "شهري"

                    Card(
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = CharcoalCard),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "${rule.categoryName} • $periodLabel",
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = TextPrimary,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        text = "المستهلك ${String.format("%.2f", spentVal)} من ${String.format("%.2f", rule.limitAmount)} AED",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = TextSecondary
                                    )
                                }
                                IconButton(onClick = {
                                    editingCategory = rule
                                    categoryLimitInput = rule.limitAmount.toString()
                                }) {
                                    Icon(
                                        imageVector = Icons.Outlined.Edit,
                                        contentDescription = "تعديل",
                                        tint = EmeraldAccent
                                    )
                                }
                            }
                            LinearProgressIndicator(
                                progress = { ratio },
                                color = if (ratio >= 0.9f) CoralAccent else EmeraldAccent,
                                trackColor = CharcoalBg,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(6.dp)
                                    .clip(CircleShape)
                            )
                        }
                    }
                }
            }

            if (selectedTab == AppTab.HOME || selectedTab == AppTab.TRANSACTIONS) {
                val visibleTransactions = if (selectedTab == AppTab.HOME) transactions.take(6) else transactions

                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (selectedTab == AppTab.HOME) "أحدث العمليات" else "كل العمليات (${transactions.size})",
                            style = MaterialTheme.typography.titleMedium,
                            color = TextPrimary,
                            fontWeight = FontWeight.Bold
                        )
                        if (selectedTab == AppTab.HOME && transactions.size > 6) {
                            TextButton(onClick = { selectedTab = AppTab.TRANSACTIONS }) {
                                Text("عرض الكل", color = EmeraldAccent)
                            }
                        }
                    }
                }

                if (visibleTransactions.isEmpty()) {
                    item {
                        Card(
                            shape = RoundedCornerShape(16.dp),
                            colors = CardDefaults.cardColors(containerColor = CharcoalCard),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = "لا توجد عمليات مسجلة بعد. اضغط (فحص SMS) أو (+ إيداع يدوي).",
                                style = MaterialTheme.typography.bodyMedium,
                                color = TextSecondary,
                                modifier = Modifier.padding(18.dp)
                            )
                        }
                    }
                }

                items(visibleTransactions, key = { it.id }) { tx ->
                    val isIncome = tx.type == TxType.INCOME
                    val sign = if (isIncome) "+" else "-"
                    val amountColor = if (isIncome) EmeraldAccent else TextPrimary
                    val badgeBg = if (isIncome) EmeraldAccent.copy(alpha = 0.14f) else CharcoalSurface
                    val dateStr = remember(tx.dateMillis) {
                        SimpleDateFormat("dd MMM • HH:mm", Locale.getDefault()).format(Date(tx.dateMillis))
                    }

                    Card(
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = CharcoalCard),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(40.dp)
                                        .clip(CircleShape)
                                        .background(badgeBg),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = tx.categoryName.take(1).uppercase(),
                                        color = if (isIncome) EmeraldAccent else TextPrimary,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                                Column {
                                    Text(
                                        text = tx.merchant,
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = TextPrimary,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1
                                    )
                                    Text(
                                        text = "${tx.categoryName} • $dateStr",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = TextSecondary,
                                        maxLines = 1
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.width(8.dp))

                            Text(
                                text = "$sign${String.format("%.2f", tx.amount)} AED",
                                style = MaterialTheme.typography.bodyLarge,
                                color = amountColor,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }
        }
    }

    if (showDailyDialog) {
        AlertDialog(
            containerColor = CharcoalCard,
            onDismissRequest = { showDailyDialog = false },
            title = { Text("تعديل الحد اليومي العام (AED)", color = TextPrimary) },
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
                            statusMessage = "تم تحديث الحد اليومي إلى $value AED"
                        }
                    }
                    showDailyDialog = false
                }) { Text("حفظ", color = EmeraldAccent) }
            },
            dismissButton = {
                TextButton(onClick = { showDailyDialog = false }) { Text("إلغاء", color = TextSecondary) }
            }
        )
    }

    editingCategory?.let { rule ->
        AlertDialog(
            containerColor = CharcoalCard,
            onDismissRequest = { editingCategory = null },
            title = { Text("تعديل حد: ${rule.categoryName}", color = TextPrimary) },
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
                            statusMessage = "تم تحديث حد ${rule.categoryName} إلى $value AED"
                        }
                    }
                    editingCategory = null
                }) { Text("حفظ", color = EmeraldAccent) }
            },
            dismissButton = {
                TextButton(onClick = { editingCategory = null }) { Text("إلغاء", color = TextSecondary) }
            }
        )
    }

    if (showDepositDialog) {
        AlertDialog(
            containerColor = CharcoalCard,
            onDismissRequest = { showDepositDialog = false },
            title = { Text("إضافة إيداع يدوي (AED)", color = TextPrimary) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = depositAmountInput,
                        onValueChange = { depositAmountInput = it },
                        label = { Text("المبلغ") },
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = depositNoteInput,
                        onValueChange = { depositNoteInput = it },
                        label = { Text("ملاحظة / مصدر الإيداع") },
                        singleLine = true
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val amount = depositAmountInput.toDoubleOrNull()
                    if (amount != null && amount > 0.0) {
                        scope.launch {
                            repo.addManualDeposit(amount = amount, note = depositNoteInput)
                            refreshStatuses()
                            statusMessage = "تم تسجيل إيداع يدوي بقيمة $amount AED"
                        }
                    }
                    showDepositDialog = false
                }) { Text("إضافة", color = EmeraldAccent) }
            },
            dismissButton = {
                TextButton(onClick = { showDepositDialog = false }) { Text("إلغاء", color = TextSecondary) }
            }
        )
    }
}
