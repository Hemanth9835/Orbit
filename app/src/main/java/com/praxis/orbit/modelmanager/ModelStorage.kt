package com.praxis.orbit.modelmanager

import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Manages private internal storage for downloaded Orbit model files and partial transfers.
 * Layout:
 *   models/active/<model-file> + model-metadata.json
 *   models/temporary/model.partial + model.partial.meta
 */
class ModelStorage(
    private val rootDir: File,
    private val freeSpaceProvider: () -> Long = {
        rootDir.mkdirs()
        rootDir.usableSpace
    }
) {
    val activeDir: File = File(rootDir, "active")
    val temporaryDir: File = File(rootDir, "temporary")
    private val backupDir: File = File(rootDir, "backup")

    val partialFile: File = File(temporaryDir, "model.partial")
    private val partialMetaFile: File = File(temporaryDir, "model.partial.meta")
    val activeMetadataFile: File = File(activeDir, "model-metadata.json")

    fun ensureDirectories() {
        activeDir.mkdirs()
        temporaryDir.mkdirs()
    }

    fun availableStorageBytes(): Long = freeSpaceProvider()

    fun hasSufficientStorage(
        requiredBytes: Long,
        safetyMarginBytes: Long = DEFAULT_SAFETY_MARGIN_BYTES
    ): Boolean {
        val needed = requiredBytes + safetyMarginBytes
        return availableStorageBytes() >= needed
    }

    /**
     * Returns the resumable partial file if it belongs to the exact manifest (id + version + sha256);
     * otherwise clears stale bytes and records fresh partial metadata.
     */
    fun preparePartialFileForManifest(manifest: ModelManifest): File {
        ensureDirectories()
        val matchesExisting = partialFile.exists() &&
            partialMatchesManifest(manifest) &&
            partialFile.length() <= manifest.sizeBytes

        if (!matchesExisting) {
            clearTemporaryDownloads()
            writePartialMetadata(manifest)
        }
        return partialFile
    }

    fun existingPartialBytesFor(manifest: ModelManifest): Long {
        if (!partialFile.exists() || !partialMatchesManifest(manifest)) {
            return 0L
        }
        val length = partialFile.length()
        return if (length in 1L..manifest.sizeBytes) length else 0L
    }

    /**
     * Atomically installs a verified partial file into active storage.
     * Preserves and rolls back any previously active model if installation fails.
     */
    fun installVerifiedModelAtomically(
        verifiedPartial: File,
        manifest: ModelManifest
    ): Result<File> = runCatching {
        require(ModelManifestValidator.isSafeFileName(manifest.fileName)) {
            "Invalid model filename: ${manifest.fileName}"
        }
        if (!verifiedPartial.exists()) {
            throw IOException("Verified partial model file does not exist.")
        }

        ensureDirectories()
        clearDirectory(backupDir)

        val hadExistingActive = activeDir.listFiles()?.isNotEmpty() == true
        if (hadExistingActive) {
            moveDirectoryContents(activeDir, backupDir)
        }

        try {
            val targetModelFile = File(activeDir, manifest.fileName)
            moveOrReplaceFile(verifiedPartial, targetModelFile)
            activeMetadataFile.writeText(manifest.toJson())
            // Enforce strict 1-active-model-on-disk discipline: purge old backup & temp files immediately
            clearTemporaryDownloads()
            clearDirectory(backupDir)
            targetModelFile
        } catch (ex: Exception) {
            clearDirectory(activeDir)
            if (hadExistingActive && backupDir.exists()) {
                runCatching { moveDirectoryContents(backupDir, activeDir) }
            }
            throw ex
        }
    }

    fun readInstalledManifest(): ModelManifest? {
        if (!activeMetadataFile.exists()) return null
        val raw = runCatching { activeMetadataFile.readText() }.getOrNull() ?: return null
        return ModelManifest.fromJson(raw).getOrNull()
    }

    fun getActiveModelFile(manifest: ModelManifest): File? {
        if (!ModelManifestValidator.isSafeFileName(manifest.fileName)) return null
        val candidate = File(activeDir, manifest.fileName)
        return candidate.takeIf { it.exists() && it.isFile && it.length() == manifest.sizeBytes }
    }

    fun deleteInstalledModel(): Boolean {
        clearDirectory(activeDir)
        clearDirectory(backupDir)
        return true
    }

    fun clearTemporaryDownloads() {
        partialFile.delete()
        partialMetaFile.delete()
    }

    private fun partialMatchesManifest(manifest: ModelManifest): Boolean {
        if (!partialMetaFile.exists()) return false
        val obj = runCatching { JSONObject(partialMetaFile.readText()) }.getOrNull() ?: return false
        return obj.optString("model_id") == manifest.modelId &&
            obj.optString("version") == manifest.version &&
            obj.optString("sha256").equals(manifest.sha256, ignoreCase = true)
    }

    private fun writePartialMetadata(manifest: ModelManifest) {
        val obj = JSONObject()
        obj.put("model_id", manifest.modelId)
        obj.put("version", manifest.version)
        obj.put("sha256", manifest.sha256)
        partialMetaFile.writeText(obj.toString())
    }

    private fun moveDirectoryContents(from: File, to: File) {
        to.mkdirs()
        from.listFiles()?.forEach { child ->
            val dest = File(to, child.name)
            moveOrReplaceFile(child, dest)
        }
    }

    private fun moveOrReplaceFile(source: File, target: File) {
        target.parentFile?.mkdirs()
        try {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE
            )
        } catch (_: Exception) {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING
            )
        }
    }

    private fun clearDirectory(dir: File) {
        if (!dir.exists()) return
        dir.listFiles()?.forEach { child ->
            if (child.isDirectory) {
                clearDirectory(child)
            }
            child.delete()
        }
        dir.delete()
    }

    companion object {
        const val DEFAULT_SAFETY_MARGIN_BYTES = 64L * 1024L * 1024L
    }
}
