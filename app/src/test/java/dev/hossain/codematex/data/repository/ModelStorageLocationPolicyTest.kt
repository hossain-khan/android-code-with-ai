package dev.hossain.codematex.data.repository

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ModelStorageLocationPolicyTest {
    @Test
    fun `CP4A build with Tensor G5 uses internal storage`() {
        val location =
            ModelStorageLocationPolicy.resolve(
                buildId = "CP4A.260105.001",
                socModel = "Tensor G5",
                model = "Pixel 10 Pro",
            )

        assertThat(location).isEqualTo(ModelStorageLocation.INTERNAL)
    }

    @Test
    fun `CP4A build with Tensor G6 uses internal storage`() {
        val location =
            ModelStorageLocationPolicy.resolve(
                buildId = "CP4A.260305.002",
                socModel = "Tensor G6",
                model = "Pixel 11",
            )

        assertThat(location).isEqualTo(ModelStorageLocation.INTERNAL)
    }

    @Test
    fun `CD1A build with Pixel 11 uses internal storage`() {
        val location =
            ModelStorageLocationPolicy.resolve(
                buildId = "CD1A.260201.004",
                socModel = null,
                model = "Pixel 11 Pro XL",
            )

        assertThat(location).isEqualTo(ModelStorageLocation.INTERNAL)
    }

    @Test
    fun `CP4A build with Pixel 10 or Pixel 11 and missing SoC uses internal storage`() {
        assertThat(
            ModelStorageLocationPolicy.resolve(
                buildId = "CP4A.260105.001",
                socModel = null,
                model = "Pixel 10 Pro",
            ),
        ).isEqualTo(ModelStorageLocation.INTERNAL)

        assertThat(
            ModelStorageLocationPolicy.resolve(
                buildId = "CP4A.260105.001",
                socModel = "noncanonical-soc",
                model = "Pixel 11",
            ),
        ).isEqualTo(ModelStorageLocation.INTERNAL)
    }

    @Test
    fun `CP4A build excludes Pixel 10a when SoC is not Tensor G5`() {
        val location =
            ModelStorageLocationPolicy.resolve(
                buildId = "CP4A.260105.001",
                socModel = null,
                model = "Pixel 10a",
            )

        assertThat(location).isEqualTo(ModelStorageLocation.EXTERNAL)
    }

    @Test
    fun `CD1A build with non-Pixel 11 device uses external storage`() {
        val location =
            ModelStorageLocationPolicy.resolve(
                buildId = "CD1A.260201.004",
                socModel = "Tensor G5",
                model = "Pixel 10",
            )

        assertThat(location).isEqualTo(ModelStorageLocation.EXTERNAL)
    }

    @Test
    fun `CP4A build on non-Tensor G5 or G6 device uses external storage`() {
        val location =
            ModelStorageLocationPolicy.resolve(
                buildId = "CP4A.260105.001",
                socModel = "SM8650",
                model = "SM-S928U",
            )

        assertThat(location).isEqualTo(ModelStorageLocation.EXTERNAL)
    }

    @Test
    fun `other build IDs use external storage even on Tensor G5 or Pixel 11`() {
        val location =
            ModelStorageLocationPolicy.resolve(
                buildId = "AP3A.240905.015",
                socModel = "Tensor G5",
                model = "Pixel 11",
            )

        assertThat(location).isEqualTo(ModelStorageLocation.EXTERNAL)
    }

    @Test
    fun `null or blank build ID uses external storage`() {
        assertThat(
            ModelStorageLocationPolicy.resolve(
                buildId = null,
                socModel = "Tensor G5",
                model = "Pixel 10",
            ),
        ).isEqualTo(ModelStorageLocation.EXTERNAL)

        assertThat(
            ModelStorageLocationPolicy.resolve(
                buildId = "   ",
                socModel = "Tensor G6",
                model = "Pixel 11",
            ),
        ).isEqualTo(ModelStorageLocation.EXTERNAL)
    }

    @Test
    fun `non-Pixel devices default to external storage`() {
        val location =
            ModelStorageLocationPolicy.resolve(
                buildId = "UP1A.231005.007",
                socModel = "Snapdragon 8 Gen 3",
                model = "OnePlus 12",
            )

        assertThat(location).isEqualTo(ModelStorageLocation.EXTERNAL)
    }
}
