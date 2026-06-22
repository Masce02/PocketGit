package com.example.data

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Dao
interface GitRepositoryDao {
    // Repositories
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRepository(repo: RepositoryEntity): Long

    @Update
    suspend fun updateRepository(repo: RepositoryEntity)

    @Delete
    suspend fun deleteRepository(repo: RepositoryEntity)

    @Query("SELECT * FROM git_repositories WHERE id = :id LIMIT 1")
    suspend fun getRepositoryById(id: Int): RepositoryEntity?

    @Query("SELECT * FROM git_repositories ORDER BY id DESC")
    fun getAllRepositories(): Flow<List<RepositoryEntity>>

    // Sync Logs
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSyncLog(log: SyncLogEntity)

    @Query("SELECT * FROM sync_logs WHERE repoId = :repoId ORDER BY timestamp DESC LIMIT 100")
    fun getLogsForRepository(repoId: Int): Flow<List<SyncLogEntity>>

    @Query("DELETE FROM sync_logs WHERE repoId = :repoId")
    suspend fun clearLogsForRepository(repoId: Int)

    // File States
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertFileState(state: FileStateEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertFileStates(states: List<FileStateEntity>)

    @Query("SELECT * FROM file_states WHERE repoId = :repoId")
    suspend fun getFileStatesForRepository(repoId: Int): List<FileStateEntity>

    @Query("SELECT * FROM file_states WHERE repoId = :repoId")
    fun getFileStatesFlowForRepository(repoId: Int): Flow<List<FileStateEntity>>

    @Query("SELECT * FROM file_states WHERE repoId = :repoId AND path = :path LIMIT 1")
    suspend fun getFileStateByPath(repoId: Int, path: String): FileStateEntity?

    @Query("DELETE FROM file_states WHERE repoId = :repoId AND path = :path")
    suspend fun deleteFileStateByPath(repoId: Int, path: String)

    @Query("DELETE FROM file_states WHERE repoId = :repoId")
    suspend fun clearFileStatesForRepository(repoId: Int)
}
