package local.y700.sensevoice

import org.json.JSONObject
import org.json.JSONArray
import java.time.LocalDate
import java.util.Locale
import kotlin.math.round

/** Maps WMO codes onto the existing HA-style icon vocabulary. No layout changes. */
internal object OpenMeteoForecast{
    fun roundCoordinate(value:Double)=round(value*100.0)/100.0
    fun condition(code:Int,isDay:Boolean=true):String=when(code){
        0->if(isDay)"sunny" else "clear-night"
        1,2->"partlycloudy"
        3->"cloudy"
        45,48->"fog"
        51,53,55,56,57,61,63,66,67,80,81->"rainy"
        65,82->"pouring"
        71,73,75,77,85,86->"snowy"
        95,96,99->"lightning-rainy"
        else->"unknown"
    }
    private fun degree(n:Double,unit:String):String=
        if(n.isFinite())String.format(Locale.US,"%.1f",n).removeSuffix(".0")+unit else "—"
    private fun probability(n:Double):String=
        if(n.isFinite()&&n in 0.0..100.0)String.format(Locale.US,"%.0f%%",n) else "—"
    fun parse(root:JSONObject,today:LocalDate):FrameWeather{
        val current=root.getJSONObject("current")
        val nowTemp=degree(current.optDouble("temperature_2m",Double.NaN),"°C")
        val nowCondition=condition(current.optInt("weather_code",-1),current.optInt("is_day",1)!=0)
        require(nowTemp!="—"&&nowCondition!="unknown"){"현재 날씨 없음"}
        val daily=root.getJSONObject("daily")
        val dates=daily.getJSONArray("time")
        val codes=daily.getJSONArray("weather_code")
        val highs=daily.getJSONArray("temperature_2m_max")
        val lows=daily.getJSONArray("temperature_2m_min")
        val pops=daily.optJSONArray("precipitation_probability_max")?:JSONArray()
        val days=mutableListOf<ForecastDay>()
        for(i in 0 until dates.length()){
            val date=try{LocalDate.parse(dates.optString(i))}catch(_:Exception){continue}
            if(date.isBefore(today)||date.isAfter(today.plusDays(5))||days.any{it.date==date})continue
            days.add(ForecastDay(date,condition(codes.optInt(i,-1)),
                degree(highs.optDouble(i,Double.NaN),"°"),degree(lows.optDouble(i,Double.NaN),"°"),
                probability(pops.optDouble(i,Double.NaN))))
        }
        require(days.size==6&&days.all{it.condition!="unknown"&&it.high!="—"&&it.low!="—"}){"6일 예보 부족"}
        // A missing probability remains missing; 0% is an actual valid forecast.
        return FrameWeather(nowCondition,nowTemp,days.sortedBy{it.date},System.currentTimeMillis(),true)
    }
}
