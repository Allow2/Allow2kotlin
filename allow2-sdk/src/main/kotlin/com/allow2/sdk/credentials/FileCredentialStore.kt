package com.allow2.sdk.credentials

import com.allow2.sdk.models.Credentials
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.time.Instant

class FileCredentialStore(
    private val path: String = defaultPath()
) : CredentialStore {

    companion object {
        fun defaultPath(): String {
            val home = System.getProperty("user.home")
            return "$home/.allow2/credentials.json"
        }
    }

    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
        encodeDefaults = true
    }

    override suspend fun store(credentials: Credentials) = withContext(Dispatchers.IO) {
        val file = File(path)
        val dir = file.parentFile
        if (!dir.exists()) {
            dir.mkdirs()
            setPosixPermissions(dir, "rwx------")
        }
        file.writeText(json.encodeToString(credentials))
        setPosixPermissions(file, "rw-------")
    }

    override suspend fun load(): Credentials? = withContext(Dispatchers.IO) {
        val file = File(path)
        if (!file.exists()) return@withContext null
        try {
            json.decodeFromString<Credentials>(file.readText())
        } catch (_: Exception) {
            null
        }
    }

    override suspend fun clear() = withContext(Dispatchers.IO) {
        val file = File(path)
        if (file.exists()) {
            file.delete()
        }
    }

    override suspend fun loadLastUsed(): Map<String, String> = withContext(Dispatchers.IO) {
        val lastUsedFile = File(File(path).parentFile, "last-used.json")
        if (!lastUsedFile.exists()) return@withContext emptyMap()
        try {
            json.decodeFromString<Map<String, String>>(lastUsedFile.readText())
        } catch (_: Exception) {
            emptyMap()
        }
    }

    override suspend fun updateLastUsed(childId: Long) = withContext(Dispatchers.IO) {
        val lastUsedFile = File(File(path).parentFile, "last-used.json")
        val dir = lastUsedFile.parentFile
        if (!dir.exists()) {
            dir.mkdirs()
            setPosixPermissions(dir, "rwx------")
        }
        val data = try {
            if (lastUsedFile.exists()) {
                json.decodeFromString<MutableMap<String, String>>(lastUsedFile.readText())
            } else {
                mutableMapOf()
            }
        } catch (_: Exception) {
            mutableMapOf()
        }
        data[childId.toString()] = Instant.now().toString()
        lastUsedFile.writeText(json.encodeToString(data))
        setPosixPermissions(lastUsedFile, "rw-------")
    }

    private fun setPosixPermissions(file: File, perms: String) {
        try {
            Files.setPosixFilePermissions(file.toPath(), PosixFilePermissions.fromString(perms))
        } catch (_: UnsupportedOperationException) {
            // Non-POSIX filesystem (Windows) -- skip
        }
    }
}
