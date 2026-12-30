package io.longday.openaction.core

internal enum class Appearance(val key: String) {
    SYSTEM("system"), LIGHT("light"), DARK("dark");

    fun dark(systemDark: Boolean) = when (this) {
        SYSTEM -> systemDark
        LIGHT -> false
        DARK -> true
    }

    companion object {
        fun parse(key: String?) = entries.firstOrNull { it.key == key } ?: SYSTEM
    }
}

/** Independently authored dashboard colors. Text pairs are contrast-tested. */
internal data class DashboardPalette(
    val background: Int, val panel: Int, val selected: Int, val recording: Int,
    val ink: Int, val muted: Int, val stale: Int, val warning: Int, val blue: Int,
    val connected: Int, val onConnected: Int,
    val onBlue: Int, val shutter: Int, val shutterGap: Int, val shutterRing: Int, val ripple: Int,
) {
    companion object {
        fun forMode(dark: Boolean) = if (dark) DashboardPalette(
            0xff0f1218.toInt(), 0xff1a1e27.toInt(), 0xff273753.toInt(), 0xff592828.toInt(),
            0xfff2f5fc.toInt(), 0xffbbc4d5.toInt(), 0xff838c9d.toInt(), 0xffffaa91.toInt(), 0xff9ec0ff.toInt(),
            0xff153e34.toInt(), 0xff76ebbd.toInt(),
            0xff10141c.toInt(), 0xffff4545.toInt(), 0xff0f1218.toInt(), 0xfff2f5fc.toInt(), 0x25ffffff,
        ) else DashboardPalette(
            0xfff4f7fc.toInt(), 0xffffffff.toInt(), 0xffe0ebff.toInt(), 0xffffe2de.toInt(),
            0xff191f2a.toInt(), 0xff4c5669.toInt(), 0xff667080.toInt(), 0xff9a302b.toInt(), 0xff2454aa.toInt(),
            0xffd7f6e8.toInt(), 0xff006343.toInt(),
            0xffffffff.toInt(), 0xffff4545.toInt(), 0xff191f2a.toInt(), 0xff818b9a.toInt(), 0x22000000,
        )
    }
}
