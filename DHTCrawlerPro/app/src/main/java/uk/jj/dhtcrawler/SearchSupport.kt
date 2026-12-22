// SPDX-License-Identifier: GPL-3.0-only
// DHT Crawler Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.dhtcrawler

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

object FilterJson {
    fun write(f: SearchFilter): JSONObject = JSONObject().put("q", f.query).put("types", JSONArray(f.types.toList())).put("min", f.minBytes).put("max", f.maxBytes).put("seeds", f.minSeeds).put("fresh", f.fresh).put("seen", f.seenWithin).put("quality", JSONArray(f.quality.toList())).put("dead", f.hideDead).put("opened", f.hideOpened).put("junk", f.hideJunk).put("sort", f.sort)
    private fun set(a: JSONArray?, allowed: Collection<String>) = buildSet { if (a != null) for (i in 0 until minOf(a.length(), 20)) a.optString(i).takeIf { it in allowed }?.let { add(it) } }
    /** Reads 1.0.8 filters and the 1.0.7 preset fields (c = category, s = sort, a = availability). */
    fun read(o: JSONObject): SearchFilter {
        val oldSort = mapOf("Name" to "A–Z", "Seed estimate" to "Most seeds")
        val sort = o.optString("sort", oldSort[o.optString("s")] ?: o.optString("s", "Best match")).takeIf { it in SearchFilter.sorts } ?: "Best match"
        val types = if (o.has("types")) set(o.optJSONArray("types"), Categories.all) else o.optString("c").takeIf { it in Categories.all }?.let { setOf(it) } ?: emptySet()
        val a = o.optString("a")
        return SearchFilter(query = o.optString("q").take(500), types = types, minBytes = o.optLong("min", -1), maxBytes = o.optLong("max", -1), minSeeds = o.optInt("seeds", if (a == "Seed reports") 1 else 0).coerceIn(0, 100_000),
            fresh = o.optBoolean("fresh", a == "Peer reports" || a == "Seed reports"), seenWithin = o.optLong("seen", 0).coerceAtLeast(0), quality = set(o.optJSONArray("quality"), Quality.tags),
            hideDead = o.optBoolean("dead", false), hideOpened = o.optBoolean("opened", false), hideJunk = o.optBoolean("junk", true), sort = sort)
    }
}

data class Preset(val name:String, val filter:SearchFilter, val alert:Boolean=false, val since:Long=0, val pending:Int=0,
                  val token:String=java.util.UUID.randomUUID().toString(), val floor:Long=-1)

object Presets {
    private fun parse(value:String):List<Preset>{
        val a=JSONArray(value)
        require(a.length()<=50)
        return List(a.length()){i->
            val o=a.getJSONObject(i)
            val name=o.getString("name").take(80)
            require(name.isNotBlank())
            val token=o.optString("id").takeIf{it.matches(Regex("[0-9a-f-]{36}"))} ?:
                java.util.UUID.nameUUIDFromBytes(("legacy:"+name).toByteArray()).toString()
            Preset(name,FilterJson.read(o),o.optBoolean("alert"),o.optLong("since",0),o.optInt("pending",0).coerceAtLeast(0),token,o.optLong("floor",-1))
        }
    }
    private fun encode(values:List<Preset>):String {
        val a=JSONArray()
        for(p in values.take(50))a.put(FilterJson.write(p.filter).put("name",p.name).put("alert",p.alert)
            .put("since",p.since).put("pending",p.pending).put("id",p.token).put("floor",p.floor))
        return a.toString()
    }
    fun rebase(value:String,floor:Long)=encode(parse(value).map{it.copy(floor=floor,token=java.util.UUID.randomUUID().toString(),since=System.currentTimeMillis())})
    @Synchronized fun read(c:Context)=parse(SecureSearchPrefs.get(c,"presets","[]"))
    @Synchronized fun write(c:Context,values:List<Preset>){
        val retired=read(c).map{it.token}.toSet()-values.take(50).map{it.token}.toSet()
        SecureSearchPrefs.put(c,"presets",encode(values))
        if(retired.isNotEmpty()){
            retired.forEach{SearchAlerts.cancel(c,it)}
            val db=Catalogue.get(c)
            Thread{runCatching{db.retireAlerts(retired)}}.start()
        }
    }
    @Synchronized fun update(c:Context,name:String,change:(Preset)->Preset)=write(c,read(c).map{if(it.name==name)change(it) else it})
}

/** Builds the word index for catalogues from before 1.0.8, in the background, a batch at a time. */
object SearchIndexer {
    private val running = AtomicBoolean(false)
    @Volatile var listener: (() -> Unit)? = null
    fun kick(context: Context) {
        val db = try { Catalogue.get(context) } catch (_: Exception) { return }
        if (!running.compareAndSet(false, true)) return
        Thread {
            try { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND); var more = true; var n = 0
                while (more && CatalogueKey.isCurrent(db.session)) { more = try { db.indexStep() } catch (_: Exception) { Thread.sleep(5000); true }; if (++n % 4 == 0 || !more) listener?.invoke(); Thread.sleep(40) }
            } catch (_: InterruptedException) { } finally { running.set(false) }
        }.apply { name = "search-index"; isDaemon = true }.start()
    }
}

object SearchAlerts {
    private const val CHANNEL = "alerts"
    const val EXTRA_PRESET = "uk.jj.dhtcrawlerpro.preset"
    private var lastCheck = 0L
    fun terms(c:Context,key:String)=SecureSearchPrefs.get(c,key).lineSequence().map{it.trim().take(100)}.filter{it.isNotEmpty()}.distinct().take(30).toList()
    fun cancel(c:Context,token:String){runCatching{c.getSystemService(NotificationManager::class.java).cancel(token,1)}}
    fun dismissAll(c:Context){
        val nm=c.getSystemService(NotificationManager::class.java)
        runCatching{nm.activeNotifications.filter{it.notification.channelId==CHANNEL}.forEach{nm.cancel(it.tag,it.id)}}
    }
    @Synchronized fun check(c:Context,force:Boolean=false){
        val now=android.os.SystemClock.elapsedRealtime()
        if(!CatalogueKey.isOpen || !force && lastCheck!=0L && now-lastCheck<20_000L)return
        lastCheck=now
        try {
            val db=Catalogue.get(c)
            val alerts=Presets.read(c).filter{it.alert}
            if(alerts.isEmpty())return
            val blocked=terms(c,"blocked")
            val allowed=terms(c,"allowed")
            val nm=c.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CHANNEL,"Saved-search alerts",NotificationManager.IMPORTANCE_DEFAULT))
            for(p in alerts){
                if(!CatalogueKey.isCurrent(db.session))return
                val (fresh,total)=db.collectAlerts(p,blocked,allowed)
                if(fresh==0 && p.pending==total)continue
                synchronized(Presets){
                    if(!CatalogueKey.isCurrent(db.session))return
                    val current=Presets.read(c).firstOrNull{it.token==p.token && it.alert}?:return@synchronized
                    Presets.update(c,current.name){it.copy(pending=total)}
                    if(total<=0)return@synchronized
                    val i=Intent(c,MainActivity::class.java).setIdentifier(p.token).putExtra(EXTRA_PRESET,p.token)
                        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    val open=PendingIntent.getActivity(c,0,i,PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                    val notice=Notification.Builder(c,CHANNEL).setSmallIcon(R.drawable.launcher_mono)
                        .setContentTitle("Saved search").setContentText("Open the app to view new matches.")
                        .setVisibility(Notification.VISIBILITY_SECRET).setContentIntent(open).setAutoCancel(true)
                        .setOnlyAlertOnce(true).setCategory(Notification.CATEGORY_RECOMMENDATION).build()
                    if(CatalogueKey.isCurrent(db.session))runCatching{nm.notify(p.token,1,notice)}
                }
            }
        }catch(_:Exception){lastCheck=0L}
    }
    fun clear(c:Context,p:Preset)=synchronized(Presets){
        Catalogue.get(c).acknowledge(p.token)
        Presets.update(c,p.name){it.copy(pending=0)}
        cancel(c,p.token)
    }
}
