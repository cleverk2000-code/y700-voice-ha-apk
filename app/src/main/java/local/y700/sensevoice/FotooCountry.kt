package local.y700.sensevoice

import java.io.InputStream
import java.util.Locale
import java.util.zip.GZIPInputStream

/** Local country boundaries. No GPS, permissions or network requests. */
internal class FotooCountry private constructor(private val areas: List<Area>) {
    private class Area(val code:String, val rings:List<DoubleArray>) {
        private val shell=rings.first()
        private val west=shell.indices.filter { it % 2 == 0 }.minOf { shell[it] }
        private val east=shell.indices.filter { it % 2 == 0 }.maxOf { shell[it] }
        private val south=shell.indices.filter { it % 2 != 0 }.minOf { shell[it] }
        private val north=shell.indices.filter { it % 2 != 0 }.maxOf { shell[it] }
        fun contains(lat:Double,lon:Double)=lon in west..east && lat in south..north &&
            inside(shell,lon,lat) && rings.drop(1).none { inside(it,lon,lat) }
        private fun inside(ring:DoubleArray,x:Double,y:Double):Boolean {
            var inside=false
            var j=ring.size-2
            for(i in ring.indices step 2) {
                val a=ring[i+1]
                val b=ring[j+1]
                if ((a>y)!=(b>y) && x<(ring[j]-ring[i])*(y-a)/(b-a)+ring[i]) inside=!inside
                j=i
            }
            return inside
        }
    }

    fun codeAt(lat:Double, lon:Double):String? {
        var code:String?=null
        for(area in areas) if(area.contains(lat,lon)){
            if(code!=null && code!=area.code)return null
            code=area.code
        }
        return code
    }

    companion object {
        const val ASSET="fotoo-country.tsv.bin"

        fun read(source:InputStream):FotooCountry=GZIPInputStream(source).bufferedReader().useLines { rows ->
            FotooCountry(rows.map { row ->
                val (code,geom)=row.split('\t',limit=2)
                val rings=geom.split('|').map { ring -> ring.split(',').map(String::toDouble).toDoubleArray() }
                Area(code,rings)
            }.toList())
        }

        fun display(label:String?, code:String?):String? {
            if(code==null || code=="KR")return label
            val territory=Locale("",code)
            val name=territory.getDisplayCountry(Locale.KOREAN)
            if(name.isBlank() || name==code)return label
            if(label.isNullOrBlank())return name
            val candidates=listOf(name,territory.getDisplayCountry(Locale.ENGLISH))
            if(candidates.any { it.isNotBlank() && Regex("(?<![\\p{L}\\p{N}])"+Regex.escape(it)+"(?![\\p{L}\\p{N}])",RegexOption.IGNORE_CASE).containsMatchIn(label) })return label
            return "$label · $name"
        }
    }
}
