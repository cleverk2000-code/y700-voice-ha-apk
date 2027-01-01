package local.y700.sensevoice

import okhttp3.*
import org.json.JSONObject
import org.json.JSONArray
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Read only, no service calls. Never use names of unexposed entities. */
internal class HaNameCatalog(private val client:OkHttpClient){
    @Volatile private var socket:WebSocket?=null
    fun cancel(){socket?.cancel()}
    fun fetch(origin:String,token:String):List<NamedTarget>{
        val done=CountDownLatch(1)
        val results=HashMap<Int,Any>()
        val detailsReady=CountDownLatch(1)
        val details=java.util.concurrent.atomic.AtomicReference<JSONObject>()
        var failure:String?=null
        var names:List<NamedTarget>?=null
        val ws=client.newWebSocket(Request.Builder().url(origin.replaceFirst("https://","wss://")+"/api/websocket").build(),object:WebSocketListener(){
            override fun onMessage(webSocket:WebSocket,text:String){
                try{
                    val obj=JSONObject(text)
                    when(obj.optString("type")){
                        "auth_required"->webSocket.send(JSONObject().put("type","auth").put("access_token",token).toString())
                        "auth_invalid"->error("HA 이름 조회 인증 실패")
                        "auth_ok"->{
                            listOf("homeassistant/expose_entity/list","get_states","config/area_registry/list","config/entity_registry/list","config/device_registry/list").forEachIndexed{i,t->webSocket.send(JSONObject().put("id",i+1).put("type",t).toString())}
                        }
                        "result"->{
                            val id=obj.optInt("id")
                            if(id==6){
                                if(obj.optBoolean("success"))details.set(obj.optJSONObject("result"))
                                detailsReady.countDown()
                                return
                            }
                            if(id !in 1..5)return
                            check(obj.optBoolean("success")){"HA 이름 목록 조회 실패"}
                            results[id]=obj.get("result")
                            if(id==1){
                                // The compact registry omits aliases. Pipeline one optional
                                // bulk read with the other requests, scoped to Assist.
                                val raw=results[1] as JSONObject
                                val ex=raw.optJSONObject("exposed_entities")?:raw
                                val ids=JSONArray()
                                val keys=ex.keys()
                                while(keys.hasNext()){
                                    val key=keys.next()
                                    if(ex.optJSONObject(key)?.optBoolean("conversation")==true)ids.put(key)
                                }
                                if(ids.length()==0||!webSocket.send(JSONObject().put("id",6)
                                    .put("type","config/entity_registry/get_entries").put("entity_ids",ids).toString()))
                                    detailsReady.countDown()
                            }
                            if(results.size==5){
                                names=parse(results[1] as JSONObject,results[2] as JSONArray,results[3] as JSONArray,results[4] as JSONArray,results[5] as JSONArray)
                                done.countDown()
                            }
                        }
                    }
                }catch(e:Exception){failure=e.message?:"HA 이름 조회 오류";done.countDown()}
            }
            override fun onFailure(webSocket:WebSocket,t:Throwable,response:Response?){failure="HA 이름 조회 연결 실패";done.countDown()}
            override fun onClosed(webSocket:WebSocket,code:Int,reason:String){done.countDown()}
        })
        socket=ws
        try{
            check(done.await(8,TimeUnit.SECONDS)){"HA 이름 조회 시간 초과"}
            val base=names?:error(failure?:"HA 이름 목록 없음")
            detailsReady.await(350,TimeUnit.MILLISECONDS)
            val extra=details.get()
            val targets=if(extra==null)base else base.map{t->
                val row=extra.optJSONObject(t.id)
                if(row==null||row.optString("entity_id",t.id)!=t.id)t
                else t.copy(aliases=(t.aliases+aliases(row)).distinct())
            }
            android.util.Log.i("Y700HaRoute","catalog="+targets.size+" bulk="+(extra!=null)+
                " aliased="+targets.count{it.aliases.isNotEmpty()})
            return targets
        }finally{socket=null;ws.cancel()}
    }
    companion object{
        private fun objects(a:JSONArray)= (0 until a.length()).mapNotNull{a.optJSONObject(it)}
        private fun aliases(o:JSONObject?):List<String>{
            val a=o?.optJSONArray("aliases")?:return emptyList()
            return (0 until a.length()).map{a.optString(it)}.filter{it.isNotBlank()}
        }
        fun parse(exposure:JSONObject,states:JSONArray,areas:JSONArray,registry:JSONArray,devices:JSONArray):List<NamedTarget>{
            val ex=exposure.optJSONObject("exposed_entities")?:exposure
            val reg=objects(registry).associateBy{it.optString("entity_id")}
            val dev=objects(devices).associateBy{it.optString("id")}
            val activeAreas=HashSet<String>()
            val entities=objects(states).mapNotNull{s->
                val id=s.optString("entity_id")
                if(!ex.optJSONObject(id).let{it?.optBoolean("conversation",false)==true})return@mapNotNull null
                val r=reg[id]
                val area=r?.optString("area_id","")?.takeUnless{it.isBlank()||it=="null"}?:dev[r?.optString("device_id","")?:""]?.optString("area_id","")
                if(!area.isNullOrBlank()&&area!="null")activeAreas.add(area)
                val name=s.optJSONObject("attributes")?.optString("friendly_name","")?.takeIf{it.isNotBlank()}?:return@mapNotNull null
                NamedTarget(id,name,id.substringBefore('.'),aliases(r),area?.takeUnless{it.isBlank()||it=="null"},s.optString("state") !in setOf("unavailable","unknown",""),r?.optString("original_name")?.takeIf{it.isNotBlank()&&it!="null"})
            }
            return entities+objects(areas).mapNotNull{a->
                val id=a.optString("area_id");val name=a.optString("name")
                if(id.isNotBlank()&&name.isNotBlank())NamedTarget("area:"+id,name,"area",aliases(a),id) else null
            }
        }
    }
}
