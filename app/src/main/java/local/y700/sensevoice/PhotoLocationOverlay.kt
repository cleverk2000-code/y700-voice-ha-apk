package local.y700.sensevoice

import android.content.Context
import android.graphics.Color
import android.os.Build
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import kotlin.math.roundToInt

/** Separate, non-interactive location text above Fotoo's own date; never redraws the date. */
internal class PhotoLocationOverlay(private val context: Context) {
    private val wm = context.getSystemService(WindowManager::class.java)
    private var view: TextView? = null
    private var shown: FotooCaption? = null

    fun update(caption: FotooCaption?) {
        if (caption == null) { hide(); return }
        val width = if (Build.VERSION.SDK_INT >= 30) wm.currentWindowMetrics.bounds.width()
            else context.resources.displayMetrics.widthPixels
        val scale = width / FotooLayout.BASE
        val leftPx = caption.anchor.left.coerceAtLeast(0)
        val available = (FotooLayout.CALENDAR_LEFT * scale).roundToInt() - leftPx - (18f * scale).roundToInt()
        if (available <= 0 || caption.anchor.top <= 0) { hide(); return }
        val text = view ?: TextView(context).apply {
            setTextColor(Color.WHITE)
            setShadowLayer(3f, 0f, 2f, Color.BLACK)
            gravity = Gravity.LEFT or Gravity.TOP
            includeFontPadding = false
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.END
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            FrameInfoOverlay.prepareImmersive(this)
        }
        val current = view?.layoutParams as? WindowManager.LayoutParams
        if (shown == caption && current != null && current.x == leftPx && current.width == available) return
        text.text = caption.label
        val widthSpec = View.MeasureSpec.makeMeasureSpec(available, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        val placement = FotooLayout.fitAboveDate(caption.anchor.top, caption.dateSizePx) { candidateSize ->
            text.setTextSize(TypedValue.COMPLEX_UNIT_PX, candidateSize)
            text.measure(widthSpec, heightSpec)
            text.measuredHeight.coerceAtLeast(1)
        } ?: run { hide(); return }
        text.setTextSize(TypedValue.COMPLEX_UNIT_PX, placement.sizePx)
        val height = placement.heightPx
        val topPx = placement.topPx
        try {
            if (current == null) {
                val lp = FrameInfoOverlay.overlayParams(available, height).apply {
                    gravity = Gravity.TOP or Gravity.LEFT
                    this.x = leftPx
                    this.y = topPx
                }
                wm.addView(text, lp)
                view = text
                FrameInfoOverlay.reassertImmersive(text)
            } else if (current.x != leftPx || current.y != topPx || current.width != available || current.height != height) {
                current.x = leftPx
                current.y = topPx
                current.width = available
                current.height = height
                wm.updateViewLayout(text, current)
            }
            shown = caption
        } catch (_: RuntimeException) { hide() }
    }

    fun hide() {
        val old = view
        view = null
        shown = null
        if (old != null) runCatching { wm.removeViewImmediate(old) }
    }
}
