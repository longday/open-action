package io.longday.openaction.update

/** A version such as "0.2.0" or "v0.2.0-review.1", ordered as in Semantic Versioning. */
internal class AppVersion private constructor(private val numbers: List<Int>, private val preview: List<String>) : Comparable<AppVersion> {
    override fun compareTo(other: AppVersion): Int {
        for ((mine, theirs) in numbers.zip(other.numbers)) if (mine != theirs) return mine.compareTo(theirs)
        // A finished version is newer than its previews.
        if (preview.isEmpty() || other.preview.isEmpty()) return other.preview.size.compareTo(preview.size)
        for ((mine, theirs) in preview.zip(other.preview)) {
            if (mine == theirs) continue
            val a = mine.toIntOrNull()
            val b = theirs.toIntOrNull()
            return when {
                a != null && b != null -> a.compareTo(b)
                a != null -> -1
                b != null -> 1
                else -> mine.compareTo(theirs)
            }
        }
        return preview.size.compareTo(other.preview.size)
    }

    companion object {
        private val FORMAT = Regex("""v?(\d{1,9})\.(\d{1,9})\.(\d{1,9})(?:-([0-9A-Za-z.-]+))?""")

        fun parse(text: String): AppVersion? = FORMAT.matchEntire(text)?.destructured?.let { (major, minor, patch, preview) ->
            AppVersion(listOf(major, minor, patch).map(String::toInt), preview.split('.').filter(String::isNotEmpty))
        }
    }
}
