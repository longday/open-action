package dev.konraditurbe.osmosis.core

/** Unknown and duplicate stored IDs must not hide or repeat existing cards. */
internal object SavedCameraOrder {
    fun apply(entries: List<SavedCameras.Entry>, encoded: String): List<SavedCameras.Entry> {
        val byId = entries.associateBy { it.mac }
        val explicit = encoded.split(',').distinct().mapNotNull(byId::get)
        val seen = explicit.mapTo(hashSetOf()) { it.mac }
        return explicit + entries.filter { seen.add(it.mac) }
    }

    fun move(ids: List<String>, id: String, delta: Int): List<String>? {
        if (delta != -1 && delta != 1) return null
        val from = ids.indexOf(id)
        if (from < 0 || from + delta !in ids.indices) return null
        return ids.toMutableList().apply { add(from + delta, removeAt(from)) }
    }
}
