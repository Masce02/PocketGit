package com.example.data

import com.squareup.moshi.JsonClass
import retrofit2.Response
import retrofit2.http.*

@JsonClass(generateAdapter = true)
data class CommitInfo(
    val sha: String,
    val commit: CommitDetails
)

@JsonClass(generateAdapter = true)
data class CommitDetails(
    val tree: TreeInfo,
    val message: String
)

@JsonClass(generateAdapter = true)
data class TreeInfo(
    val sha: String
)

@JsonClass(generateAdapter = true)
data class TreeResponse(
    val sha: String,
    val tree: List<TreeEntry>,
    val truncated: Boolean
)

@JsonClass(generateAdapter = true)
data class TreeEntry(
    val path: String,
    val mode: String, // "100644" for file, etc.
    val type: String, // "blob" or "tree"
    val sha: String,
    val size: Long? = 0
)

@JsonClass(generateAdapter = true)
data class BlobResponse(
    val sha: String,
    val content: String, // Base64 encoded string
    val encoding: String, // "base64"
    val size: Long
)

@JsonClass(generateAdapter = true)
data class CreateUpdateFileRequest(
    val message: String,
    val content: String, // Base64 encoded
    val sha: String?, // Required if updating, null if creating
    val branch: String
)

@JsonClass(generateAdapter = true)
data class DeleteFileRequest(
    val message: String,
    val sha: String, // Required
    val branch: String
)

@JsonClass(generateAdapter = true)
data class FileContentDetails(
    val sha: String = "",
    val size: Long = 0L
)

@JsonClass(generateAdapter = true)
data class CommitSummary(
    val sha: String = ""
)

@JsonClass(generateAdapter = true)
data class FileContentResponse(
    val content: FileContentDetails? = null,
    val commit: CommitSummary? = null
)

interface GitHubApiService {

    @GET("repos/{owner}/{repo}/commits/{branch}")
    suspend fun getBranchLatestCommit(
        @Header("Authorization") token: String,
        @Path("owner") owner: String,
        @Path("repo") repo: String,
        @Path("branch") branch: String,
        @Header("Accept") accept: String = "application/vnd.github.v3+json",
        @Header("User-Agent") userAgent: String = "GitHubSyncApp"
    ): Response<CommitInfo>

    @GET("repos/{owner}/{repo}/git/trees/{tree_sha}")
    suspend fun getRecursiveTree(
        @Header("Authorization") token: String,
        @Path("owner") owner: String,
        @Path("repo") repo: String,
        @Path("tree_sha") treeSha: String,
        @Query("recursive") recursive: String,
        @Header("Accept") accept: String = "application/vnd.github.v3+json",
        @Header("User-Agent") userAgent: String = "GitHubSyncApp"
    ): Response<TreeResponse>

    @GET("repos/{owner}/{repo}/git/blobs/{sha}")
    suspend fun getBlob(
        @Header("Authorization") token: String,
        @Path("owner") owner: String,
        @Path("repo") repo: String,
        @Path("sha") sha: String,
        @Header("Accept") accept: String = "application/vnd.github.v3+json",
        @Header("User-Agent") userAgent: String = "GitHubSyncApp"
    ): Response<BlobResponse>

    @PUT("repos/{owner}/{repo}/contents/{path}")
    suspend fun createOrUpdateFile(
        @Header("Authorization") token: String,
        @Path("owner") owner: String,
        @Path("repo") repo: String,
        @Path("path") path: String,
        @Body request: CreateUpdateFileRequest,
        @Header("Accept") accept: String = "application/vnd.github.v3+json",
        @Header("User-Agent") userAgent: String = "GitHubSyncApp"
    ): Response<FileContentResponse>

    @HTTP(method = "DELETE", path = "repos/{owner}/{repo}/contents/{path}", hasBody = true)
    suspend fun deleteFile(
        @Header("Authorization") token: String,
        @Path("owner") owner: String,
        @Path("repo") repo: String,
        @Path("path") path: String,
        @Body request: DeleteFileRequest,
        @Header("Accept") accept: String = "application/vnd.github.v3+json",
        @Header("User-Agent") userAgent: String = "GitHubSyncApp"
    ): Response<Unit>
}
