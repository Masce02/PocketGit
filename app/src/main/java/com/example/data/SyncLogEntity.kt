package com.example.data

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "sync_logs")
data class SyncLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val repoId: Int,
    val timestamp: Long = System.currentTimeMillis(),
    val direction: String, // PULL, PUSH
    val status: String, // SUCCESS, ERROR
    val message: String
)
