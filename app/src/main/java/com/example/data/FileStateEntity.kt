package com.example.data

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "file_states",
    indices = [Index(value = ["repoId", "path"], unique = true)]
)
data class FileStateEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val repoId: Int,
    val path: String, // Relative path, e.g., "src/main/java/Main.kt"
    val remoteSha: String, // Remote SHA of the file from GitHub
    val localContentHash: String, // Local SHA1/MD5 or representation of content
    val lastKnownSize: Long = 0
)
