package com.example.data.room.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Upsert
import com.example.data.room.entity.ApprovalEntity
import com.example.data.room.entity.ChangeRequestEntity
import com.example.data.room.entity.ProjectEntity
import com.example.data.room.entity.TaskDependencyEntity
import com.example.data.room.entity.TaskEntity
import com.example.domain.models.ProjectStatus
import kotlinx.coroutines.flow.Flow

@Dao
interface ProjectDao {
    @Query("SELECT * FROM projects ORDER BY createdAt DESC")
    fun observeProjects(): Flow<List<ProjectEntity>>

    @Query("SELECT * FROM projects WHERE id = :projectId")
    suspend fun getProject(projectId: String): ProjectEntity?

    @Upsert
    suspend fun upsertProject(project: ProjectEntity)

    @Query("SELECT * FROM tasks WHERE projectId = :projectId ORDER BY createdAt ASC")
    fun observeTasks(projectId: String): Flow<List<TaskEntity>>

    @Query("SELECT * FROM tasks WHERE projectId = :projectId ORDER BY createdAt ASC")
    suspend fun getTasksForProject(projectId: String): List<TaskEntity>

    @Query("SELECT * FROM tasks WHERE id = :taskId")
    suspend fun getTask(taskId: String): TaskEntity?

    @Upsert
    suspend fun upsertTask(task: TaskEntity)

    @Upsert
    suspend fun upsertTasks(tasks: List<TaskEntity>)

    @Query("DELETE FROM tasks WHERE projectId = :projectId")
    suspend fun deleteTasksForProject(projectId: String)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertDependencies(dependencies: List<TaskDependencyEntity>)

    @Query("SELECT * FROM task_dependencies WHERE taskId = :taskId")
    suspend fun getDependenciesForTask(taskId: String): List<TaskDependencyEntity>

    @Query(
        """
        SELECT td.* FROM task_dependencies td
        INNER JOIN tasks t ON td.taskId = t.id
        WHERE t.projectId = :projectId
        """
    )
    fun observeDependenciesForProject(projectId: String): Flow<List<TaskDependencyEntity>>

    @Query(
        """
        SELECT td.* FROM task_dependencies td
        INNER JOIN tasks t ON td.taskId = t.id
        WHERE t.projectId = :projectId
        """
    )
    suspend fun getDependenciesForProject(projectId: String): List<TaskDependencyEntity>

    @Query("DELETE FROM task_dependencies WHERE taskId IN (SELECT id FROM tasks WHERE projectId = :projectId)")
    suspend fun deleteDependenciesForProject(projectId: String)

    @Query("SELECT * FROM approvals WHERE projectId = :projectId ORDER BY requestedAt DESC")
    fun observeApprovals(projectId: String): Flow<List<ApprovalEntity>>

    @Query("SELECT * FROM approvals WHERE status = 'PENDING' ORDER BY requestedAt DESC")
    fun observeAllPendingApprovals(): Flow<List<ApprovalEntity>>

    @Query("SELECT * FROM approvals WHERE projectId = :projectId ORDER BY requestedAt DESC")
    suspend fun getApprovalsForProject(projectId: String): List<ApprovalEntity>

    @Upsert
    suspend fun upsertApproval(approval: ApprovalEntity)

    @Query("SELECT * FROM change_requests WHERE projectId = :projectId ORDER BY createdAt DESC")
    fun observeChangeRequests(projectId: String): Flow<List<ChangeRequestEntity>>

    @Query("SELECT * FROM change_requests WHERE id = :changeRequestId")
    suspend fun getChangeRequest(changeRequestId: String): ChangeRequestEntity?

    @Query("SELECT * FROM projects ORDER BY createdAt DESC")
    suspend fun getAllProjects(): List<ProjectEntity>

    @Query("SELECT * FROM projects WHERE status = :status ORDER BY createdAt DESC")
    suspend fun getProjectsByStatus(status: ProjectStatus): List<ProjectEntity>

    @Query("SELECT * FROM tasks ORDER BY createdAt ASC")
    suspend fun getAllTasks(): List<TaskEntity>

    @Query("SELECT * FROM tasks ORDER BY createdAt ASC")
    fun observeAllTasks(): Flow<List<TaskEntity>>

    @Query("SELECT * FROM task_dependencies")
    suspend fun getAllDependencies(): List<TaskDependencyEntity>

    @Query("SELECT * FROM approvals ORDER BY requestedAt DESC")
    suspend fun getAllApprovals(): List<ApprovalEntity>

    @Query("SELECT * FROM change_requests ORDER BY createdAt DESC")
    suspend fun getAllChangeRequests(): List<ChangeRequestEntity>

    @Upsert
    suspend fun upsertChangeRequest(changeRequest: ChangeRequestEntity)
}
