package local.y700.sensevoice

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** Lightweight local cache for validated synced lyrics and confirmed instrumentals. */
internal object LyricsDiskCache {
    private const val DIR_NAME="y700_lyrics_v1"
    private const val MAX_FILES=120
    private const val MATCH_TTL_MS=30L*24L*3600L*1000L
    private const val INSTRUMENTAL_TTL_MS=7L*24L*3600L*1000L

    data class Entry(val lines:List<LyricLine>,val instrumental:Boolean,val source:String)

    internal fun key(t:LyricTrack):String {
        val raw=LyricLogic.norm(t.title)+"|"+LyricLogic.norm(t.artist)+"|"+(t.duration/1000L)
        return MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
            .joinToString(""){"%02x".format(it)}.take(32)
    }

    fun get(c:Context,t:LyricTrack,nowMs:Long=System.currentTimeMillis()):Entry? =
        getFromDir(File(c.cacheDir,DIR_NAME),t,nowMs)

    fun put(c:Context,t:LyricTrack,lines:List<LyricLine>,instrumental:Boolean,source:String,nowMs:Long=System.currentTimeMillis()){
        putInDir(File(c.cacheDir,DIR_NAME),t,lines,instrumental,source,nowMs)
    }

    internal fun getFromDir(dir:File,t:LyricTrack,nowMs:Long=System.currentTimeMillis()):Entry? = runCatching {
        val file=File(dir,key(t)+".json")
        if(!file.isFile)return null
        val obj=JSONObject(file.readText(Charsets.UTF_8))
        val saved=obj.optLong("ts",0L)
        val inst=obj.optBoolean("instrumental",false)
        val ttl=if(inst)INSTRUMENTAL_TTL_MS else MATCH_TTL_MS
        if(saved<=0L||nowMs-saved>ttl){
            file.delete()
            return null
        }
        val arr=obj.optJSONArray("lines")
        val lines=if(arr==null)emptyList() else (0 until arr.length()).mapNotNull{i->
            val row=arr.optJSONArray(i)?:return@mapNotNull null
            val time=row.optLong(0,-1L)
            val words=row.optString(1,"")
            if(time>=0L&&words.isNotBlank())LyricLine(time,words) else null
        }
        if(!inst&&lines.size<2){
            file.delete()
            return null
        }
        file.setLastModified(nowMs)
        Entry(lines,inst,obj.optString("source","CACHE"))
    }.getOrNull()

    internal fun putInDir(dir:File,t:LyricTrack,lines:List<LyricLine>,instrumental:Boolean,source:String,nowMs:Long=System.currentTimeMillis()){
        if(!instrumental&&lines.size<2)return
        runCatching {
            dir.mkdirs()
            val arr=JSONArray()
            for(line in lines){
                arr.put(JSONArray().put(line.time).put(line.words))
            }
            val payload=JSONObject()
                .put("ts",nowMs)
                .put("instrumental",instrumental)
                .put("source",source)
                .put("lines",arr)
                .toString()
            val target=File(dir,key(t)+".json")
            val tmp=File(dir,target.name+".tmp")
            tmp.writeText(payload,Charsets.UTF_8)
            if(!tmp.renameTo(target))tmp.delete()
            val files=dir.listFiles{f->f.isFile&&f.name.endsWith(".json")}
            if(files!=null&&files.size>MAX_FILES){
                files.sortedBy{it.lastModified()}.take(files.size-MAX_FILES).forEach{it.delete()}
            }
        }
    }
}
