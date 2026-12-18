package com.example.data.repositories

import androidx.room.withTransaction
import com.example.data.room.AppDatabase
import com.example.data.room.dao.OrganizationDao
import com.example.data.room.dao.StorageDao
import com.example.data.room.entity.AuditLogEntity
import com.example.data.room.entity.DepartmentEntity
import com.example.data.room.entity.EmployeeEntity
import com.example.data.room.entity.EmployeeMemoryEntity
import com.example.data.room.entity.SettingEntity
import com.example.domain.models.EmployeeStatus
import com.example.domain.repository.OrganizationRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

class OrganizationRepositoryImpl(
    private val database: AppDatabase,
    private val organizationDao: OrganizationDao,
    private val storageDao: StorageDao
) : OrganizationRepository {

    private val seedMutex = Mutex()

    override fun observeDepartments(): Flow<List<DepartmentEntity>> =
        organizationDao.observeDepartments()

    override fun observeEmployees(): Flow<List<EmployeeEntity>> =
        organizationDao.observeEmployees()

    override fun observeEmployee(employeeId: String): Flow<EmployeeEntity?> =
        organizationDao.observeEmployee(employeeId)

    override fun observeEmployeeMemories(employeeId: String): Flow<List<EmployeeMemoryEntity>> =
        organizationDao.observeEmployeeMemories(employeeId)

    override fun observeCompanyHandbook(): Flow<String> =
        storageDao.observeSetting(KEY_COMPANY_HANDBOOK).map { stored ->
            stored?.takeIf { it.isNotBlank() } ?: CompanySeedData.defaultHandbook
        }

    override suspend fun ensureSeeded() {
        seedMutex.withLock {
            database.withTransaction {
                if (organizationDao.countDepartments() == 0) {
                    // Insert departments without headEmployeeId first so FK checks don't depend on ordering,
                    // wait: DepartmentEntity has no FK to EmployeeEntity, so direct insert is valid;
                    // EmployeeEntity has self-FK to managerId, so insert managers before reports or in topological order.
                    val depts = CompanySeedData.departments()
                    val emps = sortEmployeesTopologically(CompanySeedData.employees())
                    organizationDao.upsertDepartments(depts)
                    organizationDao.upsertEmployees(emps)
                    storageDao.insertAuditLog(
                        AuditLogEntity(
                            id = UUID.randomUUID().toString(),
                            actor = "system",
                            action = "COMPANY_SEEDED",
                            detail = "Seeded ${depts.size} departments and ${emps.size} specialists (8 ACTIVE, 11 DORMANT)",
                            createdAt = System.currentTimeMillis()
                        )
                    )
                }
                if (storageDao.getSetting(KEY_COMPANY_HANDBOOK).isNullOrBlank()) {
                    storageDao.putSetting(
                        SettingEntity(
                            key = KEY_COMPANY_HANDBOOK,
                            value = CompanySeedData.defaultHandbook
                        )
                    )
                }
            }
        }
    }

    override suspend fun getCompanyHandbook(): String {
        ensureSeeded()
        return storageDao.getSetting(KEY_COMPANY_HANDBOOK)?.takeIf { it.isNotBlank() }
            ?: CompanySeedData.defaultHandbook
    }

    override suspend fun saveCompanyHandbook(content: String) {
        val clean = content.trim()
        if (clean.isEmpty()) return
        storageDao.putSetting(SettingEntity(KEY_COMPANY_HANDBOOK, clean))
        storageDao.insertAuditLog(
            AuditLogEntity(
                id = UUID.randomUUID().toString(),
                actor = "chairman",
                action = "HANDBOOK_UPDATED",
                detail = "Updated Company Handbook (${clean.length} chars)",
                createdAt = System.currentTimeMillis()
            )
        )
    }

    override suspend fun resetCompanyHandbook() {
        storageDao.putSetting(SettingEntity(KEY_COMPANY_HANDBOOK, CompanySeedData.defaultHandbook))
        storageDao.insertAuditLog(
            AuditLogEntity(
                id = UUID.randomUUID().toString(),
                actor = "chairman",
                action = "HANDBOOK_RESET",
                detail = "Reset Company Handbook to default template",
                createdAt = System.currentTimeMillis()
            )
        )
    }

    override suspend fun getEmployee(employeeId: String): EmployeeEntity? {
        ensureSeeded()
        return organizationDao.getEmployee(employeeId)
    }

    override suspend fun saveEmployee(employee: EmployeeEntity, isNew: Boolean): Result<Unit> = runCatching {
        require(employee.name.isNotBlank()) { "Employee name is required" }
        require(employee.title.isNotBlank()) { "Employee title is required" }
        require(organizationDao.getDepartment(employee.departmentId) != null) {
            "Department '${employee.departmentId}' does not exist"
        }
        val safeManager = employee.managerId?.takeIf { it != employee.id && organizationDao.getEmployee(it) != null }
        val normalized = employee.copy(
            managerId = safeManager,
            temperature = employee.temperature.coerceIn(0.0, 2.0)
        )
        organizationDao.upsertEmployees(listOf(normalized))
        storageDao.insertAuditLog(
            AuditLogEntity(
                id = UUID.randomUUID().toString(),
                actor = "chairman",
                action = if (isNew) "EMPLOYEE_HIRED" else "EMPLOYEE_UPDATED",
                detail = "${normalized.name} (${normalized.title}) [${normalized.status}]",
                createdAt = System.currentTimeMillis()
            )
        )
    }

    override suspend fun setEmployeeStatus(employeeId: String, status: EmployeeStatus): Result<Unit> = runCatching {
        val emp = organizationDao.getEmployee(employeeId)
            ?: throw IllegalArgumentException("Employee not found")
        database.withTransaction {
            organizationDao.updateEmployeeStatus(employeeId, status)
            if (status == EmployeeStatus.FIRED) {
                organizationDao.clearHeadIfEmployee(employeeId)
            }
            storageDao.insertAuditLog(
                AuditLogEntity(
                    id = UUID.randomUUID().toString(),
                    actor = "chairman",
                    action = "EMPLOYEE_STATUS_${status.name}",
                    detail = "${emp.name} -> $status",
                    createdAt = System.currentTimeMillis()
                )
            )
        }
    }

    override suspend fun moveEmployee(
        employeeId: String,
        targetDepartmentId: String,
        newManagerId: String?
    ): Result<Unit> = runCatching {
        val emp = organizationDao.getEmployee(employeeId)
            ?: throw IllegalArgumentException("Employee not found")
        val targetDept = organizationDao.getDepartment(targetDepartmentId)
            ?: throw IllegalArgumentException("Target department not found")
        val safeManager = newManagerId?.takeIf { it != employeeId && organizationDao.getEmployee(it) != null }
            ?: targetDept.headEmployeeId?.takeIf { it != employeeId }

        database.withTransaction {
            organizationDao.clearHeadIfEmployee(employeeId)
            organizationDao.moveEmployee(employeeId, targetDepartmentId, safeManager)
            storageDao.insertAuditLog(
                AuditLogEntity(
                    id = UUID.randomUUID().toString(),
                    actor = "chairman",
                    action = "EMPLOYEE_MOVED",
                    detail = "${emp.name} -> ${targetDept.name}",
                    createdAt = System.currentTimeMillis()
                )
            )
        }
    }

    override suspend fun saveDepartment(department: DepartmentEntity): Result<Unit> = runCatching {
        require(department.name.isNotBlank()) { "Department name is required" }
        organizationDao.upsertDepartments(listOf(department))
        storageDao.insertAuditLog(
            AuditLogEntity(
                id = UUID.randomUUID().toString(),
                actor = "chairman",
                action = "DEPARTMENT_SAVED",
                detail = department.name,
                createdAt = System.currentTimeMillis()
            )
        )
    }

    override suspend fun mergeDepartments(
        sourceDepartmentId: String,
        targetDepartmentId: String
    ): Result<Unit> = runCatching {
        require(sourceDepartmentId != targetDepartmentId) { "Select two different departments to merge" }
        val source = organizationDao.getDepartment(sourceDepartmentId)
            ?: throw IllegalArgumentException("Source department not found")
        val target = organizationDao.getDepartment(targetDepartmentId)
            ?: throw IllegalArgumentException("Target department not found")

        database.withTransaction {
            organizationDao.reassignDepartmentEmployees(sourceDepartmentId, targetDepartmentId)
            if (target.headEmployeeId == null && source.headEmployeeId != null) {
                organizationDao.updateDepartmentHead(targetDepartmentId, source.headEmployeeId)
            }
            val mergedCharter = if (source.charter.isNotBlank() && !target.charter.contains(source.charter)) {
                "${target.charter}\nMerged (${source.name}): ${source.charter}"
            } else {
                target.charter
            }
            organizationDao.upsertDepartments(listOf(target.copy(charter = mergedCharter)))
            organizationDao.deleteDepartment(sourceDepartmentId)
            storageDao.insertAuditLog(
                AuditLogEntity(
                    id = UUID.randomUUID().toString(),
                    actor = "chairman",
                    action = "DEPARTMENTS_MERGED",
                    detail = "${source.name} -> ${target.name}",
                    createdAt = System.currentTimeMillis()
                )
            )
        }
    }

    override suspend fun addEmployeeMemory(employeeId: String, kind: String, content: String) {
        val clean = content.trim()
        if (clean.isEmpty()) return
        organizationDao.insertMemory(
            EmployeeMemoryEntity(
                employeeId = employeeId,
                kind = kind.ifBlank { "lesson" },
                content = clean,
                createdAt = System.currentTimeMillis()
            )
        )
    }

    override suspend fun getRelevantMemories(
        employeeId: String,
        query: String,
        limit: Int
    ): List<EmployeeMemoryEntity> {
        val ftsQuery = buildSafeFtsQuery(query)
        val matched = if (ftsQuery.isNotEmpty()) {
            runCatching { organizationDao.searchEmployeeMemory(employeeId, ftsQuery, limit) }
                .getOrDefault(emptyList())
        } else {
            emptyList()
        }
        return if (matched.isNotEmpty()) {
            matched
        } else {
            organizationDao.getRecentMemories(employeeId, limit)
        }
    }

    private fun buildSafeFtsQuery(raw: String): String {
        val tokens = raw.split(Regex("[^\\p{L}\\p{N}_]+"))
            .map { it.trim() }
            .filter { it.length >= 2 }
            .distinct()
            .take(6)
        return tokens.joinToString(" OR ") { "$it*" }
    }

    private fun sortEmployeesTopologically(employees: List<EmployeeEntity>): List<EmployeeEntity> {
        val byId = employees.associateBy { it.id }
        val result = mutableListOf<EmployeeEntity>()
        val visited = mutableSetOf<String>()

        fun visit(emp: EmployeeEntity) {
            if (!visited.add(emp.id)) return
            emp.managerId?.let { mgrId -> byId[mgrId]?.let { visit(it) } }
            result.add(emp)
        }
        employees.forEach { visit(it) }
        return result
    }

    companion object {
        const val KEY_COMPANY_HANDBOOK = "company_handbook"
    }
}
