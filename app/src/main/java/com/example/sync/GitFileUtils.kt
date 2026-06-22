package com.example.sync

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest

object GitFileUtils {

    fun isSafUri(pathOrUri: String): Boolean {
        return pathOrUri.startsWith("content://")
    }

    // --- READ OPERATIONS ---

    fun fileExists(context: Context, rootPathOrUri: String, relativePath: String): Boolean {
        return if (isSafUri(rootPathOrUri)) {
            val doc = getOrCreateDocumentFileForPath(context, rootPathOrUri, relativePath, createIfNotExist = false)
            doc != null && doc.exists() && !doc.isDirectory
        } else {
            val file = File(rootPathOrUri, relativePath)
            file.exists() && file.isFile
        }
    }

    fun readBytes(context: Context, rootPathOrUri: String, relativePath: String): ByteArray? {
        return if (isSafUri(rootPathOrUri)) {
            val doc = getOrCreateDocumentFileForPath(context, rootPathOrUri, relativePath, createIfNotExist = false)
            if (doc != null && !doc.isDirectory && doc.exists()) {
                try {
                    context.contentResolver.openInputStream(doc.uri)?.use { it.readBytes() }
                } catch (e: Exception) {
                    null
                }
            } else {
                null
            }
        } else {
            val file = File(rootPathOrUri, relativePath)
            if (file.exists() && file.isFile) {
                try {
                    FileInputStream(file).use { it.readBytes() }
                } catch (e: Exception) {
                    null
                }
            } else {
                null
            }
        }
    }

    fun readString(context: Context, rootPathOrUri: String, relativePath: String): String? {
        val bytes = readBytes(context, rootPathOrUri, relativePath) ?: return null
        return String(bytes, Charsets.UTF_8)
    }

    // --- WRITE OPERATIONS ---

    fun writeBytes(context: Context, rootPathOrUri: String, relativePath: String, bytes: ByteArray, mimeType: String = "*/*"): Boolean {
        return if (isSafUri(rootPathOrUri)) {
            val doc = getOrCreateDocumentFileForPath(context, rootPathOrUri, relativePath, mimeType = mimeType, createIfNotExist = true)
            if (doc != null) {
                try {
                    context.contentResolver.openOutputStream(doc.uri, "wt")?.use { out ->
                        out.write(bytes)
                    }
                    true
                } catch (e: Exception) {
                    false
                }
            } else {
                false
            }
        } else {
            try {
                val file = File(rootPathOrUri, relativePath)
                file.parentFile?.mkdirs()
                FileOutputStream(file).use { out ->
                    out.write(bytes)
                }
                true
            } catch (e: Exception) {
                false
            }
        }
    }

    fun writeString(context: Context, rootPathOrUri: String, relativePath: String, content: String): Boolean {
        return writeBytes(context, rootPathOrUri, relativePath, content.toByteArray(Charsets.UTF_8), "text/plain")
    }

    // --- DELETE OPERATIONS ---

    fun deleteFile(context: Context, rootPathOrUri: String, relativePath: String): Boolean {
        return if (isSafUri(rootPathOrUri)) {
            val doc = getOrCreateDocumentFileForPath(context, rootPathOrUri, relativePath, createIfNotExist = false)
            if (doc != null && doc.exists()) {
                doc.delete()
            } else {
                false
            }
        } else {
            val file = File(rootPathOrUri, relativePath)
            if (file.exists()) {
                file.delete()
            } else {
                false
            }
        }
    }

    // --- RECURSIVE LISTING ---

    data class LocalFileInfo(val relativePath: String, val size: Long, val lastModified: Long, val exists: Boolean = true)

    fun listAllFiles(context: Context, rootPathOrUri: String): List<LocalFileInfo> {
        val results = mutableListOf<LocalFileInfo>()
        if (isSafUri(rootPathOrUri)) {
            val rootDoc = try {
                DocumentFile.fromTreeUri(context, Uri.parse(rootPathOrUri))
            } catch (e: Exception) {
                null
            } ?: return results

            fun traverse(current: DocumentFile, currentRelativePath: String) {
                val files = try { current.listFiles() } catch (e: Exception) { emptyArray() }
                for (child in files) {
                    val childName = child.name ?: continue
                    if (childName == ".git" || childName == ".DS_Store" || childName == "Thumbs.db") continue

                    val childPath = if (currentRelativePath.isEmpty()) childName else "$currentRelativePath/$childName"
                    if (child.isDirectory) {
                        traverse(child, childPath)
                    } else {
                        results.add(
                            LocalFileInfo(
                                relativePath = childPath,
                                size = child.length(),
                                lastModified = child.lastModified()
                            )
                        )
                    }
                }
            }
            traverse(rootDoc, "")
        } else {
            val rootFile = File(rootPathOrUri)
            if (rootFile.exists() && rootFile.isDirectory) {
                fun traverse(currentFile: File, currentRelativePath: String) {
                    val files = currentFile.listFiles() ?: return
                    for (child in files) {
                        val childName = child.name
                        if (childName == ".git" || childName == ".DS_Store" || childName == "Thumbs.db") continue

                        val childPath = if (currentRelativePath.isEmpty()) childName else "$currentRelativePath/$childName"
                        if (child.isDirectory) {
                            traverse(child, childPath)
                        } else {
                            results.add(
                                LocalFileInfo(
                                    relativePath = childPath,
                                    size = child.length(),
                                    lastModified = child.lastModified()
                                )
                            )
                        }
                    }
                }
                traverse(rootFile, "")
            }
        }
        return results
    }

    // --- HELPER PATH TRAVERSAL FOR SAF ---

    private fun getOrCreateDocumentFileForPath(
        context: Context,
        rootUriStr: String,
        relativePath: String,
        mimeType: String = "*/*",
        createIfNotExist: Boolean = true
    ): DocumentFile? {
        val rootDoc = try {
            DocumentFile.fromTreeUri(context, Uri.parse(rootUriStr))
        } catch (e: Exception) {
            null
        } ?: return null

        val parts = relativePath.split("/").filter { it.isNotEmpty() }
        if (parts.isEmpty()) return rootDoc

        var current = rootDoc
        for (i in 0 until parts.size - 1) {
            val dirName = parts[i]
            var nextDir = current.findFile(dirName)
            if (nextDir == null) {
                if (createIfNotExist) {
                    nextDir = current.createDirectory(dirName)
                } else {
                    return null
                }
            }
            if (nextDir == null || !nextDir.isDirectory) return null
            current = nextDir
        }

        val fileName = parts.last()
        var targetFile = current.findFile(fileName)
        if (targetFile == null && createIfNotExist) {
            targetFile = current.createFile(mimeType, fileName)
        }
        return targetFile
    }

    // --- CONTENT HASH STABILITY (MD5/SHA1 helper) ---

    fun calculateHash(bytes: ByteArray): String {
        return try {
            val digest = MessageDigest.getInstance("SHA-1")
            val hashBytes = digest.digest(bytes)
            hashBytes.joinToString("") { "%02x".format(it) }
        } catch (e: Exception) {
            bytes.hashCode().toString()
        }
    }
}
