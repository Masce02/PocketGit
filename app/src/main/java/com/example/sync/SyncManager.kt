package com.example.sync

import android.content.Context
import android.util.Base64
import android.util.Log
import com.example.data.*
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import java.io.IOException

object SyncManager {
    private const val TAG = "SyncManager"

    private val moshi: Moshi = Moshi.Builder()
        .addLast(KotlinJsonAdapterFactory())
        .build()

    private val okHttpClient: OkHttpClient = OkHttpClient.Builder()
        .addInterceptor(HttpLoggingInterceptor().apply {
            level = HttpLoggingInterceptor.Level.BODY
            redactHeader("Authorization")
        })
        .build()

    private val apiService: GitHubApiService = Retrofit.Builder()
        .baseUrl("https://api.github.com/")
        .addConverterFactory(MoshiConverterFactory.create(moshi))
        .client(okHttpClient)
        .build()
        .create(GitHubApiService::class.java)

    private fun getAuthTokenHeader(token: String): String {
        return if (token.startsWith("token ") || token.startsWith("Bearer ")) token else "Bearer $token"
    }

    private fun sanitizeErrorMessage(rawMsg: String): String {
        return if (rawMsg.contains("resource not accessible", ignoreCase = true)) {
            "Failed to fetch: Resource not accessible by PAT. Per repository privati, assicurati che:\n1. Se usi un Fine-grained PAT: le 'Repository permissions' per 'Contents' siano impostate su 'Read and write' E la repo privata sia selezionata tra quelle accessibili.\n2. Se usi un Classic PAT: lo scope 'repo' sia interamente spuntato."
        } else {
            rawMsg
        }
    }

    /**
     * Pulls the latest changes from Git repository and merges/overwrites them locally.
     */
    suspend fun pullRepository(context: Context, repoId: Int): SyncResult = withContext(Dispatchers.IO) {
        val dao = AppDatabase.getDatabase(context).gitRepositoryDao()
        val repo = dao.getRepositoryById(repoId) ?: return@withContext SyncResult.Error("Repository not found in database")

        // Update state to SYNCING
        dao.updateRepository(repo.copy(lastSyncStatus = "SYNCING", lastSyncMessage = "Fetching remote branch..."))

        try {
            val token = getAuthTokenHeader(repo.personalAccessToken)
            
            // 1. Get latest commit from branch
            val commitResponse = apiService.getBranchLatestCommit(
                token = token,
                owner = repo.owner,
                repo = repo.repoName,
                branch = repo.branch
            )

            if (!commitResponse.isSuccessful) {
                val errMsg = "Failed to fetch branch: ${commitResponse.errorBody()?.string() ?: commitResponse.message()}"
                updateRepoStatusWithError(dao, repo, errMsg, "PULL")
                return@withContext SyncResult.Error(errMsg)
            }

            val commitInfo = commitResponse.body() ?: return@withContext SyncResult.Error("Empty commit response from GitHub")
            val remoteCommitSha = commitInfo.sha
            val treeSha = commitInfo.commit.tree.sha

            // 2. Fetch remote tree recursively
            val treeResponse = apiService.getRecursiveTree(
                token = token,
                owner = repo.owner,
                repo = repo.repoName,
                treeSha = treeSha,
                recursive = "1"
            )

            if (!treeResponse.isSuccessful) {
                val errMsg = "Failed to fetch file tree: ${treeResponse.errorBody()?.string() ?: treeResponse.message()}"
                updateRepoStatusWithError(dao, repo, errMsg, "PULL")
                return@withContext SyncResult.Error(errMsg)
            }

            val treeData = treeResponse.body() ?: return@withContext SyncResult.Error("Empty tree response from GitHub")
            val remoteFiles = treeData.tree.filter { it.type == "blob" } // We only sync files (blobs), not folders directly

            val existingStates = dao.getFileStatesForRepository(repoId).associateBy { it.path }
            val remotePaths = remoteFiles.map { it.path }.toSet()

            var filesDownloaded = 0
            var filesSkipped = 0

            // 3. Download/Update changed or new files
            for (remoteFile in remoteFiles) {
                val relativePath = remoteFile.path
                val remoteSha = remoteFile.sha
                val existingState = existingStates[relativePath]

                // If file already exists locally with matching remote sha, skip downloading
                val existsLocally = GitFileUtils.fileExists(context, repo.localPathOrUri, relativePath)
                if (existsLocally && existingState != null && existingState.remoteSha == remoteSha) {
                    filesSkipped++
                    continue
                }

                // Download Blobs
                val blobResponse = apiService.getBlob(
                    token = token,
                    owner = repo.owner,
                    repo = repo.repoName,
                    sha = remoteSha
                )

                if (!blobResponse.isSuccessful) {
                    Log.e(TAG, "Failed to download blob for $relativePath: ${blobResponse.message()}")
                    continue
                }

                val blobData = blobResponse.body() ?: continue
                val decodedBytes = try {
                    Base64.decode(blobData.content.replace("\n", "").replace("\r", ""), Base64.DEFAULT)
                } catch (e: Exception) {
                    Log.e(TAG, "Base64 decode failed for $relativePath: ${e.message}")
                    continue
                }

                // Write file to local directory
                val writeSuccess = GitFileUtils.writeBytes(context, repo.localPathOrUri, relativePath, decodedBytes)
                if (!writeSuccess) {
                    Log.e(TAG, "Failed to write local file for $relativePath")
                    continue
                }

                val contentHash = GitFileUtils.calculateHash(decodedBytes)
                val newState = FileStateEntity(
                    repoId = repoId,
                    path = relativePath,
                    remoteSha = remoteSha,
                    localContentHash = contentHash,
                    lastKnownSize = remoteFile.size ?: decodedBytes.size.toLong()
                )
                dao.insertFileState(newState)
                filesDownloaded++
            }

            // 4. Clean up files deleted on remote
            var filesDeleted = 0
            for ((path, state) in existingStates) {
                if (!remotePaths.contains(path)) {
                    // Deleted on remote, delete locally
                    GitFileUtils.deleteFile(context, repo.localPathOrUri, path)
                    dao.deleteFileStateByPath(repoId, path)
                    filesDeleted++
                }
            }

            val summaryMessage = "Pulled successfully. Info: $filesDownloaded downloaded, $filesSkipped skipped, $filesDeleted deleted remote files cleaned up."
            
            // Save success log and update Repository model in Room
            dao.insertSyncLog(
                SyncLogEntity(
                    repoId = repoId,
                    direction = "PULL",
                    status = "SUCCESS",
                    message = summaryMessage
                )
            )

            dao.updateRepository(
                repo.copy(
                    lastSyncStatus = "SUCCESS",
                    lastSyncMessage = summaryMessage,
                    lastSyncCommitSha = remoteCommitSha,
                    lastSyncTime = System.currentTimeMillis()
                )
            )

            SyncResult.Success(summaryMessage)

        } catch (e: Exception) {
            val errMsg = "Exception during pull: ${e.localizedMessage ?: "Unknown error"}"
            updateRepoStatusWithError(dao, repo, errMsg, "PULL")
            SyncResult.Error(errMsg)
        }
    }

    /**
     * Scans local filesystem vs DB records to identify Added, Modified, and Deleted files.
     */
    suspend fun getLocalChanges(context: Context, repoId: Int): LocalChanges = withContext(Dispatchers.IO) {
        val dao = AppDatabase.getDatabase(context).gitRepositoryDao()
        val repo = dao.getRepositoryById(repoId) ?: return@withContext LocalChanges()

        val dbStates = dao.getFileStatesForRepository(repoId).associateBy { it.path }
        val localFiles = GitFileUtils.listAllFiles(context, repo.localPathOrUri)

        val localPaths = localFiles.map { it.relativePath }.toSet()

        val added = mutableListOf<String>()
        val modified = mutableListOf<String>()
        val deleted = mutableListOf<String>()

        // Check for added/modified
        for (localFile in localFiles) {
            val path = localFile.relativePath
            val state = dbStates[path]

            if (state == null) {
                added.add(path)
            } else {
                // Read local bytes to check if modified
                val bytes = GitFileUtils.readBytes(context, repo.localPathOrUri, path) ?: byteArrayOf()
                val currentHash = GitFileUtils.calculateHash(bytes)
                if (currentHash != state.localContentHash) {
                    modified.add(path)
                }
            }
        }

        // Check for deleted
        for (path in dbStates.keys) {
            if (!localPaths.contains(path)) {
                deleted.add(path)
            }
        }

        LocalChanges(added, modified, deleted)
    }

    /**
     * Commits and pushes any local modifications, creations, or deletions back to the remote GitHub repository.
     */
    suspend fun pushRepository(
        context: Context, 
        repoId: Int, 
        commitMessage: String
    ): SyncResult = withContext(Dispatchers.IO) {
        val dao = AppDatabase.getDatabase(context).gitRepositoryDao()
        val repo = dao.getRepositoryById(repoId) ?: return@withContext SyncResult.Error("Repository not found in database")

        val message = commitMessage.ifBlank { "Auto-sync update from Android" }

        // Set state to SYNCING
        dao.updateRepository(repo.copy(lastSyncStatus = "SYNCING", lastSyncMessage = "Scanning local workspace and pushing..."))

        try {
            val token = getAuthTokenHeader(repo.personalAccessToken)
            val changes = getLocalChanges(context, repoId)

            if (changes.isEmpty()) {
                val infoMsg = "Nothing to push. Local workspace matches remote repository."
                dao.updateRepository(
                    repo.copy(
                        lastSyncStatus = "SUCCESS",
                        lastSyncMessage = infoMsg,
                        lastSyncTime = System.currentTimeMillis()
                    )
                )
                return@withContext SyncResult.Success(infoMsg)
            }

            // Fetch remote tree to map latest remote file SHAs as a safety fallback
            val remoteShaMap = mutableMapOf<String, String>()
            try {
                val commitResponse = apiService.getBranchLatestCommit(
                    token = token,
                    owner = repo.owner,
                    repo = repo.repoName,
                    branch = repo.branch
                )
                if (commitResponse.isSuccessful) {
                    val commitInfo = commitResponse.body()
                    if (commitInfo != null) {
                        val treeSha = commitInfo.commit.tree.sha
                        val treeResponse = apiService.getRecursiveTree(
                            token = token,
                            owner = repo.owner,
                            repo = repo.repoName,
                            treeSha = treeSha,
                            recursive = "1"
                        )
                        if (treeResponse.isSuccessful) {
                            treeResponse.body()?.tree?.filter { it.type == "blob" }?.forEach {
                                remoteShaMap[it.path] = it.sha
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed to pre-fetch remote tree: ${e.message}")
            }

            var pushedCount = 0
            var deletedCount = 0

            // 1. Process files that were created or modified locally
            val dbStates = dao.getFileStatesForRepository(repoId).associateBy { it.path }

            for (path in (changes.added + changes.modified)) {
                val bytes = GitFileUtils.readBytes(context, repo.localPathOrUri, path)
                if (bytes == null) {
                    Log.e(TAG, "Could not open local file for reading: $path")
                    continue
                }

                val base64Content = Base64.encodeToString(bytes, Base64.NO_WRAP)
                val existingRefSha = dbStates[path]?.remoteSha ?: remoteShaMap[path]

                val request = CreateUpdateFileRequest(
                    message = message,
                    content = base64Content,
                    sha = existingRefSha,
                    branch = repo.branch
                )

                val response = apiService.createOrUpdateFile(
                    token = token,
                    owner = repo.owner,
                    repo = repo.repoName,
                    path = path,
                    request = request
                )

                if (response.isSuccessful) {
                    val body = response.body()
                    if (body != null) {
                        val localHash = GitFileUtils.calculateHash(bytes)
                        val updatedState = FileStateEntity(
                            repoId = repoId,
                            path = path,
                            remoteSha = body.content?.sha ?: "",
                            localContentHash = localHash,
                            lastKnownSize = body.content?.size ?: 0L
                        )
                        dao.insertFileState(updatedState)
                        pushedCount++
                    }
                } else {
                    val err = "Failed to push file $path: ${response.errorBody()?.string() ?: response.message()}"
                    Log.e(TAG, err)
                    throw IOException(err)
                }
            }

            // 2. Process files that were deleted locally
            for (path in changes.deleted) {
                val existingRefSha = dbStates[path]?.remoteSha ?: remoteShaMap[path] ?: continue

                val request = DeleteFileRequest(
                    message = message,
                    sha = existingRefSha,
                    branch = repo.branch
                )

                val response = apiService.deleteFile(
                    token = token,
                    owner = repo.owner,
                    repo = repo.repoName,
                    path = path,
                    request = request
                )

                if (response.isSuccessful) {
                    dao.deleteFileStateByPath(repoId, path)
                    deletedCount++
                } else {
                    val err = "Failed to delete remote file $path: ${response.errorBody()?.string() ?: response.message()}"
                    Log.e(TAG, err)
                    throw IOException(err)
                }
            }

            // 3. Since we pushed commits, fetch latest remote commit SHA and sync
            val commitResponse = apiService.getBranchLatestCommit(
                token = token,
                owner = repo.owner,
                repo = repo.repoName,
                branch = repo.branch
            )
            val nextSha = if (commitResponse.isSuccessful) commitResponse.body()?.sha else repo.lastSyncCommitSha

            val summary = "Pushed successfully. Info: $pushedCount files added/updated, $deletedCount files deleted."
            
            dao.insertSyncLog(
                SyncLogEntity(
                    repoId = repoId,
                    direction = "PUSH",
                    status = "SUCCESS",
                    message = summary
                )
            )

            dao.updateRepository(
                repo.copy(
                    lastSyncStatus = "SUCCESS",
                    lastSyncMessage = summary,
                    lastSyncCommitSha = nextSha ?: repo.lastSyncCommitSha,
                    lastSyncTime = System.currentTimeMillis()
                )
            )

            SyncResult.Success(summary)

        } catch (e: Exception) {
            val errMsg = "Exception during push: ${e.localizedMessage ?: "Unknown error"}"
            updateRepoStatusWithError(dao, repo, errMsg, "PUSH")
            SyncResult.Error(errMsg)
        }
    }

    private suspend fun updateRepoStatusWithError(dao: GitRepositoryDao, repo: RepositoryEntity, errorMsg: String, direction: String) {
        val cleanMsg = sanitizeErrorMessage(errorMsg)
        dao.insertSyncLog(
            SyncLogEntity(
                repoId = repo.id,
                direction = direction,
                status = "ERROR",
                message = cleanMsg
            )
        )
        dao.updateRepository(
            repo.copy(
                lastSyncStatus = "ERROR",
                lastSyncMessage = cleanMsg,
                lastSyncTime = System.currentTimeMillis()
            )
        )
    }

    suspend fun discardLocalChanges(
        context: Context,
        repoId: Int,
        changes: LocalChanges
    ): SyncResult = withContext(Dispatchers.IO) {
        val dao = AppDatabase.getDatabase(context).gitRepositoryDao()
        val repo = dao.getRepositoryById(repoId) ?: return@withContext SyncResult.Error("Repository not found")
        val token = getAuthTokenHeader(repo.personalAccessToken)

        var restoredCount = 0
        var deletedCount = 0
        var failedCount = 0

        // 1. Delete added files (newly created files)
        for (path in changes.added) {
            val deleted = GitFileUtils.deleteFile(context, repo.localPathOrUri, path)
            if (deleted) deletedCount++ else failedCount++
        }

        // 2. Restore modified and deleted files to their remote state cached in database
        val filesToRestore = changes.modified + changes.deleted
        for (relativePath in filesToRestore) {
            val state = dao.getFileStateByPath(repoId, relativePath)
            if (state == null) {
                failedCount++
                continue
            }

            try {
                // Download original blob using remote SHA
                val blobResponse = apiService.getBlob(
                    token = token,
                    owner = repo.owner,
                    repo = repo.repoName,
                    sha = state.remoteSha
                )

                if (blobResponse.isSuccessful) {
                    val blobData = blobResponse.body()
                    if (blobData != null) {
                        val decodedBytes = Base64.decode(
                            blobData.content.replace("\n", "").replace("\r", ""),
                            Base64.DEFAULT
                        )

                        // Write original remote content back
                        val writeSuccess = GitFileUtils.writeBytes(context, repo.localPathOrUri, relativePath, decodedBytes)
                        if (writeSuccess) {
                            // Reset local content hash to match the original remote
                            val updatedHash = GitFileUtils.calculateHash(decodedBytes)
                            dao.insertFileState(state.copy(localContentHash = updatedHash))
                            restoredCount++
                        } else {
                            failedCount++
                        }
                    } else {
                        failedCount++
                    }
                } else {
                    failedCount++
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed discarding changes for $relativePath: ${e.message}")
                failedCount++
            }
        }

        if (failedCount > 0) {
            SyncResult.Error("Discard completed with minor issues: restored $restoredCount files, deleted $deletedCount files, failed on $failedCount.")
        } else {
            SyncResult.Success("Discarded local changes: restored $restoredCount files and removed $deletedCount added files.")
        }
    }
}

sealed class SyncResult {
    data class Success(val message: String) : SyncResult()
    data class Error(val message: String) : SyncResult()
}

data class LocalChanges(
    val added: List<String> = emptyList(),
    val modified: List<String> = emptyList(),
    val deleted: List<String> = emptyList()
) {
    fun isEmpty() = added.isEmpty() && modified.isEmpty() && deleted.isEmpty()
}
