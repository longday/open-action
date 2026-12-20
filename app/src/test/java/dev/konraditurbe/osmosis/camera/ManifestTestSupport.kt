package dev.konraditurbe.osmosis.camera

internal val captures = listOf(
    "nano_45.bin",
    "nano_delete.bin",
    "xtra_13.bin",
    "xtra_delete.bin",
    "oa6_sd_3.bin",
    "oa6_internal_2.bin",
    "op3_5_starred.bin",
    "op3_9_pano.bin",
    "op3_9_stars_moved.bin",
    "op3_11_panos.bin",
    "op3_15.bin",
    "op3_29.bin",
    "op4_45.bin",
    "oa4_45.bin",
    "nano_loop_internal_37.bin",
    "nano_loop_expand.bin",
)

internal fun capture(name: String) = ManifestGoldenTest::class.java.classLoader!!
    .getResourceAsStream("manifests/$name")!!.use { it.readBytes() }

internal fun decodeBlob(raw: ByteArray) = ManifestDecoder({}).decode(ListWire.manifestBytes(raw))

internal fun listingState(log: (String) -> Unit = {}) =
    ListingState(log, ManifestDecoder(log), CameraSession.Companion::pageSizeNow, { CameraSession.debugPageForce },
        { CameraSession.debugPageSize > 0 })
