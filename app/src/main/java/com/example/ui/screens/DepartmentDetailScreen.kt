package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.data.room.entity.DepartmentEntity
import com.example.data.room.entity.EmployeeEntity
import com.example.domain.models.AppLanguage
import com.example.domain.models.EmployeeStatus
import com.example.ui.components.ScreenUiState
import com.example.ui.theme.AppStrings

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DepartmentDetailScreen(
    departmentId: String,
    strings: AppStrings,
    language: AppLanguage,
    companyState: ScreenUiState<CompanyContentData>,
    onBack: () -> Unit,
    onOpenEmployee: (String) -> Unit,
    onOpenDm: (String) -> Unit,
    onSaveDepartment: (DepartmentEntity) -> Unit,
    onSaveEmployee: (
        EmployeeEntity?, String, String?, String, String, String, String, String,
        Int, List<String>, String, String, String, List<String>,
        String?, String?, String?, String?, Double, String, EmployeeStatus
    ) -> Unit
) {
    BackHandler(onBack = onBack)

    val data = (companyState as? ScreenUiState.Content)?.data
    val department = data?.departments?.firstOrNull { it.id == departmentId }
    val specialists = data?.employees?.filter { it.departmentId == departmentId }.orEmpty()
    var showEditDept by remember { mutableStateOf(false) }
    var showHireIntoDept by remember { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxSize()) {
        TopAppBar(
            title = {
                Text(
                    text = department?.let { if (language == AppLanguage.AR) it.nameAr else it.name }
                        ?: strings.departmentsTab
                )
            },
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = strings.closeBtn)
                }
            },
            actions = {
                if (department != null) {
                    IconButton(onClick = { showEditDept = true }) {
                        Icon(Icons.Outlined.Edit, contentDescription = strings.editBtn)
                    }
                }
            }
        )

        if (department == null || data == null) {
            Column(modifier = Modifier.padding(20.dp)) {
                Text(text = strings.loadingLabel, style = MaterialTheme.typography.bodyMedium)
            }
        } else {
            val headEmp = specialists.firstOrNull { it.id == department.headEmployeeId }
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(text = strings.charterLabel, style = MaterialTheme.typography.labelLarge)
                            Text(text = department.charter, style = MaterialTheme.typography.bodyMedium)
                            Text(text = strings.kpisLabel, style = MaterialTheme.typography.labelLarge)
                            Text(text = department.kpis, style = MaterialTheme.typography.bodySmall)
                            Text(
                                text = "${strings.headLabel}: ${headEmp?.let { if (language == AppLanguage.AR) it.nameAr else it.name } ?: "—"}",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }

                item {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        Button(onClick = { showHireIntoDept = true }) {
                            Icon(Icons.Outlined.PersonAdd, contentDescription = null)
                            Spacer(modifier = Modifier.padding(horizontal = 4.dp))
                            Text(strings.hireBtn)
                        }
                    }
                }

                items(specialists, key = { it.id }) { emp ->
                    SpecialistCompactRow(
                        employee = emp,
                        language = language,
                        strings = strings,
                        onClick = { onOpenEmployee(emp.id) },
                        onDmClick = { onOpenDm(emp.id) }
                    )
                }

                item { Spacer(modifier = Modifier.height(16.dp)) }
            }

            if (showEditDept) {
                DepartmentEditorDialog(
                    strings = strings,
                    department = department,
                    specialistsInDept = specialists,
                    onDismiss = { showEditDept = false },
                    onSave = onSaveDepartment
                )
            }

            if (showHireIntoDept) {
                EmployeeEditorDialog(
                    strings = strings,
                    existing = null,
                    initialDepartmentId = department.id,
                    departments = data.departments,
                    allEmployees = data.employees,
                    providers = data.llmProviders,
                    onDismiss = { showHireIntoDept = false },
                    onSave = onSaveEmployee
                )
            }
        }
    }
}
