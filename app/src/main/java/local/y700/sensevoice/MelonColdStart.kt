package local.y700.sensevoice

/** Policy shared by the cold playback path and host-side tests. */
internal object MelonColdStart {
    fun trackUri(id:String):String?=
        if(id.matches(Regex("[1-9][0-9]{0,11}")))"melonapp://play?ctype=1&menuid=0&cid="+id else null

    fun shouldRestoreFrame(fromFrame:Boolean,melonForeground:Boolean)=fromFrame&&melonForeground

    class Proof {
        private var token:Any?=null
        private var firstAt=0L
        private var firstPosition=0L
        fun observe(
            session:Any?,matchedPlaying:Boolean,position:Long,speed:Float,updatedAt:Long,
            startedAt:Long,now:Long
        ):Boolean{
            if(session==null||!matchedPlaying||position<0||!speed.isFinite()||speed<=0f||
                updatedAt<=0||updatedAt<startedAt-250||updatedAt>now){
                token=null
                return false
            }
            val current=position+((now-updatedAt)*speed).toLong()
            if(token!=session||current<firstPosition){
                token=session;firstAt=now;firstPosition=current
                return false
            }
            return now-firstAt>=350L&&current-firstPosition>=150L
        }
    }
}
