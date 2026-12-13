package dev.hossain.codematex.data.repository

/**
 * Resolved storage tier for downloaded on-device LLM model files.
 */
enum class ModelStorageLocation {
    /** App-private internal storage (`context.filesDir/models`). */
    INTERNAL,

    /** App-specific external storage (`context.getExternalFilesDir(null)/models`). */
    EXTERNAL,
}

/**
 * Determines whether downloaded models should live in internal or external app storage.
 *
 * Exact resolution rules:
 * - `buildId` starting with `"CD1A"` + `model` starting with `"Pixel 11"` (regardless of SoC) -> [ModelStorageLocation.INTERNAL]
 * - `buildId` starting with `"CP4A"` + (`socModel` containing `"Tensor G5"` or `"Tensor G6"`, OR
 *   model-name fallback `"Pixel 10"` excluding `"Pixel 10a"`, or `"Pixel 11"`) -> [ModelStorageLocation.INTERNAL]
 * - All other `(buildId, socModel, model)` combinations (including `null` or blank `buildId`) -> [ModelStorageLocation.EXTERNAL]
 *
 * Using internal storage on those affected Pixel 10/11 builds avoids FUSE filesystem load failures
 * for model buffers larger than 2 GiB.
 *
 * All inputs are injected as plain strings so this policy can be unit-tested on the JVM
 * without depending on `android.os.Build`.
 */
object ModelStorageLocationPolicy {
    fun resolve(
        buildId: String?,
        socModel: String?,
        model: String?,
    ): ModelStorageLocation {
        if (buildId.isNullOrBlank()) return ModelStorageLocation.EXTERNAL

        val useInternalStorage =
            when {
                buildId.startsWith("CD1A", ignoreCase = true) -> {
                    isPixel11(model)
                }

                buildId.startsWith("CP4A", ignoreCase = true) -> {
                    isTensorG5(socModel, model) || isTensorG6(socModel, model)
                }

                else -> {
                    false
                }
            }

        return if (useInternalStorage) {
            ModelStorageLocation.INTERNAL
        } else {
            ModelStorageLocation.EXTERNAL
        }
    }

    private fun isTensorG5(
        socModel: String?,
        model: String?,
    ): Boolean {
        if (socModel?.contains("Tensor G5", ignoreCase = true) == true) return true
        val trimmedModel = model?.trim().orEmpty()
        return trimmedModel.startsWith("Pixel 10", ignoreCase = true) &&
            !trimmedModel.startsWith("Pixel 10a", ignoreCase = true)
    }

    private fun isTensorG6(
        socModel: String?,
        model: String?,
    ): Boolean =
        socModel?.contains("Tensor G6", ignoreCase = true) == true ||
            isPixel11(model)

    private fun isPixel11(model: String?): Boolean = model?.trim()?.startsWith("Pixel 11", ignoreCase = true) == true
}
