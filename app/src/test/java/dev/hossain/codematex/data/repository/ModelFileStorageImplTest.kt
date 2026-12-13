package dev.hossain.codematex.data.repository

import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ModelFileStorageImplTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `external storage resolves under externalFilesDir and supports exists and delete`() {
        val internalDir = tempFolder.newFolder("internal")
        val externalDir = tempFolder.newFolder("external")

        val storage =
            ModelFileStorageImpl(
                internalFilesDir = internalDir,
                externalFilesDir = externalDir,
                storageLocation = ModelStorageLocation.EXTERNAL,
            )

        assertThat(storage.getModelsDir()).isEqualTo(File(externalDir, "models"))
        assertThat(storage.getAvailableStorageBytes()).isGreaterThan(0L)

        val localPath = storage.getLocalPath("litert-community/gemma-4-E2B-it", "gemma-4-E2B-it.litertlm")
        assertThat(localPath).startsWith(File(externalDir, "models").absolutePath)
        assertThat(storage.modelExists(localPath)).isFalse()

        val modelFile =
            File(localPath).apply {
                parentFile?.mkdirs()
                writeText("weights")
            }
        assertThat(storage.modelExists(localPath)).isTrue()
        assertThat(storage.deleteModel(localPath)).isTrue()
        assertThat(modelFile.exists()).isFalse()
    }

    @Test
    fun `external storage falls back to internalFilesDir when externalFilesDir is null`() {
        val internalDir = tempFolder.newFolder("internal")

        val storage =
            ModelFileStorageImpl(
                internalFilesDir = internalDir,
                externalFilesDir = null,
                storageLocation = ModelStorageLocation.EXTERNAL,
            )

        assertThat(storage.getModelsDir()).isEqualTo(File(internalDir, "models"))
        assertThat(storage.getAvailableStorageBytes()).isGreaterThan(0L)
    }

    @Test
    fun `internal storage migrates existing complete model from legacy external location`() {
        val internalDir = tempFolder.newFolder("internal")
        val externalDir = tempFolder.newFolder("external")

        val normalizedId = "litert-community_gemma-4-E2B-it"
        val legacyFile =
            File(externalDir, "models/$normalizedId/gemma-4-E2B-it.litertlm").apply {
                parentFile?.mkdirs()
                writeText("complete-model-bytes")
            }

        val storage =
            ModelFileStorageImpl(
                internalFilesDir = internalDir,
                externalFilesDir = externalDir,
                storageLocation = ModelStorageLocation.INTERNAL,
            )

        val resolvedPath = storage.getLocalPath("litert-community/gemma-4-E2B-it", "gemma-4-E2B-it.litertlm")
        assertThat(resolvedPath).isEqualTo(File(internalDir, "models/$normalizedId/gemma-4-E2B-it.litertlm").absolutePath)
        assertThat(storage.modelExists(resolvedPath)).isTrue()
        assertThat(File(resolvedPath).readText()).isEqualTo("complete-model-bytes")
        assertThat(legacyFile.exists()).isFalse()

        assertThat(storage.deleteModel(resolvedPath)).isTrue()
        assertThat(storage.modelExists(resolvedPath)).isFalse()
    }

    @Test
    fun `internal storage leaves temp download files untouched in legacy external location`() {
        val internalDir = tempFolder.newFolder("internal")
        val externalDir = tempFolder.newFolder("external")

        val normalizedId = "litert-community_gemma-4-E2B-it"
        val legacyTempFile =
            File(externalDir, "models/$normalizedId/gemma-4-E2B-it.litertlm.codematextmp").apply {
                parentFile?.mkdirs()
                writeText("partial-download")
            }

        ModelFileStorageImpl(
            internalFilesDir = internalDir,
            externalFilesDir = externalDir,
            storageLocation = ModelStorageLocation.INTERNAL,
        )

        assertThat(legacyTempFile.exists()).isTrue()
        assertThat(File(internalDir, "models/$normalizedId/gemma-4-E2B-it.litertlm.codematextmp").exists()).isFalse()
    }

    @Test
    fun `internal storage falls back to legacy external file when primary file is absent`() {
        val internalDir = tempFolder.newFolder("internal")
        val externalDir = tempFolder.newFolder("external")

        val storage =
            ModelFileStorageImpl(
                internalFilesDir = internalDir,
                externalFilesDir = externalDir,
                storageLocation = ModelStorageLocation.INTERNAL,
            )

        val normalizedId = "litert-community_gemma-4-E2B-it"
        val legacyFile =
            File(externalDir, "models/$normalizedId/gemma-4-E2B-it.litertlm").apply {
                parentFile?.mkdirs()
                writeText("unmigrated-model")
            }

        val resolvedPath = storage.getLocalPath("litert-community/gemma-4-E2B-it", "gemma-4-E2B-it.litertlm")
        assertThat(resolvedPath).isEqualTo(legacyFile.absolutePath)
        assertThat(storage.modelExists(resolvedPath)).isTrue()
    }
}
