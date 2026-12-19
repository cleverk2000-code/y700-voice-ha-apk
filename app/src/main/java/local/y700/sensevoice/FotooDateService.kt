package local.y700.sensevoice

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.view.WindowManager
import android.view.accessibility.AccessibilityWindowInfo
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.util.function.Consumer
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

internal data class FotooCaption(val label: String, val anchor: Rect, val dateSizePx: Float)

/** Read Fotoo's visible taken-time view and handle only a pending user's Melon play confirmation. */
class FotooDateService : AccessibilityService() {
    companion object {
        internal const val SHOW_KEY = "frame_photo_location_show"
        private const val PACKAGE = "com.bo.fotoo"
        private const val DATE_ID = "com.bo.fotoo:id/tv_photo_time_taken"
        private const val QUERY_EVERY_MS = 12_000L
        @Volatile private var active: FotooDateService? = null
        @Volatile internal var caption: FotooCaption? = null
            private set
        internal fun refresh() { active?.readFotooDate() }
        /** Geometry only: no native lyric text, no clicks, no permission changes. */
        internal fun lyricOverlayContext():FotooDateService?=active
        /** A real focused application window can outlive a missing/stale UsageEvents transition. */
        internal fun focusedAppPackage():String?=active?.findFocusedApp()
        internal fun nativeLyricBounds(screenWidth:Int,screenHeight:Int):FotooLayout.Box?=
            active?.findNativeLyrics(screenWidth,screenHeight)
        internal fun checkMelonPlaybackPrompt(expires:Long,accepted:AtomicBoolean,stillPending:()->Boolean) {
            val s=active?:return
            s.main.post {
                if(active===s&&!accepted.get()&&SystemClock.elapsedRealtime()<expires&&stillPending()&&
                    runCatching{s.confirmMelonPlaybackPrompt(stillPending)}.getOrDefault(false)){
                    accepted.set(true)
                }
            }
        }
        /** Explicit motion night schedule only; do not attempt an unsecured/keyguard bypass. */
        internal fun requestNightScreenOff():Boolean {
            if(Build.VERSION.SDK_INT<28)return false
            return runCatching{active?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN)==true}.getOrDefault(false)
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private val scheduledRead = Runnable { readFotooDate() }
    private val em = Paint().apply { textSize = 100f }
    private var text: String? = null
    private var bounds = Rect()
    private var originalBounds = Rect()
    private var dateSizePx = 0f
    private var name: String? = null
    private var queriedAt = 0L
    private var lastRange = -1
    private var generation = 0L

    override fun onServiceConnected() {
        active = this
        runCatching {
            val config=serviceInfo
            if(config.flags and AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS==0) {
                config.flags=config.flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
                serviceInfo=config
            }
        }
    }
    @Suppress("DEPRECATION")
    private fun windowPackage(window:AccessibilityWindowInfo):String? {
        val root=window.root?:return null
        return try{root.packageName?.toString()}finally{root.recycle()}
    }
    private fun findFocusedApp():String? {
        if(active!==this)return null
        return runCatching {
            // Reject non-application overlays and ambiguous active windows. Do not use rootInActiveWindow
            // because it can be a small floating control, a modal system window or a lyric mask.
            windows.firstOrNull{it.type==AccessibilityWindowInfo.TYPE_APPLICATION&&it.isFocused}
                ?.let(::windowPackage)
        }.getOrNull()
    }
    @Suppress("DEPRECATION")
    private fun confirmMelonPlaybackPrompt(stillPending:()->Boolean):Boolean {
        val keyguard=getSystemService(android.app.KeyguardManager::class.java)
        if(keyguard.isKeyguardLocked)return false
        val root=rootInActiveWindow?:return false
        val matches=mutableListOf<AccessibilityNodeInfo>()
        fun exact(node:AccessibilityNodeInfo,word:String)=
            node.isVisibleToUser && node.windowId==root.windowId &&
                node.packageName?.toString()==MelonColdStart.PLAYER_PACKAGE &&
                (node.text?.toString()?.trim()==word||node.contentDescription?.toString()?.trim()==word)
        fun find(word:String):AccessibilityNodeInfo? {
            val nodes=root.findAccessibilityNodeInfosByText(word).orEmpty()
            matches+=nodes
            return nodes.filter{exact(it,word)}.singleOrNull()
        }
        fun bounds(node:AccessibilityNodeInfo)=Rect().also(node::getBoundsInScreen)
        fun label(node:AccessibilityNodeInfo,word:String)=
            if(node.text?.toString()?.trim()==word)word else node.contentDescription?.toString()
        try {
            val pkg=root.packageName?.toString()
            if(pkg!=MelonColdStart.PLAYER_PACKAGE)return false
            val title=find(MelonColdStart.PROMPT_TITLE)?:return false
            val body=find(MelonColdStart.PROMPT_TEXT)?:return false
            val cancel=find(MelonColdStart.PROMPT_CANCEL)?:return false
            val confirm=find(MelonColdStart.PROMPT_CONFIRM)?:return false
            if(!MelonColdStart.playbackConfirmation(pkg,label(title,MelonColdStart.PROMPT_TITLE),
                    label(body,MelonColdStart.PROMPT_TEXT),label(cancel,MelonColdStart.PROMPT_CANCEL),
                    label(confirm,MelonColdStart.PROMPT_CONFIRM)))return false
            val header=bounds(title)
            val message=bounds(body)
            val left=bounds(cancel)
            val right=bounds(confirm)
            if(header.isEmpty||message.isEmpty||left.isEmpty||right.isEmpty||
                header.centerY()>=message.centerY()||message.centerY()>=minOf(left.centerY(),right.centerY())||
                left.centerX()>=right.centerX()||!confirm.isEnabled||!cancel.isEnabled)return false
            if(!stillPending())return false
            if(confirm.isClickable)return confirm.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            val parent=confirm.parent?:return false
            return try {
                val box=bounds(parent)
                parent.windowId==root.windowId && parent.packageName?.toString()==pkg &&
                    parent.isEnabled&&parent.isVisibleToUser&&parent.isClickable&&
                    box.contains(right.centerX(),right.centerY())&&!box.contains(left.centerX(),left.centerY())&&
                    !box.contains(message.centerX(),message.centerY())&&stillPending()&&
                    parent.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            } finally { parent.recycle() }
        } finally {
            matches.forEach{it.recycle()}
            root.recycle()
        }
    }
    private fun findNativeLyrics(screenWidth:Int,screenHeight:Int):FotooLayout.Box? {
        if(active!==this||screenWidth<=0||screenHeight<=0)return null
        return runCatching {
            // Only consider small, visible Melon interactive windows during LRC drawing in Fotoo.
            // Windows are inspected solely for their package name and screen rectangle.
            windows.asSequence().filter{it.type==AccessibilityWindowInfo.TYPE_SYSTEM||it.type==AccessibilityWindowInfo.TYPE_APPLICATION}
                .mapNotNull { window ->
                    val r=Rect().also{window.getBoundsInScreen(it)}
                    val box=FotooLayout.nativeLyricBox(screenWidth,screenHeight,
                        FotooLayout.Box(r.left,r.top,r.right,r.bottom))?:return@mapNotNull null
                    if(window.isFocused&&window.type==AccessibilityWindowInfo.TYPE_APPLICATION)return@mapNotNull null
                    val explicitTitle=window.title?.toString().orEmpty().let {
                        it.startsWith(MelonController.PACKAGE+"/")&&
                            ("lyric" in it.lowercase(java.util.Locale.ROOT))
                    }
                    if(windowPackage(window)==MelonController.PACKAGE||explicitTitle)box else null
                }.maxByOrNull{it.width.toLong()*it.height}
        }.getOrNull()
    }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.packageName?.toString() != PACKAGE) return
        // Coalesce simultaneous slideshow transitions; the regular overlay tick is also a fallback.
        main.removeCallbacks(scheduledRead)
        main.postDelayed(scheduledRead, 60)
    }
    override fun onInterrupt() { clear() }
    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        if (active === this) { clear(); active = null }
        super.onDestroy()
    }

    private fun clear() {
        if (text != null) generation++
        text = null
        name = null
        bounds.setEmpty()
        originalBounds.setEmpty()
        dateSizePx = 0f
        queriedAt = 0L
        caption = null
    }

    private fun publish() {
        val label = name
        caption = if (label.isNullOrBlank() || bounds.isEmpty || dateSizePx <= 0) null
            else FotooCaption(label, Rect(bounds), dateSizePx)
    }

    private fun readFotooDate() {
        if (active !== this) return
        if (!PhotoFrameController.enabled(this) || !prefs(this).getBoolean(SHOW_KEY, true)) { clear(); return }
        val root = runCatching { rootInActiveWindow }.getOrNull()
        if (root == null || root.packageName?.toString() != PACKAGE) { clear(); return }
        val node = runCatching { root.findAccessibilityNodeInfosByViewId(DATE_ID) }.getOrNull()
            ?.firstOrNull { it.viewIdResourceName == DATE_ID && it.isVisibleToUser &&
                it.packageName?.toString() == PACKAGE && !it.text.isNullOrBlank() }
        val raw = node?.text?.toString()
        val date = raw?.trim()
        if (node == null || raw == null || date.isNullOrBlank() || raw.length > 100) { clear(); return }
        val rect = Rect().also { node.getBoundsInScreen(it) }
        if (rect.isEmpty) { clear(); return }
        // One NodeInfo can enclose the full-width text view. The character boxes, when provided
        // by Fotoo's TextView, locate the actual glyph line and approximate its true font size.
        val range = FotooLocationDb.matchMinutes(this)
        val changed = text != date || lastRange != range
        lastRange = range
        if (changed) { text = date; name = null; caption = null; generation++; queriedAt = 0L }
        if (changed || originalBounds != rect) {
            originalBounds = rect
            val (anchored, size) = anchor(node, raw, rect)
            bounds = anchored
            dateSizePx = size
            publish()
        }
        val now = SystemClock.elapsedRealtime()
        if (queriedAt != 0L && now - queriedAt < QUERY_EVERY_MS) return
        queriedAt = now
        val current = generation
        FotooLocationDb.lookup(this, date, Consumer { found ->
            if (active !== this || current != generation || text != date) return@Consumer
            name = found
            publish()
        })
    }

    @Suppress("DEPRECATION")
    private fun anchor(node: AccessibilityNodeInfo, raw: String, rect: Rect): Pair<Rect, Float> {
        val key = AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_KEY
        val extra = runCatching {
            val args = Bundle().apply {
                putInt(AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_ARG_START_INDEX, 0)
                putInt(AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_ARG_LENGTH, raw.length)
            }
            if (node.refreshWithExtraData(key, args)) node.extras.getParcelableArray(key) else null
        }.getOrNull()
        val digits = ArrayList<Float>()
        val extent = RectF()
        if (extra != null) for (i in 0 until minOf(extra.size, raw.length)) {
            val box = extra[i] as? RectF ?: continue
            if (box.isEmpty || raw[i].isWhitespace()) continue
            if (!box.left.isFinite() || !box.top.isFinite() || !box.right.isFinite() || !box.bottom.isFinite()) continue
            extent.union(box)
            if (raw[i] in '0'..'9') {
                val expected = em.measureText(raw.substring(i, i + 1))
                if (expected > 0) digits.add(100f * box.width() / expected)
            }
        }
        val heightHint = rect.height() * 0.82f
        if (extent.isEmpty) return rect to heightHint
        val actual = Rect(extent.left.roundToInt(), extent.top.roundToInt(),
            extent.right.roundToInt(), extent.bottom.roundToInt())
        val estimated = if (digits.size >= 3) digits.sorted()[digits.size / 2]
            else extent.height() * 0.82f
        if (estimated < 3f || !estimated.isFinite() || !Rect.intersects(rect, actual)) return rect to heightHint
        return actual to minOf(estimated, rect.height().toFloat())
    }
}
