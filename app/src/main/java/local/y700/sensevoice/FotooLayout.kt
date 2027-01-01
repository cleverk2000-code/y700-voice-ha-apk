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

    /** In hybrid mode cover the native lyric window without changing its permission.
     * Prefer the existing rail. If the user moved Melon's card, center the five-line
     * card over it and clamp it to the screen. Ignore full-screen/activity bounds. */
    data class Box(val left:Int,val top:Int,val right:Int,val bottom:Int) {
        val width get()=right-left
        val height get()=bottom-top
        fun contains(b:Box)=left<=b.left&&top<=b.top&&right>=b.right&&bottom>=b.bottom
    }
    fun nativeLyricBox(screenWidth:Int,screenHeight:Int,native:Box):Box? {
        if(screenWidth<=0||screenHeight<=0)return null
        val n=Box(native.left.coerceIn(0,screenWidth),native.top.coerceIn(0,screenHeight),
            native.right.coerceIn(0,screenWidth),native.bottom.coerceIn(0,screenHeight))
        return n.takeIf{it.width>=8&&it.height>=8&&it.width<=screenWidth*.75f&&it.height<=screenHeight*.65f}
    }
    fun coverRail(screenWidth:Int,screenHeight:Int,rail:Rail,native:Box?):Box {
        val standard=Box(rail.left,rail.lyricsTop,rail.left+rail.width,rail.lyricsTop+rail.lyricsHeight)
        if(native==null||rail.lyricsHeight<=0)return standard
        val n=nativeLyricBox(screenWidth,screenHeight,native)?:return standard
        if(standard.contains(n))return standard
        val width=maxOf(standard.width,n.width).coerceAtMost(screenWidth)
        val height=maxOf(standard.height,n.height).coerceAtMost(screenHeight)
        val left=((n.left+n.right-width)/2).coerceIn(0,screenWidth-width)
        val top=((n.top+n.bottom-height)/2).coerceIn(0,screenHeight-height)
        return Box(left,top,left+width,top+height)
    }

    data class CaptionPlacement(val topPx: Int, val sizePx: Float, val heightPx: Int, val gapPx: Int)

    fun placeSizePx(dateSizePx: Float) = dateSizePx * (2f / 3f)

    fun placeTopPx(dateTop: Int, captionHeight: Int, gapPx: Int): Int? =
        (dateTop - captionHeight - gapPx).takeIf { it >= 0 }

    /** Keep the caption strictly above the date text; tighten gap and size when top space is tight. */
    fun fitAboveDate(dateTop: Int, dateSizePx: Float, measureHeight: (Float) -> Int): CaptionPlacement? {
        if (dateTop <= 0 || !dateSizePx.isFinite() || dateSizePx <= 0f) return null
        val preferredSize = placeSizePx(dateSizePx)
        if (preferredSize <= 2f) return null
        val preferredGap = (preferredSize / 7f).roundToInt().coerceAtLeast(1)
        val preferredHeight = measureHeight(preferredSize).coerceAtLeast(1)
        placeTopPx(dateTop, preferredHeight, preferredGap)?.let {
            return CaptionPlacement(it, preferredSize, preferredHeight, preferredGap)
        }
        val minGap = 1
        placeTopPx(dateTop, preferredHeight, minGap)?.let {
            return CaptionPlacement(it, preferredSize, preferredHeight, minGap)
        }
        val targetHeight = dateTop - minGap
        if (targetHeight <= 0) return null
        val minSize = minOf(preferredSize, maxOf(10f, dateSizePx * 0.42f))
        var size = (preferredSize * (targetHeight.toFloat() / preferredHeight.toFloat())).coerceIn(minSize, preferredSize)
        var height = measureHeight(size).coerceAtLeast(1)
        if (height > targetHeight && size > minSize) {
            size = (size * (targetHeight.toFloat() / height.toFloat())).coerceIn(minSize, preferredSize)
            height = measureHeight(size).coerceAtLeast(1)
        }
        val top = placeTopPx(dateTop, height, minGap) ?: return null
        return CaptionPlacement(top, size, height, minGap)
    }
}
