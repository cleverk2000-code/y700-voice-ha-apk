package local.y700.sensevoice

import android.content.Context
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import android.os.SystemClock
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.*
import java.time.*
import java.util.Locale
import java.util.concurrent.TimeUnit

internal data class ForecastDay(val date:LocalDate,val condition:String,val high:String,val low:String,val precipitationProbability:String="—")
internal data class FrameWeather(val condition:String,val temperature:String,val days:List<ForecastDay>,val updated:Long,val forecastOk:Boolean)

internal class FrameWeatherSource(private val context:Context, callSeconds:Long=20){
    private val client=OkHttpClient.Builder().connectTimeout(8,TimeUnit.SECONDS).readTimeout(12,TimeUnit.SECONDS)
        .callTimeout(callSeconds,TimeUnit.SECONDS).followRedirects(false).followSslRedirects(false).build()
    private data class HomeLocation(val origin:String,val lat:Double,val lon:Double,val checkedAt:Long)
    private var home:HomeLocation?=null
    private fun get(req:Request):String=client.newCall(req).execute().use{
        check(it.isSuccessful){"Weather HTTP "+it.code}
        it.body?.string()?:error("Weather response missing")
    }
    private fun number(obj:JSONObject,key:String):String{
        val n=obj.optDouble(key,Double.NaN)
        return if(n.isFinite())String.format(Locale.US,"%.1f",n).removeSuffix(".0") else "—"
    }
    fun load():FrameWeather{
        val p=prefs(context)
        val origin=remoteUrl(p.getString("remote_url",DEFAULT_HA_URL)?:DEFAULT_HA_URL)?:error("HA 주소 확인")
        val token=AuthVault.get(context,origin)?:error("HA 인증 필요")
        fun request(path:String)=Request.Builder().url(origin+path).header("Authorization","Bearer "+token)
        if(p.getBoolean("frame_open_meteo",true)){
            try{
                val location=location(origin){path->request(path).build()}
                return openMeteo(location)
            }catch(_:Exception){
                // The existing HA source is a fallback, never manufacture missing precipitation.
            }
        }
        return loadHa(p){path->request(path)}
    }
    private fun location(origin:String,request:(String)->Request):HomeLocation{
        val now=SystemClock.elapsedRealtime()
        val cached=home?.takeIf{it.origin==origin}
        if(cached!=null&&now-cached.checkedAt<3600000L)return cached
        try{
            val config=JSONObject(get(request("/api/config")))
            val lat=config.optDouble("latitude",Double.NaN)
            val lon=config.optDouble("longitude",Double.NaN)
            require(lat.isFinite()&&lat in -90.0..90.0&&lon.isFinite()&&lon in -180.0..180.0){"HA 위치 확인"}
            // Only neighborhood-level coordinates are sent to the forecast provider.
            val location=HomeLocation(origin,OpenMeteoForecast.roundCoordinate(lat),OpenMeteoForecast.roundCoordinate(lon),now)
            home=location
            return location
        }catch(e:Exception){
            // A temporary HA outage should not prevent independent weather refreshes.
            return cached?:throw e
        }
    }
    private fun openMeteo(location:HomeLocation):FrameWeather{
        // Separate unauthenticated request: never forward HA credentials to the provider.
        val url="https://api.open-meteo.com/v1/forecast".toHttpUrl().newBuilder()
            .addQueryParameter("latitude",location.lat.toString())
            .addQueryParameter("longitude",location.lon.toString())
            .addQueryParameter("current","temperature_2m,weather_code,is_day")
            .addQueryParameter("daily","weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max")
            .addQueryParameter("temperature_unit","celsius")
            .addQueryParameter("timezone",ZoneId.systemDefault().id)
            .addQueryParameter("forecast_days","6").build()
        val data=JSONObject(get(Request.Builder().url(url).build()))
        return OpenMeteoForecast.parse(data,LocalDate.now())
    }
    private fun loadHa(p:android.content.SharedPreferences,request:(String)->Request.Builder):FrameWeather{
        val chosen=p.getString("frame_weather_entity","")?.trim().orEmpty()
        val entity=if(chosen.isNotBlank()){
            require(Regex("weather\\.[a-z0-9_]+").matches(chosen)){"날씨 엔티티 확인"}
            JSONObject(get(request("/api/states/"+chosen).build()))
        }else{
            val states=JSONArray(get(request("/api/states").build()))
            val options=(0 until states.length()).mapNotNull{states.optJSONObject(it)}.filter{
                it.optString("entity_id").startsWith("weather.")&&it.optString("state") !in listOf("unknown","unavailable")
            }
            options.sortedByDescending{
                val id=it.optString("entity_id")
                (if((it.optJSONObject("attributes")?.optInt("supported_features",0)?:0) and 1 != 0)10 else 0)+
                (if(id=="weather.home"||id=="weather.forecast_home")2 else 0)
            }.firstOrNull()?:error("HA 날씨 엔티티 없음")
        }
        val id=entity.getString("entity_id")
        val a=entity.optJSONObject("attributes")?:JSONObject()
        val condition=entity.optString("state","unknown")
        check(condition !in listOf("unknown","unavailable")){"날씨 사용 불가"}
        val unit=a.optString("temperature_unit","°C")
        val temp=number(a,"temperature")
        val days=mutableListOf<ForecastDay>()
        val forecastOk=try{
            val body=JSONObject().put("entity_id",id).put("type","daily").toString().toRequestBody("application/json".toMediaType())
            val response=JSONObject(get(request("/api/services/weather/get_forecasts?return_response").post(body).build()))
            val f=response.optJSONObject("service_response")?.optJSONObject(id)?.optJSONArray("forecast")?:error("일별 예보 없음")
            val today=LocalDate.now()
            for(i in 0 until f.length()){
                val v=f.optJSONObject(i)?:continue
                val raw=v.optString("datetime")
                val date=try{OffsetDateTime.parse(raw).atZoneSameInstant(ZoneId.systemDefault()).toLocalDate()}
                    catch(_:Exception){try{LocalDate.parse(raw.take(10))}catch(_:Exception){continue}}
                if(date.isBefore(today)||date.isAfter(today.plusDays(5)))continue
                if(days.any{it.date==date})continue
                fun degree(key:String)=number(v,key).let{if(it=="—")it else it+"°"}
                val probability=v.optDouble("precipitation_probability",Double.NaN)
                val pop=if(probability.isFinite()&&probability in 0.0..100.0)String.format(Locale.US,"%.0f%%",probability) else "—"
                days.add(ForecastDay(date,v.optString("condition","unknown"),degree("temperature"),degree("templow"),pop))
            }
            days.isNotEmpty()
        }catch(_:Exception){false}
        return FrameWeather(condition,if(temp=="—")temp else temp+unit,
            days.sortedBy{it.date},System.currentTimeMillis(),forecastOk)
    }
    fun close(){client.dispatcher.cancelAll();client.dispatcher.executorService.shutdown();client.connectionPool.evictAll()}
}
