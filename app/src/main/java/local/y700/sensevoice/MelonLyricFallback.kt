package local.y700.sensevoice

import android.content.ComponentName
import android.content.Context
import android.content.Intent

/** Use Melon's own exported player entry point; never invent a lyric or its timing. */
internal object MelonLyricFallback {
    private const val ACTION="com.iloen.melon.MELON_LYRIC_START_ACTION"
    private const val PLAYER="com.iloen.melon.MusicBrowserActivity"

    fun shouldOpen(state:LyricLogic.LookupState,nativeVisible:Boolean,attempted:Boolean,voiceActive:Boolean):Boolean=
        state in setOf(LyricLogic.LookupState.NO_SYNCED_LYRICS,LyricLogic.LookupState.HTTP_ERROR) && !nativeVisible && !attempted && !voiceActive

    fun open(context:Context):Boolean=runCatching {
        val target=ComponentName(MelonController.PACKAGE,PLAYER)
        @Suppress("DEPRECATION")
        val info=context.packageManager.getActivityInfo(target,0)
        if(!info.exported||!info.enabled||!info.applicationInfo.enabled)return@runCatching false
        context.startActivity(Intent(ACTION).apply {
            component=target
            addCategory(Intent.CATEGORY_DEFAULT)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra("activitystartactionname","player")
        })
        true
    }.getOrDefault(false)
}
