package local.y700.sensevoice

internal object PersonPresenceLogic {
    const val ENABLED = "motion_google_person_hold"
    const val DEFAULT_ENABLED = true
    const val INTERVAL_MS = 4000L
    const val THRESHOLD = .65f

    fun maySample(enabled:Boolean, interactive:Boolean, eligible:Boolean, quiet:Boolean, voiceBusy:Boolean) =
        enabled && interactive && eligible && !quiet && !voiceBusy

    fun mayHold(score:Float, ageMs:Long, enabled:Boolean, interactive:Boolean, eligible:Boolean,
                quiet:Boolean, voiceBusy:Boolean) =
        score.isFinite() && score >= THRESHOLD && ageMs in 0L..2000L &&
            maySample(enabled,interactive,eligible,quiet,voiceBusy)

    fun legacyHandlesMotion(googleEnabled:Boolean, interactive:Boolean) = !googleEnabled || !interactive

    fun uprightRotation(sensor:Int, display:Int, front:Boolean) =
        ((sensor + (if(front) display else -display)) % 360 + 360) % 360

    // Map normalized upright coordinates back into the original Y plane.
    // Mirror is a preview-only property, so inference sees the real scene.
    fun grayIndex(x:Double,y:Double,width:Int,height:Int,rotation:Int):Int {
        val u=when(rotation){90->y;180->1.0-x;270->1.0-y;else->x}
        val v=when(rotation){90->1.0-x;180->1.0-y;270->x;else->y}
        return (v*height).toInt().coerceIn(0,height-1)*width+(u*width).toInt().coerceIn(0,width-1)
    }
}
