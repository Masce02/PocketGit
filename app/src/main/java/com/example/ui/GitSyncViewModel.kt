package com.example.ui

import android.content.Context
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.*
import com.example.sync.GitFileUtils
import com.example.sync.LocalChanges
import com.example.sync.SyncManager
import com.example.sync.SyncResult
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

class GitSyncViewModel(private val context: Context) : ViewModel() {
    private val dao = AppDatabase.getDatabase(context).gitRepositoryDao()

    val repositories: StateFlow<List<RepositoryEntity>> = dao.getAllRepositories()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _currentRepository = MutableStateFlow<RepositoryEntity?>(null)
    val currentRepository: StateFlow<RepositoryEntity?> = _currentRepository.asStateFlow()

    private val _syncLogs = MutableStateFlow<List<SyncLogEntity>>(emptyList())
    val syncLogs: StateFlow<List<SyncLogEntity>> = _syncLogs.asStateFlow()

    private val _localChanges = MutableStateFlow<LocalChanges>(LocalChanges())
    val localChanges: StateFlow<LocalChanges> = _localChanges.asStateFlow()

    private val _localFiles = MutableStateFlow<List<GitFileUtils.LocalFileInfo>>(emptyList())
    val localFiles: StateFlow<List<GitFileUtils.LocalFileInfo>> = _localFiles.asStateFlow()

    private val _isSyncing = MutableStateFlow(false)
    val isSyncing: StateFlow<Boolean> = _isSyncing.asStateFlow()

    // File Editor State
    private val _editingFile = MutableStateFlow<OpenFileInfo?>(null)
    val editingFile: StateFlow<OpenFileInfo?> = _editingFile.asStateFlow()

    private var logsJob: Job? = null

    private val _lastPushResult = MutableStateFlow<SyncResult?>(null)
    val lastPushResult: StateFlow<SyncResult?> = _lastPushResult.asStateFlow()

    fun clearLastPushResult() {
        _lastPushResult.value = null
    }

    init {
        // Automatic sync loop removed for simplicity
    }

    fun selectRepository(repo: RepositoryEntity?) {
        _currentRepository.value = repo
        logsJob?.cancel()

        if (repo != null) {
            // Observe logs for this repo
            logsJob = viewModelScope.launch {
                dao.getLogsForRepository(repo.id).collect {
                    _syncLogs.value = it
                }
            }
            refreshLocalWorkspace()
        } else {
            _syncLogs.value = emptyList()
            _localFiles.value = emptyList()
            _localChanges.value = LocalChanges()
        }
    }

    fun refreshLocalWorkspace() {
        val repo = currentRepository.value ?: return
        viewModelScope.launch {
            // Find files locally
            val files = withContext(Dispatchers.IO) {
                GitFileUtils.listAllFiles(context, repo.localPathOrUri)
            }
            _localFiles.value = files

            // Scan differences
            val changes = SyncManager.getLocalChanges(context, repo.id)
            _localChanges.value = changes
        }
    }

    fun deleteRepository(repo: RepositoryEntity) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                dao.clearFileStatesForRepository(repo.id)
                dao.clearLogsForRepository(repo.id)
                dao.deleteRepository(repo)
            }
            if (currentRepository.value?.id == repo.id) {
                selectRepository(null)
            }
        }
    }

    fun addRepository(
        owner: String,
        repoName: String,
        branch: String,
        token: String,
        localPathOrUri: String,
        useSaf: Boolean
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val entity = RepositoryEntity(
                owner = owner.trim(),
                repoName = repoName.trim(),
                branch = branch.trim().ifEmpty { "main" },
                personalAccessToken = token.trim(),
                useSaf = useSaf,
                localPathOrUri = localPathOrUri,
                lastSyncStatus = "IDLE",
                lastSyncMessage = "New repository configured"
            )
            val newId = dao.insertRepository(entity)
            val insertedRepo = dao.getRepositoryById(newId.toInt())
            withContext(Dispatchers.Main) {
                if (insertedRepo != null) {
                    selectRepository(insertedRepo)
                }
            }
        }
    }

    fun toggleAutoSync(repo: RepositoryEntity, enabled: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            val updated = repo.copy(isAutoSyncEnabled = enabled)
            dao.updateRepository(updated)
            if (currentRepository.value?.id == repo.id) {
                _currentRepository.value = updated
            }
        }
    }

    fun triggerPull() {
        val repo = currentRepository.value ?: return
        if (_isSyncing.value) return

        viewModelScope.launch {
            _isSyncing.value = true
            val result = SyncManager.pullRepository(context, repo.id)
            _isSyncing.value = false
            
            // Reload repo model as status changed
            reloadCurrentRepo()
            refreshLocalWorkspace()
        }
    }

    fun triggerPush(commitMessage: String) {
        val repo = currentRepository.value ?: return
        if (_isSyncing.value) return

        viewModelScope.launch {
            _isSyncing.value = true
            _lastPushResult.value = null
            val result = SyncManager.pushRepository(context, repo.id, commitMessage)
            _lastPushResult.value = result
            _isSyncing.value = false

            reloadCurrentRepo()
            refreshLocalWorkspace()

            // Keep push result feedback for 8 seconds, then auto-clear if not dismissed
            delay(8000)
            if (_lastPushResult.value == result) {
                _lastPushResult.value = null
            }
        }
    }

    fun triggerDiscardLocalChanges() {
        val repo = currentRepository.value ?: return
        if (_isSyncing.value) return

        viewModelScope.launch {
            _isSyncing.value = true
            _lastPushResult.value = null
            val result = SyncManager.discardLocalChanges(context, repo.id, localChanges.value)
            _lastPushResult.value = result
            _isSyncing.value = false

            reloadCurrentRepo()
            refreshLocalWorkspace()

            // Keep result feedback for 8 seconds, then auto-clear
            delay(8000)
            if (_lastPushResult.value == result) {
                _lastPushResult.value = null
            }
        }
    }

    private suspend fun reloadCurrentRepo() {
        val currentId = currentRepository.value?.id ?: return
        val fresh = withContext(Dispatchers.IO) {
            dao.getRepositoryById(currentId)
        }
        _currentRepository.value = fresh
    }

    // --- INTEGRATED FILE EDITING ---

    fun openFileForEditing(relativePath: String) {
        val repo = currentRepository.value ?: return
        viewModelScope.launch {
            val text = withContext(Dispatchers.IO) {
                GitFileUtils.readString(context, repo.localPathOrUri, relativePath)
            } ?: ""
            _editingFile.value = OpenFileInfo(relativePath, text)
        }
    }

    fun closeFileEditor() {
        _editingFile.value = null
    }

    fun saveEditedFile(relativePath: String, newContent: String) {
        val repo = currentRepository.value ?: return
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                GitFileUtils.writeString(context, repo.localPathOrUri, relativePath, newContent)
                
                // Fetch the file state to see if it exists
                val localBytes = newContent.toByteArray(Charsets.UTF_8)
                val computedHash = GitFileUtils.calculateHash(localBytes)
                val state = dao.getFileStateByPath(repo.id, relativePath)
                if (state != null) {
                    // Update content representation locally in DB
                    dao.insertFileState(state.copy(localContentHash = computedHash))
                } else {
                    // It's a brand new local file
                    dao.insertFileState(
                        FileStateEntity(
                            repoId = repo.id,
                            path = relativePath,
                            remoteSha = "", // No remote SHA yet as it's locally created
                            localContentHash = computedHash,
                            lastKnownSize = localBytes.size.toLong()
                        )
                    )
                }
            }
            closeFileEditor()
            refreshLocalWorkspace()
        }
    }

    fun deleteLocalFile(relativePath: String) {
        val repo = currentRepository.value ?: return
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                GitFileUtils.deleteFile(context, repo.localPathOrUri, relativePath)
                // Remove state from db if it was local only
                val state = dao.getFileStateByPath(repo.id, relativePath)
                if (state != null && state.remoteSha.isEmpty()) {
                    dao.deleteFileStateByPath(repo.id, relativePath)
                }
            }
            refreshLocalWorkspace()
        }
    }

    fun createLocalFile(relativePath: String, content: String = "") {
        val repo = currentRepository.value ?: return
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                GitFileUtils.writeString(context, repo.localPathOrUri, relativePath, content)
                val localBytes = content.toByteArray(Charsets.UTF_8)
                val computedHash = GitFileUtils.calculateHash(localBytes)
                dao.insertFileState(
                    FileStateEntity(
                        repoId = repo.id,
                        path = relativePath,
                        remoteSha = "",
                        localContentHash = computedHash,
                        lastKnownSize = localBytes.size.toLong()
                    )
                )
            }
            refreshLocalWorkspace()
        }
    }

    override fun onCleared() {
        super.onCleared()
        logsJob?.cancel()
    }
}

data class OpenFileInfo(
    val relativePath: String,
    val initialContent: String
)

class GitSyncViewModelFactory(private val context: Context) : ViewModelProvider.Factory {
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(GitSyncViewModel::class.java)) {
            @Suppress("UNCHECKED_CAST")
            return GitSyncViewModel(context) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class")
    }
}
