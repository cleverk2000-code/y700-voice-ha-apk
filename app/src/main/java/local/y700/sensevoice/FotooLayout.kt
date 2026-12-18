package local.y700.sensevoice

import kotlin.math.roundToInt

/** Screen edges shared by the bottom calendar and the two independent media windows. */
internal object FotooLayout {
    const val BASE = 1600f
    const val CALENDAR_LEFT = 1192f
    const val CALENDAR_RIGHT = 1576f
    private const val TOP = 52f
    private const val MUSIC_HEIGHT = 118f
    private const val GAP = 18f
    private const val LYRICS_HEIGHT = 350f
    const val LYRIC_SLOTS = 5
    const val CURRENT_LYRIC_SLOT = 2
    val lyricSlotWeights = listOf(0.18f, 0.18f, 0.28f, 0.18f, 0.18f)
    // Calendar (up to six rows) starts inside the existing lower 324 units.
    private const val BOTTOM_RESERVED = 324f

    data class Rail(val left: Int, val width: Int, val top: Int, val musicHeight: Int,
                    val lyricsTop: Int, val lyricsHeight: Int)

    fun rail(screenWidth: Int, screenHeight: Int, musicVisible: Boolean): Rail {
        val scale = screenWidth.coerceAtLeast(1) / BASE
        fun px(units: Float) = (units * scale).roundToInt()
        val x = px(CALENDAR_LEFT)
        val width = (px(CALENDAR_RIGHT) - x).coerceAtLeast(1)
        val top = px(TOP)
        val musicHeight = px(MUSIC_HEIGHT).coerceAtLeast(1)
        val lyricsTop = top + if (musicVisible) musicHeight + px(GAP) else 0
        val lyricsHeight = minOf(px(LYRICS_HEIGHT), screenHeight - px(BOTTOM_RESERVED + GAP) - lyricsTop)
        return Rail(x, width, top, musicHeight, if (screenHeight > 0) lyricsTop else 0,
            if (lyricsHeight >= px(90f).coerceAtLeast(1)) lyricsHeight else 0)
    }

    fun placeSizePx(dateSizePx: Float) = dateSizePx * (2f / 3f)

    fun placeTopPx(dateTop: Int, captionHeight: Int, gapPx: Int): Int? =
        (dateTop - captionHeight - gapPx).takeIf { it >= 0 }
}
