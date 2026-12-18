package com.example.data.room.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Upsert
import com.example.data.room.entity.MeetingEntity
import com.example.data.room.entity.MessageEntity
import com.example.data.room.entity.ReviewEntity
import com.example.data.room.entity.VoteEntity
import com.example.domain.models.MessageScope
import kotlinx.coroutines.flow.Flow

@Dao
interface CollaborationDao {
    @Query(
        """
        SELECT * FROM messages
        WHERE scope = :scope AND scopeId = :scopeId
        ORDER BY createdAt ASC
        """
    )
    fun observeMessages(scope: MessageScope, scopeId: String): Flow<List<MessageEntity>>

    @Query(
        """
        SELECT * FROM messages
        WHERE scope = :scope AND scopeId = :scopeId
        ORDER BY createdAt ASC
        """
    )
    suspend fun getMessages(scope: MessageScope, scopeId: String): List<MessageEntity>

    @Query(
        """
        SELECT * FROM messages
        WHERE scope = :scope
        ORDER BY createdAt DESC
        LIMIT :limit
        """
    )
    fun observeAllMessagesByScope(scope: MessageScope, limit: Int = 150): Flow<List<MessageEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMessage(message: MessageEntity)

    @Query("DELETE FROM messages WHERE scope = :scope AND scopeId = :scopeId")
    suspend fun clearMessages(scope: MessageScope, scopeId: String)

    @Query("SELECT * FROM meetings ORDER BY createdAt DESC")
    fun observeAllMeetings(): Flow<List<MeetingEntity>>

    @Query("SELECT * FROM meetings WHERE projectId = :projectId ORDER BY createdAt DESC")
    fun observeMeetings(projectId: String): Flow<List<MeetingEntity>>

    @Query("SELECT * FROM meetings WHERE id = :meetingId")
    fun observeMeeting(meetingId: String): Flow<MeetingEntity?>

    @Query("SELECT * FROM meetings WHERE id = :meetingId")
    suspend fun getMeeting(meetingId: String): MeetingEntity?

    @Upsert
    suspend fun upsertMeeting(meeting: MeetingEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertVote(vote: VoteEntity)

    @Query("SELECT * FROM votes WHERE meetingId = :meetingId ORDER BY round ASC")
    fun observeVotes(meetingId: String): Flow<List<VoteEntity>>

    @Query("SELECT * FROM votes WHERE meetingId = :meetingId ORDER BY round ASC")
    suspend fun getVotesForMeeting(meetingId: String): List<VoteEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertReview(review: ReviewEntity)

    @Query("SELECT * FROM reviews WHERE taskId = :taskId ORDER BY createdAt DESC")
    fun observeReviews(taskId: String): Flow<List<ReviewEntity>>

    @Query("SELECT * FROM reviews WHERE taskId = :taskId ORDER BY createdAt DESC")
    suspend fun getReviewsForTask(taskId: String): List<ReviewEntity>

    @Query(
        """
        SELECT r.* FROM reviews r
        INNER JOIN tasks t ON r.taskId = t.id
        WHERE t.projectId = :projectId
        ORDER BY r.createdAt DESC
        """
    )
    fun observeReviewsForProject(projectId: String): Flow<List<ReviewEntity>>

    @Query(
        """
        SELECT r.* FROM reviews r
        INNER JOIN tasks t ON r.taskId = t.id
        WHERE t.projectId = :projectId
        ORDER BY r.createdAt DESC
        """
    )
    suspend fun getReviewsForProject(projectId: String): List<ReviewEntity>
    @Query("SELECT * FROM messages ORDER BY createdAt ASC")
    suspend fun getAllMessages(): List<MessageEntity>

    @Query("SELECT * FROM meetings ORDER BY createdAt DESC")
    suspend fun getAllMeetings(): List<MeetingEntity>

    @Query("SELECT * FROM votes ORDER BY round ASC")
    suspend fun getAllVotes(): List<VoteEntity>

    @Query("SELECT * FROM reviews ORDER BY createdAt DESC")
    suspend fun getAllReviews(): List<ReviewEntity>

    @Query("SELECT * FROM reviews ORDER BY createdAt DESC")
    fun observeAllReviews(): Flow<List<ReviewEntity>>
}
