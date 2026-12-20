package local.y700.sensevoice

internal object FotooOverlayPolicy {
    const val DIRECT_KEY="overlay_on_direct_fotoo"

    fun enabled(masterPaused:Boolean,frameEnabled:Boolean,directEnabled:Boolean)=
        !masterPaused&&(frameEnabled||directEnabled)

    // The direct route never launches an activity and needs the existing accessibility observer.
    fun hasOwner(frame:Boolean,accessibility:Boolean)=frame||accessibility

    fun foreground(focused:String?,activeFotoo:Boolean,usageApp:String?,fotoo:String)=
        focused?:if(activeFotoo)fotoo else usageApp
}
