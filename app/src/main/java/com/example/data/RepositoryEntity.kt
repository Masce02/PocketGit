package com.example.data

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "git_repositories")
data class RepositoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val owner: String,
    val repoName: String,
    val branch: String,
    val personalAccessToken: String,
    val useSaf: Boolean = true,
    val localPathOrUri: String,
    val lastSyncCommitSha: String? = null,
    val lastSyncTime: Long = 0L,
    val isAutoSyncEnabled: Boolean = false,
    val lastSyncStatus: String = "IDLE", // IDLE, SUCCESS, ERROR, SYNCING
    val lastSyncMessage: String? = null
)
