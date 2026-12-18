package com.example.ui.screens

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.biometric.BiometricManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Analytics
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.PauseCircle
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.Unarchive
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.example.domain.usecases.CompanyPortabilityManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.example.domain.models.CompanyLimitsConfig
import com.example.ui.theme.AppStrings
import java.util.Locale

@Composable
fun LimitsAndPauseSection(
    strings: AppStrings,
    limits: CompanyLimitsConfig,
    onSaveLimits: (CompanyLimitsConfig) -> Unit,
    onToggleCompanyPaused: (Boolean) -> Unit
) {
    var concurrentText by remember(limits) { mutableStateOf(limits.concurrentTasks.toString()) }
    var maxStepsText by remember(limits) { mutableStateOf(limits.maxStepsPerTask.toString()) }
    var maxRoundsText by remember(limits) { mutableStateOf(limits.maxMeetingRounds.toString()) }
    var projBudgetText by remember(limits) { mutableStateOf(String.format(Locale.US, "%.2f", limits.defaultProjectBudgetUsd)) }
    var empBudgetText by remember(limits) { mutableStateOf(String.format(Locale.US, "%.2f", limits.perEmployeeBudgetUsd)) }
    var taskBudgetText by remember(limits) { mutableStateOf(String.format(Locale.US, "%.2f", limits.perTaskBudgetUsd)) }
    var dailyCapText by remember(limits) { mutableStateOf(String.format(Locale.US, "%.2f", limits.dailySpendCapUsd)) }
    var reworkMaxText by remember(limits) { mutableStateOf(limits.maxReworkCycles.toString()) }
    var reviewAvgText by remember(limits) { mutableStateOf(String.format(Locale.US, "%.1f", limits.reviewPassAvgThreshold)) }
    var reviewMinText by remember(limits) { mutableStateOf(limits.reviewPassMinScore.toString()) }
    var fallbackInText by remember(limits) { mutableStateOf(String.format(Locale.US, "%.2f", limits.fallbackUnknownInPricePer1M)) }
    var fallbackOutText by remember(limits) { mutableStateOf(String.format(Locale.US, "%.2f", limits.fallbackUnknownOutPricePer1M)) }

    LaunchedEffect(limits) {
        concurrentText = limits.concurrentTasks.toString()
        maxStepsText = limits.maxStepsPerTask.toString()
        maxRoundsText = limits.maxMeetingRounds.toString()
        projBudgetText = String.format(Locale.US, "%.2f", limits.defaultProjectBudgetUsd)
        empBudgetText = String.format(Locale.US, "%.2f", limits.perEmployeeBudgetUsd)
        taskBudgetText = String.format(Locale.US, "%.2f", limits.perTaskBudgetUsd)
        dailyCapText = String.format(Locale.US, "%.2f", limits.dailySpendCapUsd)
        reworkMaxText = limits.maxReworkCycles.toString()
        reviewAvgText = String.format(Locale.US, "%.1f", limits.reviewPassAvgThreshold)
        reviewMinText = limits.reviewPassMinScore.toString()
        fallbackInText = String.format(Locale.US, "%.2f", limits.fallbackUnknownInPricePer1M)
        fallbackOutText = String.format(Locale.US, "%.2f", limits.fallbackUnknownOutPricePer1M)
    }

    Card(
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Speed, null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(12.dp))
                Column {
                    Text(strings.limitsCardTitle, style = MaterialTheme.typography.titleMedium)
                    Text(
                        strings.limitsCardSubtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.PauseCircle, null, tint = MaterialTheme.colorScheme.error)
                    Spacer(Modifier.width(8.dp))
                    Column {
                        Text(strings.companyPausedLabel, style = MaterialTheme.typography.titleSmall)
                        Text(
                            strings.companyPausedSubtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Switch(
                    checked = limits.companyPaused,
                    onCheckedChange = onToggleCompanyPaused,
                    modifier = Modifier.testTag("switch_company_paused")
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = strings.autoApprovePlansSettingLabel,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f)
                )
                Switch(
                    checked = limits.autoApprovePlans,
                    onCheckedChange = { onSaveLimits(limits.copy(autoApprovePlans = it)) },
                    modifier = Modifier.testTag("switch_auto_approve_plans")
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = strings.requireFinalSignOffLabel,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f)
                )
                Switch(
                    checked = limits.requireFinalSignOff,
                    onCheckedChange = { onSaveLimits(limits.copy(requireFinalSignOff = it)) },
                    modifier = Modifier.testTag("switch_require_final_signoff")
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = strings.budgetCapsEnabledLabel,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f)
                )
                Switch(
                    checked = limits.budgetCapsEnabled,
                    onCheckedChange = { onSaveLimits(limits.copy(budgetCapsEnabled = it)) },
                    modifier = Modifier.testTag("switch_budget_caps_enabled")
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = concurrentText,
                    onValueChange = { concurrentText = it },
                    label = { Text(strings.limitConcurrentTasksLabel) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.weight(1f).testTag("input_limit_concurrent")
                )
                OutlinedTextField(
                    value = maxStepsText,
                    onValueChange = { maxStepsText = it },
                    label = { Text(strings.limitMaxStepsLabel) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.weight(1f).testTag("input_limit_steps")
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = maxRoundsText,
                    onValueChange = { maxRoundsText = it },
                    label = { Text(strings.limitMaxMeetingRoundsLabel) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.weight(1f).testTag("input_limit_rounds")
                )
                OutlinedTextField(
                    value = reworkMaxText,
                    onValueChange = { reworkMaxText = it },
                    label = { Text(strings.limitReworkMaxLabel) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.weight(1f).testTag("input_limit_rework")
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = projBudgetText,
                    onValueChange = { projBudgetText = it },
                    label = { Text(strings.limitProjectBudgetLabel) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.weight(1f).testTag("input_limit_proj_budget")
                )
                OutlinedTextField(
                    value = empBudgetText,
                    onValueChange = { empBudgetText = it },
                    label = { Text(strings.limitEmployeeBudgetLabel) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.weight(1f).testTag("input_limit_emp_budget")
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = taskBudgetText,
                    onValueChange = { taskBudgetText = it },
                    label = { Text(strings.limitPerTaskBudgetLabel) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.weight(1f).testTag("input_limit_task_budget")
                )
                OutlinedTextField(
                    value = dailyCapText,
                    onValueChange = { dailyCapText = it },
                    label = { Text(strings.limitDailySpendCapLabel) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.weight(1f).testTag("input_limit_daily_cap")
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = reviewAvgText,
                    onValueChange = { reviewAvgText = it },
                    label = { Text(strings.reviewPassAvgLabel) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.weight(1f).testTag("input_limit_review_avg")
                )
                OutlinedTextField(
                    value = reviewMinText,
                    onValueChange = { reviewMinText = it },
                    label = { Text(strings.reviewPassMinLabel) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.weight(1f).testTag("input_limit_review_min")
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = fallbackInText,
                    onValueChange = { fallbackInText = it },
                    label = { Text(strings.fallbackInPriceLabel) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.weight(1f).testTag("input_fallback_in_price")
                )
                OutlinedTextField(
                    value = fallbackOutText,
                    onValueChange = { fallbackOutText = it },
                    label = { Text(strings.fallbackOutPriceLabel) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.weight(1f).testTag("input_fallback_out_price")
                )
            }

            Button(
                onClick = {
                    val updated = limits.copy(
                        concurrentTasks = concurrentText.toIntOrNull() ?: limits.concurrentTasks,
                        maxStepsPerTask = maxStepsText.toIntOrNull() ?: limits.maxStepsPerTask,
                        maxMeetingRounds = maxRoundsText.toIntOrNull() ?: limits.maxMeetingRounds,
                        defaultProjectBudgetUsd = projBudgetText.toDoubleOrNull() ?: limits.defaultProjectBudgetUsd,
                        perEmployeeBudgetUsd = empBudgetText.toDoubleOrNull() ?: limits.perEmployeeBudgetUsd,
                        perTaskBudgetUsd = taskBudgetText.toDoubleOrNull() ?: limits.perTaskBudgetUsd,
                        dailySpendCapUsd = dailyCapText.toDoubleOrNull() ?: limits.dailySpendCapUsd,
                        maxReworkCycles = reworkMaxText.toIntOrNull() ?: limits.maxReworkCycles,
                        reviewPassAvgThreshold = reviewAvgText.toDoubleOrNull() ?: limits.reviewPassAvgThreshold,
                        reviewPassMinScore = reviewMinText.toIntOrNull() ?: limits.reviewPassMinScore,
                        fallbackUnknownInPricePer1M = fallbackInText.toDoubleOrNull() ?: limits.fallbackUnknownInPricePer1M,
                        fallbackUnknownOutPricePer1M = fallbackOutText.toDoubleOrNull() ?: limits.fallbackUnknownOutPricePer1M
                    )
                    onSaveLimits(updated)
                },
                modifier = Modifier.testTag("save_limits_button")
            ) {
                Icon(Icons.Outlined.Save, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(strings.saveLimitsBtn)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SecurityAuditPortabilitySection(
    strings: AppStrings,
    biometricEnabled: Boolean,
    onToggleBiometric: (Boolean) -> Unit,
    onOpenAuditDashboard: () -> Unit,
    onExportZip: (Context, Uri, String?) -> Unit,
    onImportZip: (Context, Uri, String?) -> Unit,
    onShowMessage: (String) -> Unit
) {
    val context = LocalContext.current
    var showExportDialog by remember { mutableStateOf(false) }
    var showImportDialog by remember { mutableStateOf(false) }
    var includeEncryptedKeys by remember { mutableStateOf(false) }
    var exportPassphrase by remember { mutableStateOf("") }
    var importPassphrase by remember { mutableStateOf("") }

    var hasNotifPermission by remember {
        mutableStateOf(
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        )
    }

    val notifPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasNotifPermission = granted
        onShowMessage(
            if (granted) "Notifications enabled." else "Notifications permission denied; alerts remain visible in Ops Room."
        )
    }

    val exportZipLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        if (uri != null) {
            val pass = if (includeEncryptedKeys) exportPassphrase.trim() else null
            onExportZip(context, uri, pass)
            exportPassphrase = ""
            includeEncryptedKeys = false
        }
    }

    val importZipLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val pass = importPassphrase.trim().ifBlank { null }
            onImportZip(context, uri, pass)
            importPassphrase = ""
        }
    }

    Card(
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Security, null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(12.dp))
                Column {
                    Text(strings.securityPortabilityTitle, style = MaterialTheme.typography.titleMedium)
                    Text(
                        strings.securityPortabilitySubtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.NotificationsActive, null, tint = MaterialTheme.colorScheme.secondary)
                        Spacer(Modifier.width(8.dp))
                        Text(strings.notificationsPermLabel, style = MaterialTheme.typography.bodyMedium)
                    }
                    OutlinedButton(
                        enabled = !hasNotifPermission,
                        onClick = { notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) },
                        modifier = Modifier.testTag("grant_notifications_button")
                    ) {
                        Text(if (hasNotifPermission) "OK" else strings.grantNotificationsBtn)
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.Fingerprint, null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(8.dp))
                    Column {
                        Text(strings.biometricLockLabel, style = MaterialTheme.typography.titleSmall)
                        Text(
                            strings.biometricLockSubtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Switch(
                    checked = biometricEnabled,
                    onCheckedChange = { wantEnable ->
                        if (wantEnable) {
                            val canAuth = BiometricManager.from(context).canAuthenticate(
                                BiometricManager.Authenticators.BIOMETRIC_STRONG or
                                    BiometricManager.Authenticators.DEVICE_CREDENTIAL
                            )
                            if (canAuth == BiometricManager.BIOMETRIC_SUCCESS) {
                                onToggleBiometric(true)
                            } else {
                                onShowMessage("No biometric or device PIN/pattern credential enrolled on this device.")
                            }
                        } else {
                            onToggleBiometric(false)
                        }
                    },
                    modifier = Modifier.testTag("switch_biometric_lock")
                )
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = onOpenAuditDashboard,
                    modifier = Modifier.testTag("open_audit_dashboard_button")
                ) {
                    Icon(Icons.Outlined.Analytics, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(strings.openAuditDashboardBtn)
                }
                OutlinedButton(
                    onClick = { showExportDialog = true },
                    modifier = Modifier.testTag("export_zip_button")
                ) {
                    Icon(Icons.Outlined.Archive, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(strings.exportCompanyZipBtn)
                }
                OutlinedButton(
                    onClick = { showImportDialog = true },
                    modifier = Modifier.testTag("import_zip_button")
                ) {
                    Icon(Icons.Outlined.Unarchive, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(strings.importCompanyZipBtn)
                }
            }

            Text(
                text = strings.keysExcludedNote,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    if (showExportDialog) {
        val passTooShort = includeEncryptedKeys && exportPassphrase.trim().length < CompanyPortabilityManager.MIN_PASSPHRASE_LENGTH
        AlertDialog(
            onDismissRequest = { showExportDialog = false },
            title = { Text(strings.exportCompanyZipBtn) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = includeEncryptedKeys,
                            onCheckedChange = { includeEncryptedKeys = it }
                        )
                        Text(
                            text = "Include passphrase-encrypted API keys (PBKDF2 + AES-GCM)",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    if (includeEncryptedKeys) {
                        OutlinedTextField(
                            value = exportPassphrase,
                            onValueChange = { exportPassphrase = it },
                            label = { Text("Backup Passphrase (min ${CompanyPortabilityManager.MIN_PASSPHRASE_LENGTH} chars)") },
                            visualTransformation = PasswordVisualTransformation(),
                            singleLine = true,
                            isError = passTooShort,
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else {
                        Text(
                            text = "All API keys and secrets will be strictly excluded from this backup.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = !passTooShort,
                    onClick = {
                        showExportDialog = false
                        exportZipLauncher.launch("ai_company_backup.zip")
                    }
                ) {
                    Text(strings.exportCompanyZipBtn)
                }
            },
            dismissButton = {
                TextButton(onClick = { showExportDialog = false }) {
                    Text(strings.cancelBtn)
                }
            }
        )
    }

    if (showImportDialog) {
        AlertDialog(
            onDismissRequest = { showImportDialog = false },
            title = { Text(strings.importCompanyZipBtn) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Leave passphrase blank for key-free backups, or enter the backup passphrase to restore encrypted keys.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = importPassphrase,
                        onValueChange = { importPassphrase = it },
                        label = { Text("Key Passphrase (optional)") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showImportDialog = false
                        importZipLauncher.launch(arrayOf("application/zip", "application/octet-stream"))
                    }
                ) {
                    Text(strings.importCompanyZipBtn)
                }
            },
            dismissButton = {
                TextButton(onClick = { showImportDialog = false }) {
                    Text(strings.cancelBtn)
                }
            }
        )
    }
}
