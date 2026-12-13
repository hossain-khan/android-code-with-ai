package dev.hossain.codematex.data.repository

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ModelFileStorageImplTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `external storage resolves under externalFilesDir without creating modelsDir on space check`() {
        val internalDir = tempFolder.newFolder("internal")
        val externalDir = tempFolder.newFolder("external")

        val storage =
            ModelFileStorageImpl(
                internalFilesDir = internalDir,
                externalFilesDir = externalDir,
                storageLocation = ModelStorageLocation.EXTERNAL,
            )

        val expectedModelsDir = File(externalDir, "models")
        assertThat(storage.getModelsDir()).isEqualTo(expectedModelsDir)
        assertThat(storage.getAvailableStorageBytes()).isGreaterThan(0L)
        assertThat(expectedModelsDir.exists()).isFalse()

        val localPath = storage.getLocalPath("litert-community/gemma-4-E2B-it", "gemma-4-E2B-it.litertlm")
        assertThat(localPath).startsWith(expectedModelsDir.absolutePath)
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
    fun `internal storage does not migrate synchronously on construction`() {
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

        // Construction must stay cheap: legacy file is untouched until ensureMigrated() runs.
        assertThat(legacyFile.exists()).isTrue()
        assertThat(storage.getLocalPath("litert-community/gemma-4-E2B-it", "gemma-4-E2B-it.litertlm"))
            .isEqualTo(legacyFile.absolutePath)
    }

    @Test
    fun `ensureMigrated moves existing complete model via rename from legacy external location`() =
        runTest {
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
                    ioDispatcher = StandardTestDispatcher(testScheduler),
                )

            storage.ensureMigrated()

            val resolvedPath = storage.getLocalPath("litert-community/gemma-4-E2B-it", "gemma-4-E2B-it.litertlm")
            assertThat(resolvedPath)
                .isEqualTo(File(internalDir, "models/$normalizedId/gemma-4-E2B-it.litertlm").absolutePath)
            assertThat(storage.modelExists(resolvedPath)).isTrue()
            assertThat(File(resolvedPath).readText()).isEqualTo("complete-model-bytes")
            assertThat(legacyFile.exists()).isFalse()

            assertThat(storage.deleteModel(resolvedPath)).isTrue()
            assertThat(storage.modelExists(resolvedPath)).isFalse()
        }

    @Test
    fun `ensureMigrated copies across filesystems when direct rename fails`() =
        runTest {
            val internalDir = tempFolder.newFolder("internal")
            val externalDir = tempFolder.newFolder("external")

            val normalizedId = "litert-community_gemma-4-E2B-it"
            val legacyFile =
                File(externalDir, "models/$normalizedId/gemma-4-E2B-it.litertlm").apply {
                    parentFile?.mkdirs()
                    writeText("cross-fs-model-bytes")
                }

            val storage =
                ModelFileStorageImpl(
                    internalFilesDir = internalDir,
                    externalFilesDir = externalDir,
                    storageLocation = ModelStorageLocation.INTERNAL,
                    ioDispatcher = StandardTestDispatcher(testScheduler),
                    renameFile = { src, dst ->
                        // Simulate EXDEV on external -> internal, allow same-dir staging -> target rename.
                        if (src == legacyFile) false else src.renameTo(dst)
                    },
                )

            storage.ensureMigrated()

            val targetFile = File(internalDir, "models/$normalizedId/gemma-4-E2B-it.litertlm")
            assertThat(targetFile.exists()).isTrue()
            assertThat(targetFile.readText()).isEqualTo("cross-fs-model-bytes")
            assertThat(legacyFile.exists()).isFalse()
            assertThat(File(targetFile.parentFile, "${targetFile.name}.codematextmp").exists()).isFalse()
        }

    @Test
    fun `ensureMigrated cleans up staging file and preserves legacy model when copy fails`() =
        runTest {
            val internalDir = tempFolder.newFolder("internal")
            val externalDir = tempFolder.newFolder("external")

            val normalizedId = "litert-community_gemma-4-E2B-it"
            val legacyFile =
                File(externalDir, "models/$normalizedId/gemma-4-E2B-it.litertlm").apply {
                    parentFile?.mkdirs()
                    writeText("precious-model-bytes")
                }

            val storage =
                ModelFileStorageImpl(
                    internalFilesDir = internalDir,
                    externalFilesDir = externalDir,
                    storageLocation = ModelStorageLocation.INTERNAL,
                    ioDispatcher = StandardTestDispatcher(testScheduler),
                    renameFile = { _, _ -> false },
                )

            storage.ensureMigrated()

            val targetDir = File(internalDir, "models/$normalizedId")
            assertThat(File(targetDir, "gemma-4-E2B-it.litertlm").exists()).isFalse()
            assertThat(File(targetDir, "gemma-4-E2B-it.litertlm.codematextmp").exists()).isFalse()
            assertThat(legacyFile.exists()).isTrue()
            assertThat(legacyFile.readText()).isEqualTo("precious-model-bytes")
            // Fallback still finds the unmigrated model.
            assertThat(storage.getLocalPath("litert-community/gemma-4-E2B-it", "gemma-4-E2B-it.litertlm"))
                .isEqualTo(legacyFile.absolutePath)
        }

    @Test
    fun `ensureMigrated preserves both files when target exists with different size`() =
        runTest {
            val internalDir = tempFolder.newFolder("internal")
            val externalDir = tempFolder.newFolder("external")

            val normalizedId = "litert-community_gemma-4-E2B-it"
            val legacyFile =
                File(externalDir, "models/$normalizedId/gemma-4-E2B-it.litertlm").apply {
                    parentFile?.mkdirs()
                    writeText("legacy-longer-content")
                }
            val targetFile =
                File(internalDir, "models/$normalizedId/gemma-4-E2B-it.litertlm").apply {
                    parentFile?.mkdirs()
                    writeText("short")
                }

            val storage =
                ModelFileStorageImpl(
                    internalFilesDir = internalDir,
                    externalFilesDir = externalDir,
                    storageLocation = ModelStorageLocation.INTERNAL,
                    ioDispatcher = StandardTestDispatcher(testScheduler),
                )

            storage.ensureMigrated()

            assertThat(targetFile.readText()).isEqualTo("short")
            assertThat(legacyFile.exists()).isTrue()
            assertThat(legacyFile.readText()).isEqualTo("legacy-longer-content")
        }

    @Test
    fun `ensureMigrated preserves legacy copy when target exists with same size`() =
        runTest {
            val internalDir = tempFolder.newFolder("internal")
            val externalDir = tempFolder.newFolder("external")

            val normalizedId = "litert-community_gemma-4-E2B-it"
            val legacyFile =
                File(externalDir, "models/$normalizedId/gemma-4-E2B-it.litertlm").apply {
                    parentFile?.mkdirs()
                    writeText("same-size-aaaa")
                }
            val targetFile =
                File(internalDir, "models/$normalizedId/gemma-4-E2B-it.litertlm").apply {
                    parentFile?.mkdirs()
                    writeText("same-size-bbbb")
                }

            val storage =
                ModelFileStorageImpl(
                    internalFilesDir = internalDir,
                    externalFilesDir = externalDir,
                    storageLocation = ModelStorageLocation.INTERNAL,
                    ioDispatcher = StandardTestDispatcher(testScheduler),
                )

            assertThat(storage.ensureMigrated()).isFalse()
            assertThat(targetFile.readText()).isEqualTo("same-size-bbbb")
            assertThat(legacyFile.exists()).isTrue()
            assertThat(legacyFile.readText()).isEqualTo("same-size-aaaa")
        }

    @Test
    fun `deleteModel deletes matching files in both internal and alternate storage roots`() {
        val internalDir = tempFolder.newFolder("internal")
        val externalDir = tempFolder.newFolder("external")

        val normalizedId = "litert-community_gemma-4-E2B-it"
        val legacyFile =
            File(externalDir, "models/$normalizedId/gemma-4-E2B-it.litertlm").apply {
                parentFile?.mkdirs()
                writeText("legacy")
            }
        val internalFile =
            File(internalDir, "models/$normalizedId/gemma-4-E2B-it.litertlm").apply {
                parentFile?.mkdirs()
                writeText("internal")
            }

        val storage =
            ModelFileStorageImpl(
                internalFilesDir = internalDir,
                externalFilesDir = externalDir,
                storageLocation = ModelStorageLocation.INTERNAL,
            )

        assertThat(storage.deleteModel(internalFile.absolutePath)).isTrue()
        assertThat(internalFile.exists()).isFalse()
        assertThat(legacyFile.exists()).isFalse()
        assertThat(storage.modelExists(storage.getLocalPath("litert-community/gemma-4-E2B-it", "gemma-4-E2B-it.litertlm")))
            .isFalse()
    }

    @Test
    fun `ensureMigrated retries once a previously in-progress legacy download completes`() =
        runTest {
            val internalDir = tempFolder.newFolder("internal")
            val externalDir = tempFolder.newFolder("external")

            val normalizedId = "litert-community_gemma-4-E2B-it"
            val legacyTempFile =
                File(externalDir, "models/$normalizedId/gemma-4-E2B-it.litertlm.codematextmp").apply {
                    parentFile?.mkdirs()
                    writeText("in-progress")
                }

            val storage =
                ModelFileStorageImpl(
                    internalFilesDir = internalDir,
                    externalFilesDir = externalDir,
                    storageLocation = ModelStorageLocation.INTERNAL,
                    ioDispatcher = StandardTestDispatcher(testScheduler),
                )

            // First pass leaves temp file untouched and does not mark migration complete.
            assertThat(storage.ensureMigrated()).isFalse()
            assertThat(legacyTempFile.exists()).isTrue()

            // Simulate queued WorkManager download finishing and renaming to .litertlm.
            val completedLegacyFile = File(externalDir, "models/$normalizedId/gemma-4-E2B-it.litertlm")
            assertThat(legacyTempFile.renameTo(completedLegacyFile)).isTrue()

            // Next pass migrates the newly completed file into internal storage.
            assertThat(storage.ensureMigrated()).isTrue()
            assertThat(completedLegacyFile.exists()).isFalse()
            val internalFile = File(internalDir, "models/$normalizedId/gemma-4-E2B-it.litertlm")
            assertThat(internalFile.exists()).isTrue()
            assertThat(internalFile.readText()).isEqualTo("in-progress")
        }

    @Test
    fun `ensureMigrated skips copy when destination capacity is insufficient and does not retry`() =
        runTest {
            val internalDir = tempFolder.newFolder("internal")
            val externalDir = tempFolder.newFolder("external")

            val normalizedId = "litert-community_gemma-4-E2B-it"
            val legacyFile =
                File(externalDir, "models/$normalizedId/gemma-4-E2B-it.litertlm").apply {
                    parentFile?.mkdirs()
                    writeText("01234567890123456789")
                }
            val leftoverStaging =
                File(internalDir, "models/$normalizedId/gemma-4-E2B-it.litertlm.codematextmp").apply {
                    parentFile?.mkdirs()
                    writeText("stale-staging")
                }

            var renameCalls = 0
            val storage =
                ModelFileStorageImpl(
                    internalFilesDir = internalDir,
                    externalFilesDir = externalDir,
                    storageLocation = ModelStorageLocation.INTERNAL,
                    ioDispatcher = StandardTestDispatcher(testScheduler),
                    renameFile = { _, _ ->
                        renameCalls++
                        false
                    },
                    availableBytesProvider = { 5L },
                )

            assertThat(storage.ensureMigrated()).isFalse()
            assertThat(leftoverStaging.exists()).isFalse()
            assertThat(legacyFile.exists()).isTrue()
            assertThat(renameCalls).isEqualTo(1)

            // Subsequent call should not repeat the failing migration attempt.
            assertThat(storage.ensureMigrated()).isFalse()
            assertThat(renameCalls).isEqualTo(1)
            assertThat(storage.getLocalPath("litert-community/gemma-4-E2B-it", "gemma-4-E2B-it.litertlm"))
                .isEqualTo(legacyFile.absolutePath)
        }

    @Test
    fun `ensureMigrated leaves temp download files untouched in legacy external location`() =
        runTest {
            val internalDir = tempFolder.newFolder("internal")
            val externalDir = tempFolder.newFolder("external")

            val normalizedId = "litert-community_gemma-4-E2B-it"
            val legacyTempFile =
                File(externalDir, "models/$normalizedId/gemma-4-E2B-it.litertlm.codematextmp").apply {
                    parentFile?.mkdirs()
                    writeText("partial-download")
                }

            val storage =
                ModelFileStorageImpl(
                    internalFilesDir = internalDir,
                    externalFilesDir = externalDir,
                    storageLocation = ModelStorageLocation.INTERNAL,
                    ioDispatcher = StandardTestDispatcher(testScheduler),
                )

            storage.ensureMigrated()

            assertThat(legacyTempFile.exists()).isTrue()
            assertThat(File(internalDir, "models/$normalizedId/gemma-4-E2B-it.litertlm.codematextmp").exists())
                .isFalse()
        }

    @Test
    fun `external storage falls back to internal model after OTA changes policy back to external`() {
        val internalDir = tempFolder.newFolder("internal")
        val externalDir = tempFolder.newFolder("external")

        val normalizedId = "litert-community_gemma-4-E2B-it"
        val internalModel =
            File(internalDir, "models/$normalizedId/gemma-4-E2B-it.litertlm").apply {
                parentFile?.mkdirs()
                writeText("previously-internal-model")
            }

        val storage =
            ModelFileStorageImpl(
                internalFilesDir = internalDir,
                externalFilesDir = externalDir,
                storageLocation = ModelStorageLocation.EXTERNAL,
            )

        val resolvedPath = storage.getLocalPath("litert-community/gemma-4-E2B-it", "gemma-4-E2B-it.litertlm")
        assertThat(resolvedPath).isEqualTo(internalModel.absolutePath)
        assertThat(storage.modelExists(resolvedPath)).isTrue()
    }
}
