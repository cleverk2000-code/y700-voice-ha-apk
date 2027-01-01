package local.y700.sensevoice
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],application=android.app.Application::class)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class Location84Test {
    private val schema=linkedMapOf(
        "points" to "taken_utc INTEGER NOT NULL,lat_e6 INTEGER NOT NULL,lon_e6 INTEGER NOT NULL,PRIMARY KEY(taken_utc,lat_e6,lon_e6)",
        "labels" to "lat_e6 INTEGER NOT NULL,lon_e6 INTEGER NOT NULL,name TEXT NOT NULL,radius_m INTEGER NOT NULL CHECK(radius_m BETWEEN 1 AND 1000),PRIMARY KEY(lat_e6,lon_e6,name)",
        "photo_labels" to "taken_utc INTEGER NOT NULL,lat_e6 INTEGER NOT NULL,lon_e6 INTEGER NOT NULL,name TEXT NOT NULL,PRIMARY KEY(taken_utc,lat_e6,lon_e6,name)",
        "named_times" to "taken_utc INTEGER NOT NULL,name TEXT NOT NULL,PRIMARY KEY(taken_utc,name)",
        "minute_labels" to "minute_utc INTEGER PRIMARY KEY,name TEXT,distinct_names INTEGER NOT NULL"
    )
    @Test fun snapshotMigrationAndFallback(){
        val f=File.createTempFile("snapshot",".db")
        try{
            FotooLocationDb.openMutable(f).use{db->
                db.execSQL("DROP TABLE labels")
                db.execSQL("CREATE TABLE labels ("+schema.getValue("labels").replace("1000","300")+") WITHOUT ROWID")
                db.execSQL("INSERT INTO labels VALUES(1,2,'home',300)")
            }
            FotooLocationDb.openMutable(f).use{db->
                fun scalar(q:String)=db.rawQuery(q,null).use{assertTrue(it.moveToFirst());it.getString(0)}
                assertEquals(3,db.version)
                assertEquals("delete",scalar("PRAGMA journal_mode").lowercase())
                assertEquals("5",scalar("SELECT count(*) FROM sqlite_master WHERE type='table'"))
                assertEquals("0",scalar("SELECT count(*) FROM sqlite_master WHERE name='android_metadata'"))
                assertEquals("home",scalar("SELECT name FROM labels"))
                db.beginTransaction()
                try{
                    db.execSQL("DELETE FROM labels")
                }finally{db.endTransaction()}
                assertEquals("home",scalar("SELECT name FROM labels"))
                for((name,cols) in schema){
                    val sql=scalar("SELECT sql FROM sqlite_master WHERE name='$name'")
                    assertTrue(sql,sql.contains("("+cols+")"))
                }
                db.execSQL("INSERT INTO labels VALUES(3,4,'new',900)")
                val m=1704067200L
                val time=FotooLocationDb.shiftedMinuteForOffset(m,420)
                val index=FotooCountry.read(java.util.zip.GZIPInputStream::class.java.let{
                    val buf=java.io.ByteArrayOutputStream()
                    java.util.zip.GZIPOutputStream(buf).use{it.write("VN\t104,9,110,9,110,17,104,17,104,9\n".toByteArray())}
                    buf.toByteArray().inputStream()
                })
                db.execSQL("INSERT INTO points VALUES($time,12000000,109000000)")
                db.execSQL("INSERT INTO minute_labels VALUES($time,'beach',1)")
                assertTrue(FotooLocationDb.lookupInDb(null,db,m,0,index)?.contains("beach")==true)
                db.execSQL("INSERT INTO minute_labels VALUES($m,'home',1)")
                assertEquals("home",FotooLocationDb.lookupInDb(null,db,m,0,index))
                db.execSQL("DELETE FROM minute_labels WHERE minute_utc=$m")
                db.execSQL("INSERT INTO points VALUES($m,37514500,127105900)")
                assertNotNull(FotooLocationDb.lookupInDb(null,db,m,0,null))
                // US DST (San Francisco PDT UTC-7 = -420 min) overseas offset lookup
                val dstKst=1721019600L // 2024-07-15 14:00 KST -> 05:00 UTC
                val sfUtc=FotooLocationDb.shiftedMinuteForOffset(dstKst,-420) // 2024-07-15 21:00 UTC
                val usIndex=FotooCountry.read(run{
                    val buf=java.io.ByteArrayOutputStream()
                    java.util.zip.GZIPOutputStream(buf).use{it.write("US\t-125,32,-114,32,-114,42,-125,42,-125,32\n".toByteArray())}
                    buf.toByteArray().inputStream()
                })
                db.execSQL("INSERT INTO points VALUES($sfUtc,37774900,-122419400)")
                db.execSQL("INSERT INTO minute_labels VALUES($sfUtc,'금문교',1)")
                val sfRes=FotooLocationDb.lookupInDb(null,db,dstKst,0,usIndex)
                assertTrue("Expected US DST label, got $sfRes",sfRes?.contains("금문교")==true)
                // Same-minute conflicting labels must remain suppressed (never fall through to overseas)
                val conflictMin=1721106000L
                db.execSQL("INSERT INTO minute_labels VALUES($conflictMin,NULL,2)")
                assertNull(FotooLocationDb.lookupInDb(null,db,conflictMin,0,usIndex))
            }
        }finally{f.delete()}
    }
    @Test fun district(){
        val f=File("src/main/assets/korea84.bin")
        val geo=FotooCountry.read(f.inputStream())
        assertEquals("서울 송파구",geo.codeAt(37.5145,127.1059))
        assertEquals("경기 성남시",geo.codeAt(37.4200,127.1267))
        // Wirye border check: Songpa-side Wirye vs Seongnam-side Wirye
        assertEquals("서울 송파구",geo.codeAt(37.4795,127.1430))
        assertEquals("경기 성남시",geo.codeAt(37.4680,127.1415))
    }
    @Test fun groqJsonValidation(){
        val targets=listOf(NamedTarget("area:r0","거실","area",areaId="r0"),NamedTarget("light.l0","거실 조명","light",areaId="r0"))
        val okJson="""{"steps":[{"domain":"melon","text":"잔잔한 재즈 틀어줘"}]}"""
        val ok=GroqIntentPlanner.validateSteps("좀 어두운데 잔잔한 재즈 좀 틀어줘",okJson,targets)
        assertNotNull(ok)
        assertEquals(1,ok!!.size)
        val hallucinated="""{"steps":[{"domain":"ha","text":"거실 불 켜줘"},{"domain":"melon","text":"잔잔한 재즈 틀어줘"}]}"""
        assertNull(GroqIntentPlanner.validateSteps("좀 어두운데 잔잔한 재즈 좀 틀어줘",hallucinated,targets))
    }
}