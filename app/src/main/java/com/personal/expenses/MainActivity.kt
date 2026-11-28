package com.personal.expenses

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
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

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val db = ExpenseDatabase.getInstance(this)
        val repo = BudgetRepository(db.expenseDao())
        val smsReader = SmsReader(this)

        setContent {
            ExpenseAppScreen(
                dao = db.expenseDao(),
                repo = repo,
                smsReader = smsReader
            )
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

    var dailyStatus by remember { mutableStateOf<LimitStatus?>(null) }
    var categoryStatuses by remember { mutableStateOf<List<LimitStatus>>(emptyList()) }
    var statusMessage by remember { mutableStateOf("جاهز - يعمل محلياً بدون إنترنت") }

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
            "تم منح إذن قراءة الرسائل. اضغط فحص SMS الآن."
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
    }

    LaunchedEffect(Unit) {
        repo.ensureDefaultsInitialized()
        refreshStatuses()
    }

    LaunchedEffect(transactions, categoryLimits, settings) {
        refreshStatuses()
    }

    Scaffold(
        topBar = {
            TopAppBar(title = { Text("مصاريف الشخصية (محلي)") })
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = { scope.launch { syncSmsNow() } },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("فحص رسائل SMS")
                    }
                    OutlinedButton(
                        onClick = {
                            depositAmountInput = ""
                            depositNoteInput = "إيداع يدوي"
                            showDepositDialog = true
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("+ إيداع يدوي")
                    }
                }
                Spacer(modifier = Modifier.height(4.dp))
                Text(statusMessage, style = MaterialTheme.typography.bodySmall)
            }

            item {
                dailyStatus?.let { st ->
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = "الحد اليومي العام",
                                    fontWeight = FontWeight.Bold
                                )
                                TextButton(onClick = {
                                    dailyInput = (settings?.dailyGeneralLimit ?: 150.0).toString()
                                    showDailyDialog = true
                                }) {
                                    Text("تعديل الحد")
                                }
                            }
                            Text(
                                "المصروف اليوم: ${String.format("%.2f", st.spent)} / ${String.format("%.2f", st.limit)} AED"
                            )
                            Text(
                                "المتبقي: ${String.format("%.2f", st.remaining)} AED (${st.usagePercent.toInt()}%)"
                            )
                        }
                    }
                }
            }

            item {
                Text(
                    "حدود الفئات (اضغط تعديل لتغيير أي حد)",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            }

            items(categoryLimits, key = { it.categoryName }) { rule ->
                val status = categoryStatuses.find { it.label == rule.categoryName }
                val periodLabel = if (rule.period == LimitPeriod.DAILY) "يومي" else "شهري"
                Card(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("${rule.categoryName} ($periodLabel)", fontWeight = FontWeight.SemiBold)
                            Text(
                                "الحد: ${String.format("%.2f", rule.limitAmount)} AED | المستهلك: ${String.format("%.2f", status?.spent ?: 0.0)} AED",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                        TextButton(onClick = {
                            editingCategory = rule
                            categoryLimitInput = rule.limitAmount.toString()
                        }) {
                            Text("تعديل")
                        }
                    }
                }
            }

            item {
                Text(
                    "سجل العمليات (${transactions.size})",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            }

            items(transactions, key = { it.id }) { tx ->
                val sign = if (tx.type == TxType.INCOME) "+" else "-"
                val dateStr = remember(tx.dateMillis) {
                    SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(tx.dateMillis))
                }
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text("${tx.merchant} ($sign${String.format("%.2f", tx.amount)} AED)", fontWeight = FontWeight.Bold)
                        Text("الفئة: ${tx.categoryName} | $dateStr", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }

    if (showDailyDialog) {
        AlertDialog(
            onDismissRequest = { showDailyDialog = false },
            title = { Text("تعديل الحد اليومي العام (AED)") },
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
                }) { Text("حفظ") }
            },
            dismissButton = {
                TextButton(onClick = { showDailyDialog = false }) { Text("إلغاء") }
            }
        )
    }

    editingCategory?.let { rule ->
        AlertDialog(
            onDismissRequest = { editingCategory = null },
            title = { Text("تعديل حد: ${rule.categoryName}") },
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
                }) { Text("حفظ") }
            },
            dismissButton = {
                TextButton(onClick = { editingCategory = null }) { Text("إلغاء") }
            }
        )
    }

    if (showDepositDialog) {
        AlertDialog(
            onDismissRequest = { showDepositDialog = false },
            title = { Text("إضافة إيداع يدوي (AED)") },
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
                }) { Text("إضافة") }
            },
            dismissButton = {
                TextButton(onClick = { showDepositDialog = false }) { Text("إلغاء") }
            }
        )
    }
}
