package local.y700.sensevoice

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.json.JSONObject
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34])
class OpenMeteoForecastTest{
    @Test fun sixDaysAndActualZeroProbability(){
        val data=JSONObject("""{
          "current":{"temperature_2m":5.4,"weather_code":0,"is_day":0},
          "daily":{"time":["2026-12-11","2026-12-12","2026-12-13","2026-12-14","2026-12-15","2026-12-16"],
          "weather_code":[3,0,61,73,2,95],"temperature_2m_max":[7.8,4,6,5,9,10],
          "temperature_2m_min":[3,-2.1,0,1,2,3],"precipitation_probability_max":[0,62,null,80,5,100]}}""")
        val weather=OpenMeteoForecast.parse(data,LocalDate.parse("2026-12-11"))
        assertEquals("5.4°C",weather.temperature)
        assertEquals("clear-night",weather.condition)
        assertEquals(6,weather.days.size)
        assertEquals("7.8°",weather.days[0].high)
        assertEquals("0%",weather.days[0].precipitationProbability)
        assertEquals("62%",weather.days[1].precipitationProbability)
        assertEquals("-2.1°",weather.days[1].low)
        assertEquals("—",weather.days[2].precipitationProbability)
        assertEquals("snowy",weather.days[3].condition)
        assertEquals("lightning-rainy",weather.days[5].condition)
    }
    @Test fun coordinatesRoundedAndWmoCodesMapped(){
        assertEquals(35.12,OpenMeteoForecast.roundCoordinate(35.1234),0.00001)
        assertEquals("fog",OpenMeteoForecast.condition(48))
        assertEquals("pouring",OpenMeteoForecast.condition(82))
        assertEquals("unknown",OpenMeteoForecast.condition(-1))
    }
}
