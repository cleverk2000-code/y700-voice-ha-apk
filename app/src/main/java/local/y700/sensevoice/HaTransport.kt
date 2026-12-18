package local.y700.sensevoice

import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

internal class HaTransport(private val client:OkHttpClient,private val origin:String,private val token:String,
                           private val active:()->Boolean={true},private val track:(Call?)->Unit={}){
    private fun json(path:String,body:JSONObject?=null):String{
        check(active())
        val request=Request.Builder().url(origin+path).header("Authorization","Bearer "+token)
        if(body!=null)request.post(body.toString().toRequestBody("application/json".toMediaType()))
        val call=client.newCall(request.build())
        track(call)
        try{
            check(active())
            return call.execute().use{check(it.isSuccessful){"HA HTTP "+it.code};it.body?.string().orEmpty()}
        }finally{track(null)}
    }
    fun power(group:HaGroup):HaBatchResult{
        val ids=group.ids.filter{it.matches(Regex("[a-z_]+\\.[a-z0-9_]+"))&&it.substringBefore('.') in HaIntent.safeDomains}
        val wanted=ids.toHashSet()
        return HaBatch.run(ids,group.available,group.on,active,{Thread.sleep(it)},{id,on->
            val domain=id.substringBefore('.')
            json("/api/services/"+domain+"/"+(if(on)"turn_on" else "turn_off"),JSONObject().put("entity_id",id))
        },{
            val values=JSONArray(json("/api/states"))
            buildMap{
                for(i in 0 until values.length()){
                    val row=values.optJSONObject(i)?:continue
                    val entity=row.optString("entity_id")
                    if(entity in wanted)put(entity,row.optString("state"))
                }
            }
        })
    }
    fun converse(text:String):JSONObject{
        val body=JSONObject().put("text",text).put("language","ko").put("agent_id","conversation.home_assistant")
        return JSONObject(json("/api/conversation/process",body)).optJSONObject("response")?:error("HA 응답 오류")
    }
}
