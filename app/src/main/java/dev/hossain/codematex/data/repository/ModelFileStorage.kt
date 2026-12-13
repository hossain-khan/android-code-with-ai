package dev.hossain.codematex.data.repository

import android.content.Context
import android.os.Build
import dev.hossain.codematex.di.ApplicationContext
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import timber.log.Timber
import java.io.File

/**
 * Abstraction over file-system operations for downloaded models.
 *
 * This interface keeps [ModelRepositoryImpl] testable on the JVM by allowing
 * tests to supply an in-memory fake instead of touching the Android file system.
 */
interface ModelFileStorage {
    /**
     * Returns the directory where models are stored.
     */
    fun getModelsDir(): File

    /**
     * Returns the usable free space in bytes in the storage location.
     */
    fun getAvailableStorageBytes(): Long

    /**
     * Returns `true` if a model file exists at [path].
     */
    fun modelExists(path: String): Boolean

    /**
     * Deletes the model file at [path] and returns whether the delete succeeded.
     */
    fun deleteModel(path: String): Boolean

    /**
     * Computes the local file path for a model.
     */
    fun getLocalPath(
        modelId: String,
        modelFile: String,
    ): String
}

@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class ModelFileStorageImpl internal constructor(
    private val internalFilesDir: File,
    private val externalFilesDir: File?,
    private val storageLocation: ModelStorageLocation,
) : ModelFileStorage {
    @Inject
    constructor(
        @ApplicationContext context: Context,
    ) : this(
        internalFilesDir = context.filesDir,
        externalFilesDir = context.getExternalFilesDir(null),
        storageLocation =
            ModelStorageLocationPolicy.resolve(
                buildId = Build.ID,
                socModel = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Build.SOC_MODEL else null,
                model = Build.MODEL,
            ),
    )

    private val primaryBaseDir: File =
        when (storageLocation) {
            ModelStorageLocation.INTERNAL -> internalFilesDir
            ModelStorageLocation.EXTERNAL -> externalFilesDir ?: internalFilesDir
        }

    private val modelsDir: File = File(primaryBaseDir, MODELS_DIR_NAME)

    private val legacyExternalModelsDir: File? =
        if (storageLocation == ModelStorageLocation.INTERNAL) {
            externalFilesDir?.let { File(it, MODELS_DIR_NAME) }
        } else {
            null
        }

    init {
        if (storageLocation == ModelStorageLocation.INTERNAL) {
            migrateLegacyExternalModels()
        }
    }

    override fun getModelsDir(): File = modelsDir

    override fun getAvailableStorageBytes(): Long {
        if (!modelsDir.exists()) {
            modelsDir.mkdirs()
        }
        return modelsDir.usableSpace.takeIf { it > 0 }
            ?: primaryBaseDir.usableSpace
    }

    override fun modelExists(path: String): Boolean = File(path).exists()

    override fun deleteModel(path: String): Boolean = File(path).delete()

    override fun getLocalPath(
        modelId: String,
        modelFile: String,
    ): String {
        val normalizedName = modelId.replace("/", "_")
        val primaryFile = File(modelsDir, "$normalizedName/$modelFile")
        if (primaryFile.exists()) {
            return primaryFile.absolutePath
        }

        // Fallback: if a complete file still sits in the legacy external directory
        // (e.g. migration could not move it due to tight free space), read from there
        // rather than forcing a multi-GB re-download.
        val legacyDir = legacyExternalModelsDir
        if (legacyDir != null) {
            val legacyFile = File(legacyDir, "$normalizedName/$modelFile")
            if (legacyFile.exists() && !isTempDownloadFile(legacyFile.name)) {
                return legacyFile.absolutePath
            }
        }

        return primaryFile.absolutePath
    }

    private fun migrateLegacyExternalModels() {
        val legacyDir = legacyExternalModelsDir ?: return
        if (!legacyDir.exists() || !legacyDir.isDirectory) return

        val filesToMigrate =
            legacyDir
                .walkTopDown()
                .filter { it.isFile && !isTempDownloadFile(it.name) }
                .toList()

        if (filesToMigrate.isEmpty()) return

        for (sourceFile in filesToMigrate) {
            val relativePath = sourceFile.relativeTo(legacyDir).path
            val targetFile = File(modelsDir, relativePath)

            if (targetFile.exists() && targetFile.length() == sourceFile.length()) {
                // Target already holds the complete file; clean up duplicate legacy copy.
                sourceFile.delete()
                continue
            }

            if (targetFile.exists()) {
                // Do not overwrite an existing non-matching target file silently.
                continue
            }

            try {
                targetFile.parentFile?.mkdirs()
                if (sourceFile.renameTo(targetFile)) {
                    Timber.d("Migrated model file via rename: %s", relativePath)
                    continue
                }

                // Cross-filesystem move (external -> internal): copy to staging temp file first,
                // verify exact byte size, rename atomically, then remove the legacy file.
                val stagingFile = File(targetFile.parentFile, "${targetFile.name}$TEMP_DOWNLOAD_SUFFIX")
                sourceFile.inputStream().use { input ->
                    stagingFile.outputStream().use { output ->
                        input.copyTo(output, bufferSize = COPY_BUFFER_SIZE)
                    }
                }
                if (stagingFile.length() == sourceFile.length() && stagingFile.renameTo(targetFile)) {
                    sourceFile.delete()
                    Timber.d("Migrated model file via copy: %s", relativePath)
                } else {
                    stagingFile.delete()
                    Timber.w("Model migration verification failed for %s; keeping legacy file", relativePath)
                }
            } catch (e: Exception) {
                // Never delete the source file if migration fails (e.g. out of space).
                Timber.w(e, "Failed to migrate model file %s; keeping legacy file", relativePath)
            }
        }

        // Remove empty directories left behind in the legacy external location.
        legacyDir
            .walkBottomUp()
            .filter { it != legacyDir && it.isDirectory && (it.listFiles()?.isEmpty() == true) }
            .forEach { it.delete() }
    }

    private fun isTempDownloadFile(fileName: String): Boolean =
        fileName.endsWith(TEMP_DOWNLOAD_SUFFIX) ||
            fileName.endsWith(".tmp") ||
            fileName.endsWith(".part")

    companion object {
        private const val MODELS_DIR_NAME = "models"
        private const val TEMP_DOWNLOAD_SUFFIX = ".codematextmp"
        private const val COPY_BUFFER_SIZE = 64 * 1024
    }
}
