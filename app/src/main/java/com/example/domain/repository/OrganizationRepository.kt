package com.example.domain.repository

import com.example.data.room.entity.DepartmentEntity
import com.example.data.room.entity.EmployeeEntity
import com.example.data.room.entity.EmployeeMemoryEntity
import com.example.domain.models.EmployeeStatus
import kotlinx.coroutines.flow.Flow

interface OrganizationRepository {
    fun observeDepartments(): Flow<List<DepartmentEntity>>
    fun observeEmployees(): Flow<List<EmployeeEntity>>
    fun observeEmployee(employeeId: String): Flow<EmployeeEntity?>
    fun observeEmployeeMemories(employeeId: String): Flow<List<EmployeeMemoryEntity>>
    fun observeCompanyHandbook(): Flow<String>

    suspend fun ensureSeeded()
    suspend fun getCompanyHandbook(): String
    suspend fun saveCompanyHandbook(content: String)
    suspend fun resetCompanyHandbook()

    suspend fun getEmployee(employeeId: String): EmployeeEntity?
    suspend fun saveEmployee(employee: EmployeeEntity, isNew: Boolean): Result<Unit>
    suspend fun setEmployeeStatus(employeeId: String, status: EmployeeStatus): Result<Unit>
    suspend fun moveEmployee(
        employeeId: String,
        targetDepartmentId: String,
        newManagerId: String?
    ): Result<Unit>

    suspend fun saveDepartment(department: DepartmentEntity): Result<Unit>
    suspend fun mergeDepartments(
        sourceDepartmentId: String,
        targetDepartmentId: String
    ): Result<Unit>

    suspend fun addEmployeeMemory(employeeId: String, kind: String, content: String)
    suspend fun getRelevantMemories(
        employeeId: String,
        query: String,
        limit: Int = 5
    ): List<EmployeeMemoryEntity>
}
