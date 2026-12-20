package dev.konraditurbe.osmosis.rsdk

/** Fan out once to the links captured by the UI, never to later replacements. */
internal object RecordingGroup {
    data class Target(val name: String, val key: CameraLinks.Key?)
    enum class Outcome { QUEUED, UNAVAILABLE, MODE, NOT_QUEUED }

    fun <T> enqueue(
        links: CameraLinks<T>, targets: List<Target>, start: Boolean, send: (T, Boolean) -> Boolean,
        onError: (Throwable) -> Unit = {},
    ): List<Pair<String, Outcome>> = targets.map { target ->
        val link = links.ready(target.key)
        val outcome = when {
            link == null -> Outcome.UNAVAILABLE
            // Deliberately exclude photo, mixed/unknown modes and stale numeric hints when text is present.
            !(link.text?.name?.equals("VIDEO", ignoreCase = true)
                ?: (link.numeric?.mode == ShootingMode.VIDEO.wireId)) -> Outcome.MODE
            runCatching { link.dispatchRecording(start, send) }.onFailure(onError).getOrDefault(false) -> Outcome.QUEUED
            else -> Outcome.NOT_QUEUED
        }
        target.name to outcome
    }
}
