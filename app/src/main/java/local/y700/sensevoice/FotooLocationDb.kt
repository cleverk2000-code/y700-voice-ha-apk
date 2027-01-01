package local.y700.sensevoice

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.ParcelFileDescriptor
import android.util.Log
import java.io.FileNotFoundException
import java.util.concurrent.atomic.AtomicBoolean
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.os.Handler
import android.os.Looper
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.function.Consumer
import kotlin.math.*

/** Private, standalone SQLite v3 index. Never geocodes externally or reads a photo file. */
object FotooLocationDb {
    const val MATCH_MINUTES_KEY = "fotoo_location_match_minutes"
    const val DEFAULT_MATCH_MINUTES = 10
    val MATCH_MINUTES = listOf(0,5,10,15,30)
    fun matchMinutes(c:Context):Int =
        prefs(c).getInt(MATCH_MINUTES_KEY,DEFAULT_MATCH_MINUTES).takeIf { it in MATCH_MINUTES } ?: DEFAULT_MATCH_MINUTES
    const val MAX_RADIUS_M = 1000
    internal const val LAT_WINDOW_E6 = 10_000L
    const val SEED_FILE = "fotoo-location-seed.sqlite"
    const val KEY_FILE = "fotoo-y700-key"
    private const val JOB_DAILY = 2026121301
    private const val JOB_FIRST = 2026121302
    private const val MAX_DB_BYTES = 8L * 1024 * 1024
    private const val MAX_JSON_BYTES = 384 * 1024L
    private const val PAGE = 200
    private const val MAX_PAGES = 12
    private const val DAY_MS = 24L * 60 * 60 * 1000
    private const val MAX_TIME = 4102444800L
    private const val KST_OFFSET_MIN = 540
    private val OVERSEAS_OFFSETS_MIN = intArrayOf(
        -720, -660, -600, -570, -540, -480, -420, -360, -300, -240, -210, -180, -120, -60,
        0, 60, 120, 180, 210, 240, 270, 300, 330, 345, 360, 390, 420, 480, 525, 570, 600,
        630, 660, 720, 765, 780, 840
    )
    private val tz = ZoneId.of("Asia/Seoul")
    private val keyPattern = Regex("[a-f0-9]{64}")
    private val datePattern = Regex(
        """^(\d{4})\s*(?:년\s*|[./-]\s*)(\d{1,2})\s*(?:월\s*|[./-]\s*)(\d{1,2})\s*(?:일|\.)?\s*(?:(?:\([가-힣A-Za-z. ]{1,12}\)|[월화수목금토일]요일|Mon(?:day)?|Tue(?:sday)?|Wed(?:nesday)?|Thu(?:rsday)?|Fri(?:day)?|Sat(?:urday)?|Sun(?:day)?)\s*)?[,]?\s*(?:(오전|오후|AM|PM)\s*)?(\d{1,2}):(\d{2})(?::\d{2})?\s*(오전|오후|AM|PM)?$""",
        RegexOption.IGNORE_CASE
    )
    private val readWorker = Executors.newSingleThreadExecutor()
    private val writeWorker = Executors.newSingleThreadExecutor()
    private val http = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .callTimeout(14, TimeUnit.SECONDS).connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS).writeTimeout(8, TimeUnit.SECONDS).build()
    private val schema = linkedMapOf(
        "points" to "taken_utc INTEGER NOT NULL,lat_e6 INTEGER NOT NULL,lon_e6 INTEGER NOT NULL,PRIMARY KEY(taken_utc,lat_e6,lon_e6)",
        "labels" to "lat_e6 INTEGER NOT NULL,lon_e6 INTEGER NOT NULL,name TEXT NOT NULL,radius_m INTEGER NOT NULL CHECK(radius_m BETWEEN 1 AND $MAX_RADIUS_M),PRIMARY KEY(lat_e6,lon_e6,name)",
        "photo_labels" to "taken_utc INTEGER NOT NULL,lat_e6 INTEGER NOT NULL,lon_e6 INTEGER NOT NULL,name TEXT NOT NULL,PRIMARY KEY(taken_utc,lat_e6,lon_e6,name)",
        "named_times" to "taken_utc INTEGER NOT NULL,name TEXT NOT NULL,PRIMARY KEY(taken_utc,name)",
        "minute_labels" to "minute_utc INTEGER PRIMARY KEY,name TEXT,distinct_names INTEGER NOT NULL"
    )
    private val columns = mapOf(
        "points" to listOf("taken_utc","lat_e6","lon_e6"),
        "labels" to listOf("lat_e6","lon_e6","name","radius_m"),
        "photo_labels" to listOf("taken_utc","lat_e6","lon_e6","name"),
        "named_times" to listOf("taken_utc","name"),
        "minute_labels" to listOf("minute_utc","name","distinct_names")
    )
    private fun file(c: Context) = c.getDatabasePath("fotoo-location-v3.sqlite")
    private fun syncState(c: Context) = c.getSharedPreferences("fotoo_location_sync", Context.MODE_PRIVATE)
    private fun day() = LocalDate.now(tz).toString()
    private var scheduled = false
    // Accessed only by the single lookup worker, loaded once per process.
    private var countryIndex:FotooCountry? = null
    private var countryIndexAttempted=false

    /** Parse Fotoo's wall-clock minute before applying the configured matching range. */
    internal fun minuteOf(text: CharSequence): Long? {
        if(text.length>100)return null
        val s=text.toString().replace('\u00a0',' ').replace('\u202f',' ').trim()
        val v=datePattern.matchEntire(s)?.groupValues ?: return null
        val y=v[1].toInt();if(y !in 1900..2099)return null
        val modifier=v[4].ifEmpty { v[7] }.uppercase(Locale.ROOT)
        if(v[4].isNotEmpty()&&v[7].isNotEmpty())return null
        var hour=v[5].toInt()
        if(modifier.isNotEmpty()){
            if(hour !in 1..12)return null
            hour=hour%12+if(modifier=="PM"||modifier=="오후")12 else 0
        }
        return runCatching {
            LocalDateTime.of(y,v[2].toInt(),v[3].toInt(),hour,v[6].toInt()).atZone(tz).toEpochSecond()
        }.getOrNull()
    }

    internal data class MinutePlace(val minute:Long,val name:String?,val variants:Int)

    // Select the unique closest place. Never skip an ambiguous nearby minute to use a farther one.
    internal fun choosePlace(minute:Long,toleranceMinutes:Int,rows:List<MinutePlace>):String? {
        val limit=toleranceMinutes.coerceIn(0,30)*60L
        val eligible=rows.filter { abs(it.minute-minute)<=limit }
        val minDistance=eligible.minOfOrNull { abs(it.minute-minute) } ?: return null
        val nearest=eligible.filter { abs(it.minute-minute)==minDistance }
        if(nearest.any { it.variants!=1 || cleanName(it.name)==null })return null
        return nearest.mapNotNull{cleanName(it.name)}.distinct().singleOrNull()
    }

    internal fun longitudeMatchesOffset(lon:Double, offsetMinutes:Int):Boolean {
        if(!lon.isFinite() || lon !in -180.0..180.0) return false
        var expected = offsetMinutes / 4.0
        while(expected > 180.0) expected -= 360.0
        while(expected < -180.0) expected += 360.0
        var diff = abs(lon - expected) % 360.0
        if(diff > 180.0) diff = 360.0 - diff
        return diff <= 45.0
    }

    internal fun shiftedMinuteForOffset(kstMinute:Long, offsetMinutes:Int):Long =
        kstMinute + (KST_OFFSET_MIN - offsetMinutes) * 60L

    @JvmStatic fun lookup(c: Context, text: CharSequence, callback: Consumer<String?>) {
        val minute=minuteOf(text)
        val app=c.applicationContext
        val radius=matchMinutes(app)
        val main=Handler(Looper.getMainLooper())
        readWorker.execute {
            val label=if(minute==null) null else runCatching {
                val db=file(app)
                if(!db.isFile) null else SQLiteDatabase.openDatabase(db.path,null,SQLiteDatabase.OPEN_READONLY).use { conn ->
                    lookupInDb(app,conn,minute,radius)
                }
            }.getOrNull()
            main.post { callback.accept(label) }
        }
    }

    private fun countryResolver(c:Context?, override:FotooCountry?):FotooCountry? {
        if(override!=null) return override
        if(c==null) return null
        if(!countryIndexAttempted){
            countryIndexAttempted=true
            countryIndex=runCatching { c.assets.open(FotooCountry.ASSET).use { FotooCountry.read(it) } }.getOrNull()
        }
        return countryIndex
    }

    private fun coordsAtMinute(db:SQLiteDatabase, minute:Long):List<Pair<Long,Long>> {
        val bounds=arrayOf(minute.toString(),(minute+59).toString(),minute.toString(),(minute+59).toString())
        return db.rawQuery(
            "SELECT lat_e6,lon_e6 FROM points WHERE taken_utc BETWEEN ? AND ? UNION "+
                "SELECT lat_e6,lon_e6 FROM photo_labels WHERE taken_utc BETWEEN ? AND ? LIMIT 65",bounds).use { cur ->
            buildList { while(cur.moveToNext())add(cur.getLong(0) to cur.getLong(1)) }
        }
    }

    private fun nearestPointMinute(db:SQLiteDatabase, minute:Long, radiusMinutes:Int):Pair<Long,Boolean>? {
        val seconds=radiusMinutes.coerceIn(0,30)*60L
        val low=minute-seconds
        val high=minute+seconds+59L
        val minutes=ArrayList<Long>(2)
        db.rawQuery(
            "SELECT DISTINCT (taken_utc - (taken_utc % 60 + 60) % 60) AS m FROM points "+
                "WHERE taken_utc BETWEEN ? AND ? ORDER BY abs((taken_utc - (taken_utc % 60 + 60) % 60) - ?) LIMIT 2",
            arrayOf(low.toString(),high.toString(),minute.toString())).use { cur ->
            while(cur.moveToNext()) minutes.add(cur.getLong(0))
        }
        if(minutes.isEmpty()) return null
        val tied=minutes.size>1 && abs(minutes[0]-minute)==abs(minutes[1]-minute)
        return minutes[0] to tied
    }

    private fun countryOfCoords(c:Context?, coords:List<Pair<Long,Long>>, override:FotooCountry?):String? {
        if(coords.isEmpty() || coords.size>64)return null
        val index=countryResolver(c,override) ?: return null
        val codes=coords.map { (lat,lon)->index.codeAt(lat/1e6,lon/1e6) }.distinct()
        return codes.singleOrNull()
    }

    private fun resolveCoordsDirect(c:Context?, db:SQLiteDatabase, coords:List<Pair<Long,Long>>, override:FotooCountry?):String? {
        if(coords.isEmpty() || coords.size>64) return null
        val country=countryOfCoords(c,coords,override)
        // 1. Live match against explicit user geofences (up to 1km) even if not yet materialized.
        val labelMatches=coords.map { (lat,lon) -> matchingLabelNames(db,lat,lon) }
        if(labelMatches.all { it.size==1 }) {
            val single=labelMatches.map { it.single() }.distinct().singleOrNull()
            if(single!=null) return FotooCountry.display(single,country)
        } else if(labelMatches.any { it.isNotEmpty() }) {
            return null // Ambiguous overlapping user geofences.
        }
        // 2. Match nearby already-named DB coordinates within 1km.
        val nearby=coords.map { (lat,lon) -> nearbyNamedPlace(db,lat,lon) }
        if(nearby.all { it!=null }) {
            val single=nearby.filterNotNull().distinct().singleOrNull()
            if(single!=null) return FotooCountry.display(single,country)
        }
        // 3. Offline regional/country fallback so unlabeled coordinates immediately get a place name.
        if(country=="KR") return FotooKoreaPlace.resolve(coords, assumeKorea=true,c=c)
        if(country!=null) return FotooCountry.display(null,country)
        if(countryResolver(c,override)==null) return FotooKoreaPlace.resolve(coords, assumeKorea=false,c=c)
        return null
    }

    internal fun lookupInDb(c:Context?, conn:SQLiteDatabase, kstMinute:Long, radiusMinutes:Int, countryOverride:FotooCountry?=null):String? {
        val seconds=radiusMinutes.coerceIn(0,30)*60L
        val matches=queryMinuteLabels(conn,kstMinute,seconds)
        if(matches.isNotEmpty()) {
            val label=choosePlace(kstMinute,radiusMinutes,matches) ?: return null
            val matchedMinute=matches.minBy { abs(it.minute-kstMinute) }.minute
            val tied=matches.size>1 && abs(matches[0].minute-kstMinute)==abs(matches[1].minute-kstMinute)
            val country=if(tied) null else countryOfCoords(c,coordsAtMinute(conn,matchedMinute),countryOverride)
            return FotooCountry.display(label,country)
        }
        val kstPoint=nearestPointMinute(conn,kstMinute,radiusMinutes)
        if(kstPoint!=null) {
            val (ptMinute, tied)=kstPoint
            if(tied) return null
            return resolveCoordsDirect(c,conn,coordsAtMinute(conn,ptMinute),countryOverride)
        }
        // Overseas local-time fallback: only when KST had neither minute_labels nor points,
        // and only when coordinates prove a non-KR country consistent with the candidate UTC offset.
        return lookupOverseasOffset(c,conn,kstMinute,radiusMinutes,countryOverride)
    }

    private fun queryMinuteLabels(conn:SQLiteDatabase, minute:Long, seconds:Long):List<MinutePlace> {
        val matches=ArrayList<MinutePlace>(4)
        conn.rawQuery(
            "SELECT minute_utc,name,distinct_names FROM minute_labels WHERE minute_utc BETWEEN ? AND ? ORDER BY abs(minute_utc-?) LIMIT 4",
            arrayOf((minute-seconds).toString(),(minute+seconds).toString(),minute.toString())).use { row ->
            while(row.moveToNext()) matches.add(MinutePlace(row.getLong(0),row.getString(1),row.getInt(2)))
        }
        return matches
    }

    private fun lookupOverseasOffset(c:Context?, conn:SQLiteDatabase, kstMinute:Long, radiusMinutes:Int, countryOverride:FotooCountry?):String? {
        val index=countryResolver(c,countryOverride) ?: return null
        val seconds=radiusMinutes.coerceIn(0,30)*60L
        val found=linkedSetOf<String>()
        for(offsetMin in OVERSEAS_OFFSETS_MIN) {
            val candidateMinute=shiftedMinuteForOffset(kstMinute,offsetMin)
            val matches=queryMinuteLabels(conn,candidateMinute,seconds)
            val (matchedMinute, explicitLabel)=if(matches.isNotEmpty()) {
                val label=choosePlace(candidateMinute,radiusMinutes,matches) ?: continue
                val tied=matches.size>1 && abs(matches[0].minute-candidateMinute)==abs(matches[1].minute-candidateMinute)
                if(tied) continue
                matches.minBy { abs(it.minute-candidateMinute) }.minute to label
            } else {
                val pt=nearestPointMinute(conn,candidateMinute,radiusMinutes) ?: continue
                if(pt.second) continue
                pt.first to null
            }
            val coords=coordsAtMinute(conn,matchedMinute)
            if(coords.isEmpty() || coords.size>64) continue
            val codes=coords.map { (lat,lon) -> index.codeAt(lat/1e6,lon/1e6) }.distinct()
            val country=codes.singleOrNull()
            if(country==null || country=="KR") continue
            if(!coords.all { (_,lon) -> longitudeMatchesOffset(lon/1e6,offsetMin) }) continue
            val display=if(explicitLabel!=null) FotooCountry.display(explicitLabel,country)
                else resolveCoordsDirect(c,conn,coords,index)
            if(display!=null) found.add(display)
            if(found.size>1) return null
        }
        return found.singleOrNull()
    }

    /** Called from app startup. Initial pass is network-constrained; Android keeps daily job through reboot. */
    @JvmStatic @Synchronized fun ensureScheduled(c: Context) {
        if(scheduled||MasterPause.paused(c))return
        val ctx=c.applicationContext
        val jobs=ctx.getSystemService(JobScheduler::class.java)?:return
        val service=ComponentName(ctx,FotooLocationJob::class.java)
        val daily=jobs.getPendingJob(JOB_DAILY)!=null ||
            jobs.schedule(JobInfo.Builder(JOB_DAILY,service).setPersisted(true)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
                .setPeriodic(DAY_MS,60*60*1000L).setBackoffCriteria(5*60*1000L,JobInfo.BACKOFF_POLICY_EXPONENTIAL).build())==JobScheduler.RESULT_SUCCESS
        val first=scheduleFirst(ctx)
        scheduled=daily&&first
        // Seed import needs no network or pairing code.
        writeWorker.execute { runCatching { applySeed(ctx) } }
    }

    @Synchronized fun pauseJobs(c:Context){
        scheduled=false
        val jobs=c.getSystemService(JobScheduler::class.java)?:return
        jobs.cancel(JOB_FIRST)
        jobs.cancel(JOB_DAILY)
    }

    internal fun scheduleFirst(c:Context):Boolean{
        if(MasterPause.paused(c))return false
        val jobs=c.getSystemService(JobScheduler::class.java)?:return false
        val service=ComponentName(c,FotooLocationJob::class.java)
        return jobs.getPendingJob(JOB_FIRST)!=null || jobs.schedule(JobInfo.Builder(JOB_FIRST,service)
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
            .setBackoffCriteria(5*60*1000L,JobInfo.BACKOFF_POLICY_EXPONENTIAL).build())==JobScheduler.RESULT_SUCCESS
    }

    internal fun start(c: Context, callback:(Boolean)->Unit):Future<*> = writeWorker.submit {
        val retry=try { sync(c.applicationContext) } catch(_:Exception) { true }
        callback(retry)
    }

    private data class Target(val origin:String,val key:String)
    private fun target(c:Context):Target?{
        val origin=remoteUrl(prefs(c).getString("remote_url",DEFAULT_HA_URL)?:DEFAULT_HA_URL)?:return null
        val f=File(c.filesDir,KEY_FILE)
        val existing=if(f.isFile&&f.length() in 64L..1024L)f.readText(Charsets.US_ASCII).trim() else ""
        val parts=existing.split('|')
        if(parts.size==2&&parts[0]==origin&&keyPattern.matches(parts[1]))return Target(origin,parts[1])
        // Legacy bare keys may only be reused when this local archive is already bound to the configured origin.
        if(parts.size==1&&syncState(c).getString("ha_origin",null)==origin&&keyPattern.matches(parts[0]))return Target(origin,parts[0])
        val auth=AuthVault.get(c,origin) ?: return null
        val req=Request.Builder().url(origin+"/api/services/fotoo_phone/y700_pair?return_response")
            .header("Authorization","Bearer "+auth)
            .post("{}".toRequestBody("application/json".toMediaType())).build()
        val scoped=http.newCall(req).execute().use{
            if(it.code in setOf(401,403,404))return null
            check(it.code==200)
            val value=boundedJson(it.body?.source()?:error("no credential body")).getJSONObject("service_response").getString("pairing")
            val pair=value.split('|')
            require(pair.size==2&&pair[0]==origin&&keyPattern.matches(pair[1]))
            pair[1]
        }
        val staged=File.createTempFile(".fotoo-key-", ".tmp",c.filesDir)
        try{
            FileOutputStream(staged).use{ out -> out.write((origin+"|"+scoped).toByteArray(Charsets.US_ASCII));out.fd.sync() }
            check(staged.renameTo(f))
        }finally{staged.delete()}
        return Target(origin,scoped)
    }

    private fun sync(c: Context):Boolean {
        // No access to other HA credentials or domains. Only a scoped separate key.
        applySeed(c)
        if(MasterPause.paused(c)||Thread.currentThread().isInterrupted)return false
        val dst=target(c) ?: return false
        val p=syncState(c)
        val today=day()
        val bound=p.getString("ha_origin",null)
        if(bound!=null&&bound!=dst.origin)return false // Never send a prior home's archive to a different origin.
        if(bound==null&&!p.edit().putString("ha_origin",dst.origin).commit())return true
        if(p.getString("last_success",null)==today)return false
        var cursor=p.getLong("last_receipt",0).coerceAtLeast(0)
        var finished=false
        var count=0
        while(count++<MAX_PAGES&&!finished){
            if(MasterPause.paused(c))return false
            if(Thread.currentThread().isInterrupted)return true
            val page=getPage(dst,cursor)
            if(page.photos.isNotEmpty()){
                openMutable(file(c)).use { conn ->
                    conn.beginTransaction()
                    try{
                        for(point in page.photos) mergePoint(conn,point.taken,point.lat,point.lon)
                        page.photos.map{Math.floorDiv(it.taken,60L)*60L}.toSet().forEach{rebuildMinute(conn,it)}
                        conn.setTransactionSuccessful()
                    }finally{conn.endTransaction()}
                }
            }
            cursor=page.next
            // Commit only after the DB transaction. Replaying a committed page is idempotent.
            if(!p.edit().putLong("last_receipt",cursor).commit())return true
            finished=!page.more
        }
        if(MasterPause.paused(c))return false
        if(!finished||Thread.currentThread().isInterrupted)return true
        val index=file(c)
        if(!index.isFile)return false
        val nonempty=SQLiteDatabase.openDatabase(index.path,null,SQLiteDatabase.OPEN_READONLY).use { db ->
            scalar(db,"SELECT EXISTS(SELECT 1 FROM points) OR EXISTS(SELECT 1 FROM named_times)")>0L
        }
        if(!nonempty)return false
        // Writer is serialized; there are no open writers and journal_mode was confirmed DELETE.
        // Do not copy a SQLite file while it needs a journal or WAL for restoration.
        check(!File(index.path+"-wal").exists()&&!File(index.path+"-journal").exists())
        require(isStandalone(index))
        val held=File.createTempFile("fotoo-v3-",".sqlite",c.cacheDir)
        try {
            index.copyTo(held, overwrite=true)
            require(isStandalone(held))
            uploadSnapshot(dst,held)
            Log.i("FotooLocationDb","HA snapshot confirmed")
            return !p.edit().putString("last_success",today).commit()
        }finally{held.delete()}
    }

    private data class Row(val taken:Long,val lat:Long,val lon:Long)
    private data class Page(val photos:List<Row>,val next:Long,val more:Boolean)
    private fun endpoint(dst:Target,path:String)=dst.origin+"/api/fotoo_phone/v1/y700/"+path
    private fun getPage(dst:Target,cursor:Long):Page {
        val req=Request.Builder().url(endpoint(dst,"delta?after=$cursor&limit=$PAGE"))
            .header("X-Fotoo-Y700-Key",dst.key).build()
        return http.newCall(req).execute().use { res ->
            check(res.code==200)
            val obj=boundedJson(res.body?.source()?:error("no body"))
            val more=obj.get("more") as? Boolean ?: error("more")
            val returned=obj.getJSONArray("photos")
            require(returned.length()<=PAGE)
            var prev=cursor
            val items=List(returned.length()){ i ->
                val row=returned.getJSONObject(i)
                val receipt=integer(row,"receipt");require(receipt>prev);prev=receipt
                val taken=integer(row,"taken_utc");require(taken in 0 until MAX_TIME)
                val a=row.get("latitude") as? Number ?: error("latitude")
                val b=row.get("longitude") as? Number ?: error("longitude")
                val lat=a.toDouble();val lon=b.toDouble()
                require(lat.isFinite()&&lon.isFinite()&&lat in -90.0..90.0&&lon in -180.0..180.0&&!(lat==0.0&&lon==0.0))
                Row(taken,(lat*1e6).roundToLong(),(lon*1e6).roundToLong())
            }
            val next=integer(obj,"next")
            require(next>=prev&&(!more||next>cursor))
            Page(items,next,more)
        }
    }
    private fun integer(o:JSONObject,key:String):Long=when(val v=o.get(key)){
        is Long -> v
        is Int -> v.toLong()
        else -> error(key)
    }
    private fun boundedJson(s:okio.BufferedSource): JSONObject {
        require(!s.request(MAX_JSON_BYTES+1))
        return JSONObject(s.readUtf8())
    }
    private fun uploadSnapshot(dst:Target,f:File) {
        val digest=MessageDigest.getInstance("SHA-256")
        f.inputStream().use { src ->
            val buf=ByteArray(32768)
            while(true){val n=src.read(buf);if(n<0)break;digest.update(buf,0,n)}
        }
        val fingerprint=digest.digest().joinToString(""){ "%02x".format(Locale.ROOT,it.toInt() and 255) }
        val req=Request.Builder().url(endpoint(dst,"snapshot")).header("X-Fotoo-Y700-Key",dst.key)
            .header("X-Fotoo-Snapshot-Sha256",fingerprint).put(f.asRequestBody("application/octet-stream".toMediaType())).build()
        http.newCall(req).execute().use { response ->
            check(response.code==200)
            val s=boundedJson(response.body?.source()?:error("backup body")).getString("status")
            check(s=="stored"||s=="unchanged")
        }
    }

    internal fun openMutable(f:File):SQLiteDatabase {
        f.parentFile?.mkdirs()
        val conn=SQLiteDatabase.openDatabase(f.path,null,SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.CREATE_IF_NECESSARY or SQLiteDatabase.NO_LOCALIZED_COLLATORS)
        try{
            conn.disableWriteAheadLogging()
            conn.rawQuery("PRAGMA journal_mode=DELETE",null).use{check(it.moveToFirst()&&it.getString(0).equals("delete",true))}
            if(conn.version==0){
                conn.beginTransaction()
                try{
                    for((table,cols) in schema)conn.execSQL("CREATE TABLE $table ($cols)"+if(table=="minute_labels")"" else " WITHOUT ROWID")
                    conn.version=3
                    conn.setTransactionSuccessful()
                }finally{conn.endTransaction()}
            }
            check(conn.version==3)
            migrateLabelsRadiusIfNeeded(conn)
            return conn
        }catch(e:Exception){conn.close();throw e}
    }

    /** Upgrade legacy CHECK(radius_m BETWEEN 1 AND 300) in place while keeping v3 HA vault schema. */
    internal fun migrateLabelsRadiusIfNeeded(conn:SQLiteDatabase) {
        val ddl=conn.rawQuery("SELECT sql FROM sqlite_master WHERE type='table' AND name='labels'",null).use { cur ->
            if(cur.moveToFirst()) cur.getString(0) else null
        } ?: return
        if("BETWEEN 1 AND $MAX_RADIUS_M" in ddl) return
        conn.beginTransaction()
        try{
            conn.execSQL("CREATE TABLE labels_v3_migrated (${schema.getValue("labels")}) WITHOUT ROWID")
            conn.execSQL("INSERT INTO labels_v3_migrated (lat_e6,lon_e6,name,radius_m) SELECT lat_e6,lon_e6,name,radius_m FROM labels WHERE radius_m BETWEEN 1 AND $MAX_RADIUS_M")
            conn.execSQL("DROP TABLE labels")
            conn.execSQL("ALTER TABLE labels_v3_migrated RENAME TO labels")
            conn.version=3
            conn.setTransactionSuccessful()
        }finally{conn.endTransaction()}
    }
    private fun validateSeed(f: File) {
        require(isStandalone(f, allowClosedWal=true))
        // Read only, do not run anything from the attached DB, and accept only fixed plain tables.
        SQLiteDatabase.openDatabase(f.path,null,SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS).use{ conn ->
            require(conn.version==3)
            val types=linkedMapOf<String,String>()
            conn.rawQuery("SELECT name,type FROM sqlite_master WHERE name NOT LIKE 'sqlite_%' AND type!='index'",null).use {
                while(it.moveToNext()){if(it.getString(0)!="android_metadata")types[it.getString(0)]=it.getString(1)}
            }
            require(types.keys==columns.keys&&types.values.all{it=="table"})
            for((t,wanted) in columns){
                val actual=ArrayList<String>()
                conn.rawQuery("PRAGMA table_info($t)",null).use{while(it.moveToNext())actual.add(it.getString(1))}
                require(actual==wanted)
            }
            conn.rawQuery("PRAGMA quick_check(1)",null).use{ require(it.moveToFirst()&&it.getString(0)=="ok") }
            require(scalar(conn,"SELECT EXISTS(SELECT 1 FROM points) OR EXISTS(SELECT 1 FROM named_times)")>0)
            require(scalar(conn,"SELECT count(*) FROM named_times")<=100000L&&scalar(conn,"SELECT count(*) FROM points")<=100000L)
            require(scalar(conn,"SELECT count(*) FROM photo_labels")<=100000L&&scalar(conn,"SELECT count(*) FROM labels")<=5000L)
        }
    }
    private fun scalar(conn:SQLiteDatabase,query:String):Long=conn.rawQuery(query,null).use{ it.moveToFirst();it.getLong(0) }
    private fun isStandalone(f:File,allowClosedWal:Boolean=false):Boolean {
        if(!f.isFile||f.length() !in 512L..MAX_DB_BYTES)return false
        return RandomAccessFile(f,"r").use{ input ->
            val h=ByteArray(100);input.readFully(h)
            val page0=((h[16].toInt() and 255) shl 8) or (h[17].toInt() and 255)
            val page=if(page0==1)65536 else page0
            val count=(28..31).fold(0L){n,i->(n shl 8) or (h[i].toLong() and 255)}
            String(h.copyOfRange(0,16),Charsets.US_ASCII)=="SQLite format 3\u0000"&&(h[18]==1.toByte()&&h[19]==1.toByte()||
                    allowClosedWal&&h[18]==2.toByte()&&h[19]==2.toByte())&&
                page in 512..65536&&(page and (page-1))==0&&count*page==f.length()
        }
    }
    /** Can be fed only through a user-mediated restore picker or the debug-shell provisioning step. */
    fun stageImport(c:Context,incoming:InputStream):Boolean{
        val bounded=File.createTempFile(".fotoo-seed-", ".sqlite",c.filesDir)
        try{
            var total=0L
            incoming.use{ src -> FileOutputStream(bounded).use{ dest ->
                val buffer=ByteArray(32768)
                while(true){
                    val read=src.read(buffer);if(read<0)break
                    total+=read;require(total<=MAX_DB_BYTES)
                    dest.write(buffer,0,read)
                }
                dest.fd.sync()
            } }
            validateSeed(bounded)
            val dst=File(c.filesDir,SEED_FILE)
            require(bounded.renameTo(dst))
            writeWorker.execute { runCatching { applySeed(c.applicationContext) } }
            return true
        }catch(_:Exception){return false}
        finally{bounded.delete()}
    }

    private fun applySeed(c:Context){
        val seed=File(c.filesDir,SEED_FILE)
        val pending=File(c.filesDir,SEED_FILE+".pending")
        if(!pending.isFile){if(!seed.isFile||!seed.renameTo(pending))return}
        try{ validateSeed(pending) } catch(_:Exception){
            pending.renameTo(File(c.filesDir,SEED_FILE+".invalid"))
            return
        }
        val f=file(c)
        f.parentFile?.mkdirs()
        // Canonicalize a seed originally created by Android. Exclude android_metadata
        // and copy only the five approved v3 tables; retain existing entries on restore.
        openMutable(f).use{ conn ->
                conn.execSQL("ATTACH DATABASE ? AS seed",arrayOf<Any>(pending.path))
                try{
                    conn.beginTransaction()
                    try{
                        for(t in listOf("points","labels","photo_labels","named_times")){
                            val cols=columns.getValue(t).joinToString(",")
                            conn.execSQL("INSERT OR IGNORE INTO main.$t ($cols) SELECT $cols FROM seed.$t")
                        }
                        reconcileLabels(conn)
                        conn.execSQL("DELETE FROM minute_labels")
                        conn.execSQL("""
                            INSERT INTO minute_labels
                            SELECT (t - (t % 60 + 60) % 60), CASE WHEN count(DISTINCT name)=1 THEN min(name) ELSE NULL END,
                                count(DISTINCT name)
                            FROM (SELECT taken_utc t,name FROM named_times UNION ALL SELECT taken_utc t,name FROM photo_labels)
                            GROUP BY (t - (t % 60 + 60) % 60)
                        """.trimIndent())
                        conn.setTransactionSuccessful()
                    } finally{conn.endTransaction()}
                } finally{conn.execSQL("DETACH DATABASE seed")}
            }
        check(pending.delete())
        Log.i("FotooLocationDb","Local v3 snapshot imported")
    }

    private fun reconcileLabels(db:SQLiteDatabase) {
        val labels=ArrayList<Triple<Pair<Long,Long>,String,Int>>()
        db.rawQuery("SELECT lat_e6,lon_e6,name,radius_m FROM labels LIMIT 5000",null).use { cur ->
            while(cur.moveToNext()) {
                val name=cleanName(cur.getString(2)) ?: continue
                val radius=cur.getInt(3)
                val lat=cur.getLong(0); val lon=cur.getLong(1)
                if(radius in 1..MAX_RADIUS_M && lat in -90000000L..90000000L && lon in -180000000L..180000000L)
                    labels.add(Triple(lat to lon, name, radius))
            }
        }
        for((coord, name, radius) in labels) {
            val (lat, lon)=coord
            db.rawQuery("SELECT taken_utc,lat_e6,lon_e6 FROM points WHERE lat_e6 BETWEEN ? AND ?",
                arrayOf((lat-LAT_WINDOW_E6).toString(),(lat+LAT_WINDOW_E6).toString())).use { points ->
                while(points.moveToNext()) {
                    val at=points.getLong(0); val pLat=points.getLong(1); val pLon=points.getLong(2)
                    if(distance(lat,lon,pLat,pLon)<=radius) {
                        db.execSQL("INSERT OR IGNORE INTO photo_labels VALUES(?,?,?,?)",arrayOf<Any>(at,pLat,pLon,name))
                    }
                }
            }
        }
    }

    /** Save an explicit user label locally; update eligible coordinates without sending them out. */
    fun addGeofence(c:Context,value:String,latitude:Double,longitude:Double,radius:Int,done:(Boolean)->Unit):Boolean{
        val label=cleanName(value) ?: return false
        if(!latitude.isFinite()||!longitude.isFinite()||latitude !in -90.0..90.0||longitude !in -180.0..180.0||
            (latitude==0.0&&longitude==0.0)||radius !in 1..MAX_RADIUS_M)return false
        val lat=(latitude*1e6).roundToLong();val lon=(longitude*1e6).roundToLong()
        val ctx=c.applicationContext
        writeWorker.execute {
            val stored=runCatching {
                applySeed(ctx)
                openMutable(file(ctx)).use { db ->
                    db.beginTransaction()
                    try{
                        require(scalar(db,"SELECT count(*) FROM labels")<5000)
                        db.execSQL("INSERT OR IGNORE INTO labels VALUES(?,?,?,?)",arrayOf<Any>(lat,lon,label,radius))
                        val effective=db.rawQuery("SELECT radius_m FROM labels WHERE lat_e6=? AND lon_e6=? AND name=?",arrayOf(lat.toString(),lon.toString(),label)).use{check(it.moveToFirst());it.getInt(0)}
                        val minutes=linkedSetOf<Long>()
                        db.rawQuery("SELECT taken_utc,lat_e6,lon_e6 FROM points WHERE lat_e6 BETWEEN ? AND ?",
                            arrayOf((lat-LAT_WINDOW_E6).toString(),(lat+LAT_WINDOW_E6).toString())).use { points ->
                            while(points.moveToNext()){
                                val at=points.getLong(0);val pLat=points.getLong(1);val pLon=points.getLong(2)
                                if(distance(lat,lon,pLat,pLon)<=effective){
                                    db.execSQL("INSERT OR IGNORE INTO photo_labels VALUES(?,?,?,?)",
                                        arrayOf<Any>(at,pLat,pLon,label))
                                    minutes.add(Math.floorDiv(at,60L)*60L)
                                }
                            }
                        }
                        for(m in minutes)rebuildMinute(db,m)
                        db.setTransactionSuccessful()
                    }finally{db.endTransaction()}
                }
                // Allow same-day HA snapshot upload after adding a local geofence.
                syncState(ctx).edit().remove("last_success").apply()
                scheduleFirst(ctx)
                true
            }.getOrDefault(false)
            Handler(Looper.getMainLooper()).post{ done(stored) }
        }
        return true
    }

    private fun matchingLabelNames(db:SQLiteDatabase, lat:Long, lon:Long):Set<String> {
        val names=linkedSetOf<String>()
        db.rawQuery("SELECT lat_e6,lon_e6,name,radius_m FROM labels WHERE lat_e6 BETWEEN ? AND ? LIMIT 1001",
            arrayOf((lat-LAT_WINDOW_E6).toString(),(lat+LAT_WINDOW_E6).toString())).use {
            if(it.count>1000) return emptySet()
            while(it.moveToNext()) {
                val name=cleanName(it.getString(2)) ?: continue
                val radius=it.getInt(3)
                val a=it.getLong(0); val b=it.getLong(1)
                if(radius in 1..MAX_RADIUS_M && a in -90000000L..90000000L && b in -180000000L..180000000L && distance(lat,lon,a,b)<=radius)
                    names.add(name)
            }
        }
        return names
    }

    private fun nearbyNamedPlace(db:SQLiteDatabase, lat:Long, lon:Long):String? {
        var bestDist=Double.MAX_VALUE
        val candidates=ArrayList<Pair<Double,String>>()
        val args=arrayOf((lat-LAT_WINDOW_E6).toString(),(lat+LAT_WINDOW_E6).toString())
        fun collect(query:String) {
            db.rawQuery(query,args).use { cur ->
                while(cur.moveToNext()) {
                    val a=cur.getLong(0); val b=cur.getLong(1)
                    val name=cleanName(cur.getString(2)) ?: continue
                    val d=distance(lat,lon,a,b)
                    if(d<=MAX_RADIUS_M) {
                        if(d<bestDist) bestDist=d
                        candidates.add(d to name)
                    }
                }
            }
        }
        collect("SELECT lat_e6,lon_e6,name FROM photo_labels WHERE lat_e6 BETWEEN ? AND ? LIMIT 1000")
        collect("SELECT p.lat_e6,p.lon_e6,n.name FROM points p INNER JOIN named_times n ON p.taken_utc=n.taken_utc WHERE p.lat_e6 BETWEEN ? AND ? LIMIT 1000")
        if(candidates.isEmpty()) return null
        val margin=50.0
        val nearest=candidates.filter { it.first <= bestDist + margin }.map { it.second }.distinct()
        return nearest.singleOrNull()
    }

    internal fun mergePoint(db:SQLiteDatabase,taken:Long,lat:Long,lon:Long){
        db.execSQL("INSERT OR IGNORE INTO points VALUES(?,?,?)",arrayOf<Any>(taken,lat,lon))
        // Query local labels only; ambiguous, out-of-radius, and corrupt labels never choose a place.
        val names=matchingLabelNames(db,lat,lon)
        // Retain all local candidates in schema v3. RebuildMinute then suppresses conflicts.
        for(name in names)db.execSQL("INSERT OR IGNORE INTO photo_labels VALUES(?,?,?,?)",arrayOf<Any>(taken,lat,lon,name))
    }
    internal fun rebuildMinute(db:SQLiteDatabase,m:Long){
        val names=linkedSetOf<String>()
        val a=arrayOf(m.toString(),(m+59).toString(),m.toString(),(m+59).toString())
        db.rawQuery("SELECT name FROM named_times WHERE taken_utc BETWEEN ? AND ? UNION SELECT name FROM photo_labels WHERE taken_utc BETWEEN ? AND ?",a).use{
            while(it.moveToNext())cleanName(it.getString(0))?.let{n->names.add(n)}
        }
        if(names.isEmpty())db.execSQL("DELETE FROM minute_labels WHERE minute_utc=?",arrayOf<Any>(m))
        else db.execSQL("INSERT OR REPLACE INTO minute_labels VALUES(?,?,?)",arrayOf<Any?>(m,names.singleOrNull(),names.size))
    }
    private fun cleanName(name:String?):String?=name?.trim()?.takeIf{
        it.isNotEmpty()&&it.length<=180&&it.none{c->Character.isISOControl(c)||Character.getType(c)==Character.FORMAT.toInt()}
    }
    internal fun distance(a:Long,b:Long,c:Long,d:Long):Double {
        val x=Math.toRadians(a/1e6);val y=Math.toRadians(c/1e6)
        val dl=Math.toRadians((d-b)/1e6)
        val h=sin((y-x)/2).pow(2)+cos(x)*cos(y)*sin(dl/2).pow(2)
        return 12742000.0*asin(sqrt(h.coerceIn(0.0,1.0)))
    }
}

class FotooLocationJob:JobService(){
    private val active=mutableMapOf<Int,Pair<JobParameters,Future<*>>>()
    private val h=Handler(Looper.getMainLooper())
    override fun onStartJob(params:JobParameters):Boolean{
        if(MasterPause.paused(this))return false
        active.remove(params.jobId)?.second?.cancel(true)
        val work=FotooLocationDb.start(this){ retry -> h.post{
            if(active[params.jobId]?.first===params){
                active.remove(params.jobId)
                jobFinished(params,retry)
            }
        } }
        active[params.jobId]=params to work
        return true
    }
    override fun onStopJob(params:JobParameters):Boolean{
        if(active[params.jobId]?.first===params)active.remove(params.jobId)?.second?.cancel(true)
        return true
    }
    override fun onDestroy(){
        active.values.forEach{it.second.cancel(true)}
        active.clear()
        h.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}

/** One-way ADB migration channel. Other apps, even if their provider permission is broad, cannot use it. */
class FotooProvisionProvider:ContentProvider(){
    private val busy=AtomicBoolean()
    @Suppress("UNUSED_PARAMETER")
    private fun deny():Nothing=throw SecurityException("Shell-only seed import")
    override fun onCreate()=true
    override fun getType(uri:Uri):String?=null
    override fun query(uri:Uri,projection:Array<out String>?,selection:String?,selectionArgs:Array<out String>?,sortOrder:String?):Cursor?=deny()
    override fun insert(uri:Uri,values:ContentValues?):Uri?=deny()
    override fun update(uri:Uri,values:ContentValues?,selection:String?,selectionArgs:Array<out String>?):Int=deny()
    override fun delete(uri:Uri,selection:String?,selectionArgs:Array<out String>?):Int=deny()
    override fun openFile(uri:Uri,mode:String):ParcelFileDescriptor {
        if(Binder.getCallingUid()!=2000||uri.path!="/seed"||uri.query!=null||uri.fragment!=null||mode!="w")deny()
        val c=context?.applicationContext?:throw FileNotFoundException("Unavailable")
        if(!busy.compareAndSet(false,true))throw FileNotFoundException("Seed import busy")
        val pipe=try { ParcelFileDescriptor.createPipe() }catch(e:Exception){busy.set(false);throw e}
        Thread({
            try{
                val ok=FotooLocationDb.stageImport(c,ParcelFileDescriptor.AutoCloseInputStream(pipe[0]))
                if(ok){FotooLocationDb.ensureScheduled(c);FotooLocationDb.scheduleFirst(c)}
                Log.i("FotooLocationDb",if(ok)"Shell seed staged" else "Shell seed rejected")
            }finally{busy.set(false)}
        },"fotoo-seed-import").apply{isDaemon=true;start()}
        return pipe[1]
    }
}
