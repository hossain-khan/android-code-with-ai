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
 * On Pixel 10/11 (Tensor G5/G6) devices running affected builds (`CP4A`, `CD1A`), loading
 * model buffers larger than 2 GiB from app-specific external storage can fail due to FUSE
 * filesystem limitations. Using internal storage avoids FUSE on those devices.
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
                buildId.startsWith("CD1A", ignoreCase = true) -> isPixel11(model)
                buildId.startsWith("CP4A", ignoreCase = true) -> isTensorG5(socModel) || isTensorG6(socModel)
                else -> false
            }

        return if (useInternalStorage) {
            ModelStorageLocation.INTERNAL
        } else {
            ModelStorageLocation.EXTERNAL
        }
    }

    private fun isTensorG5(socModel: String?): Boolean = socModel?.contains("Tensor G5", ignoreCase = true) == true

    private fun isTensorG6(socModel: String?): Boolean = socModel?.contains("Tensor G6", ignoreCase = true) == true

    private fun isPixel11(model: String?): Boolean = model?.trim()?.startsWith("Pixel 11", ignoreCase = true) == true
}
