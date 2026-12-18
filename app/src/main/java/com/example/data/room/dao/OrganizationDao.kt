package com.example.data.room.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Upsert
import com.example.data.room.entity.DepartmentEntity
import com.example.data.room.entity.EmployeeEntity
import com.example.data.room.entity.EmployeeMemoryEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface OrganizationDao {
    @Query("SELECT * FROM departments ORDER BY name ASC")
    fun observeDepartments(): Flow<List<DepartmentEntity>>

    @Query("SELECT * FROM departments WHERE id = :id")
    suspend fun getDepartment(id: String): DepartmentEntity?

    @Query("SELECT COUNT(*) FROM departments")
    suspend fun countDepartments(): Int

    @Upsert
    suspend fun upsertDepartments(departments: List<DepartmentEntity>)

    @Query("DELETE FROM departments WHERE id = :departmentId")
    suspend fun deleteDepartment(departmentId: String)

    @Query("SELECT * FROM employees ORDER BY name ASC")
    fun observeEmployees(): Flow<List<EmployeeEntity>>

    @Query("SELECT * FROM employees WHERE id = :id")
    suspend fun getEmployee(id: String): EmployeeEntity?

    @Query("SELECT * FROM employees WHERE id = :id")
    fun observeEmployee(id: String): Flow<EmployeeEntity?>

    @Query("SELECT * FROM employees WHERE departmentId = :departmentId ORDER BY name ASC")
    fun observeEmployeesForDepartment(departmentId: String): Flow<List<EmployeeEntity>>

    @Query("SELECT * FROM employees WHERE departmentId = :departmentId")
    suspend fun getEmployeesForDepartment(departmentId: String): List<EmployeeEntity>

    @Query("SELECT COUNT(*) FROM employees")
    suspend fun countEmployees(): Int

    @Query(
        """
        UPDATE employees
        SET providerId = :providerId,
            modelId = :modelId,
            fallbackProviderId = :fallbackProviderId,
            fallbackModelId = :fallbackModelId,
            temperature = :temperature
        WHERE id = :employeeId
        """
    )
    suspend fun updateEmployeeModelConfig(
        employeeId: String,
        providerId: String?,
        modelId: String?,
        fallbackProviderId: String?,
        fallbackModelId: String?,
        temperature: Double
    )

    @Query("UPDATE employees SET status = :status WHERE id = :employeeId")
    suspend fun updateEmployeeStatus(employeeId: String, status: com.example.domain.models.EmployeeStatus)

    @Query("UPDATE employees SET departmentId = :departmentId, managerId = :managerId WHERE id = :employeeId")
    suspend fun moveEmployee(employeeId: String, departmentId: String, managerId: String?)

    @Query("UPDATE employees SET departmentId = :targetDepartmentId WHERE departmentId = :sourceDepartmentId")
    suspend fun reassignDepartmentEmployees(sourceDepartmentId: String, targetDepartmentId: String)

    @Query("UPDATE departments SET headEmployeeId = :headEmployeeId WHERE id = :departmentId")
    suspend fun updateDepartmentHead(departmentId: String, headEmployeeId: String?)

    @Query("UPDATE departments SET headEmployeeId = NULL WHERE headEmployeeId = :employeeId")
    suspend fun clearHeadIfEmployee(employeeId: String)

    @Upsert
    suspend fun upsertEmployees(employees: List<EmployeeEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMemory(memory: EmployeeMemoryEntity): Long

    @Query("SELECT * FROM employee_memories WHERE employeeId = :employeeId ORDER BY createdAt DESC LIMIT :limit")
    suspend fun getRecentMemories(employeeId: String, limit: Int = 5): List<EmployeeMemoryEntity>

    @Query("SELECT * FROM employee_memories WHERE employeeId = :employeeId ORDER BY createdAt DESC LIMIT 50")
    fun observeEmployeeMemories(employeeId: String): Flow<List<EmployeeMemoryEntity>>

    @Query(
        """
        SELECT em.* FROM employee_memories em
        JOIN employee_memories_fts fts ON em.id = fts.rowid
        WHERE em.employeeId = :employeeId AND employee_memories_fts MATCH :query
        LIMIT :limit
        """
    )
    suspend fun searchEmployeeMemory(
        employeeId: String,
        query: String,
        limit: Int = 5
    ): List<EmployeeMemoryEntity>
    @Query("SELECT * FROM departments ORDER BY name ASC")
    suspend fun getAllDepartments(): List<DepartmentEntity>

    @Query("SELECT * FROM employees ORDER BY name ASC")
    suspend fun getAllEmployees(): List<EmployeeEntity>

    @Query("SELECT * FROM employee_memories ORDER BY id ASC")
    suspend fun getAllMemories(): List<EmployeeMemoryEntity>
}
