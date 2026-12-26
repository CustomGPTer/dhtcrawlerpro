// SPDX-License-Identifier: GPL-3.0-only
// DHT Crawler Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.dhtcrawler

import android.app.Activity
import android.app.AlertDialog
import android.content.*
import android.graphics.*
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.*
import java.util.Locale

class MainActivity : Activity() {
    private val navy=Color.rgb(8,17,30); private val card=Color.rgb(17,31,50); private val line=Color.rgb(34,58,78); private val cyan=Color.rgb(5,209,224); private val green=Color.rgb(0,210,153); private val violet=Color.rgb(167,140,250); private val white=Color.rgb(232,243,254); private val muted=Color.rgb(145,165,190); private val english=Color.rgb(196,214,240)
    private val db:Catalogue get()=Catalogue.get(this); private val prefs by lazy {getSharedPreferences("settings",MODE_PRIVATE)}; private val handler=Handler(Looper.getMainLooper()); private lateinit var root:LinearLayout; private lateinit var content:LinearLayout
    private var page=0; private var step=0; private var compact=false; private var vpnDismissed=false; private var loaded=false; private var searchJob:Runnable?=null; private var activeCheck:java.util.concurrent.atomic.AtomicBoolean?=null;private var fileJob=false
    private val pinStore by lazy{LockStore(this)};private var unlocked=false;private var unlockInProgress=false;private var stoppedAt=0L;private var pendingDocument:Pair<Int,Uri>?=null;private var activeFileCancel:java.util.concurrent.atomic.AtomicBoolean?=null;private var foreground=false;private var refreshAfterUnlock=false;private var liveJob:Runnable?=null
    private val dialogs=LinkedHashSet<AlertDialog>();private val listExecutor=java.util.concurrent.Executors.newSingleThreadExecutor();@Volatile private var listGeneration=0L
    private val tabs=listOf("Home","Search","Recent","Favourites","Settings"); private val glyphs=listOf("◉","⌕","◷","☆","⚙")
    private var incomingAlert:String?=null
    private var readySession=-1L
    private var preparing=false
    @Suppress("DEPRECATION") override fun onCreate(state:Bundle?){
        super.onCreate(state)
        compact=prefs.getBoolean("compact",false)
        unlocked=!pinStore.enabled
        // Put back from recent apps or after Android closed the app, the last alert comes again. It has been dealt with.
        incomingAlert=intent?.takeIf{state==null&&it.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY==0}?.getStringExtra(SearchAlerts.EXTRA_PRESET)
        intent?.removeExtra(SearchAlerts.EXTRA_PRESET)
        updateSecureFlag()
        if(android.os.Build.VERSION.SDK_INT<35){window.statusBarColor=navy;window.navigationBarColor=navy}
        splash()
        if(!(application as ProApplication).cacheClean)toast("A temporary file could not be removed. Check storage and restart.")
    }
    override fun onNewIntent(i:Intent){
        super.onNewIntent(i)
        setIntent(i)
        incomingAlert=i.getStringExtra(SearchAlerts.EXTRA_PRESET)
        i.removeExtra(SearchAlerts.EXTRA_PRESET)
        if(loaded&&foreground)showAfterOpening()
    }
    override fun onResume(){
        super.onResume()
        foreground=true
        handler.removeCallbacks(backgroundLock)
        updateSecureFlag()
        if(loaded)showAfterOpening()
    }


    override fun onPause(){foreground=false;SearchIndexer.listener=null;liveJob?.let(handler::removeCallbacks);liveJob=null;super.onPause()}
    override fun onStop(){AndroidDht.cancel(activeCheck);CatalogueBiometrics.cancel(this);if(pinStore.enabled&&unlocked){stoppedAt=android.os.SystemClock.elapsedRealtime();if(::root.isInitialized)root.visibility=View.INVISIBLE;handler.removeCallbacks(backgroundLock);handler.postDelayed(backgroundLock,pinStore.timeout)};super.onStop()}
    /** Auto-lock while the app is in the background: forget the key once the lock time has passed (unless the crawler needs it). */
    private val backgroundLock=Runnable{if(!foreground&&pinStore.enabled&&lockDue()){unlocked=false;listGeneration++;activeFileCancel?.set(true);searchJob?.let(handler::removeCallbacks);CatalogueKey.lock(applicationContext,CrawlerService.alive)}}
    override fun onDestroy(){AndroidDht.cancel(activeCheck);CatalogueBiometrics.cancel(this);activeFileCancel?.set(true);handler.removeCallbacksAndMessages(null);if(!isChangingConfigurations&&pinStore.enabled)CatalogueKey.lock(applicationContext,CrawlerService.alive);listExecutor.shutdownNow();super.onDestroy()}
    private var keyLostShown=false
    private fun resetScreen() {
        listGeneration++
        readySession=-1
        page=0
        step=0
        stoppedAt=0
        pendingDocument=null
        pendingExport=null
        incomingAlert=null
        intent?.removeExtra(SearchAlerts.EXTRA_PRESET)
        exportFilter=SearchFilter()
        filt=SearchFilter()
        results=null
        countLine=null
        searchJob?.let(handler::removeCallbacks)
        searchJob=null
        liveJob?.let(handler::removeCallbacks)
        liveJob=null
        dialogs.toList().forEach{if(it.isShowing)it.dismiss()}
        dialogs.clear()
        if(::root.isInitialized){root.visibility=View.INVISIBLE;root.removeAllViews()}
        if(::content.isInitialized)content.removeAllViews()
    }
    private fun upgradeFailed(message:String){
        if(isFinishing||isDestroyed)return
        root.visibility=View.INVISIBLE
        dialogBuilder().setTitle("Update not finished").setMessage("$message\n\nYour catalogue has not been changed.")
            .setCancelable(false).setNegativeButton("Close app"){_,_->finishAndRemoveTask()}
            .setPositiveButton("Retry"){_,_->showAfterOpening()}.show()
    }
    private fun keyLost(){
        if(keyLostShown||isFinishing||isDestroyed)return
        keyLostShown=true
        root.visibility=View.INVISIBLE
        dialogBuilder().setTitle("Could not open the catalogue")
            .setMessage("The key, protected settings or database could not be read. Your files have been kept. Check free storage and unlock your phone, then retry. You can restore a backup from Settings after resetting.")
            .setCancelable(false).setNegativeButton("Close app"){_,_->finishAndRemoveTask()}
            .setPositiveButton("Retry"){_,_->keyLostShown=false;showAfterOpening()}
            .setNeutralButton("Reset…"){_,_->
                dialogBuilder().setTitle("Permanently erase local data?")
                    .setMessage("This removes the catalogue, lock, searches and filters. Other settings and external backups remain. The old catalogue cannot be recovered after this step.")
                    .setCancelable(false).setNegativeButton("Keep data"){_,_->keyLostShown=false;keyLost()}
                    .setPositiveButton("Erase"){_,_->
                        Thread {
                            val ok=runCatching{CatalogueKey.erase(applicationContext)}.isSuccess
                            runOnUiThread{
                                if(isFinishing||isDestroyed)return@runOnUiThread
                                keyLostShown=false
                                resetScreen()
                                unlocked=ok
                                if(!ok)toast("Erase incomplete. Please retry.")
                                showAfterOpening()
                            }
                        }.start()
                    }.show()
            }.show()
    }
    private fun lockDue()=pinStore.enabled&&(!unlocked||CatalogueKey.uiLocked||
        (stoppedAt!=0L&&android.os.SystemClock.elapsedRealtime()-stoppedAt>=pinStore.timeout))





    private fun updateSecureFlag(){if(pinStore.enabled)window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)else window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)}
    private fun dialogBuilder():AlertDialog.Builder=object:AlertDialog.Builder(this){override fun create():AlertDialog{val d=super.create();dialogs.removeAll{!it.isShowing};dialogs.add(d);if(pinStore.enabled)d.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);return d}}
    private fun launchUnlock(){if(unlockInProgress||!loaded||isFinishing||isDestroyed)return;unlocked=false;CatalogueKey.lock(this,CrawlerService.alive);stoppedAt=0;listGeneration++;AndroidDht.cancel(activeCheck);CatalogueBiometrics.cancel(this);searchJob?.let(handler::removeCallbacks);activeFileCancel?.set(true);dialogs.toList().forEach{if(it.isShowing)it.dismiss()};dialogs.clear();if(::root.isInitialized)root.visibility=View.INVISIBLE;if(!foreground)return;unlockInProgress=true;try{startActivityForResult(Intent(this,UnlockActivity::class.java),47)}catch(_:Exception){finishAndRemoveTask()}}
    private fun showAfterOpening(){
        if(!loaded||!foreground||isFinishing||isDestroyed||preparing||keyLostShown||unlockInProgress)return
        if(lockDue()){launchUnlock();return}
        stoppedAt=0
        if(!Catalogue.isCurrent(readySession)){
            preparing=true
            val upgrading=CatalogueUpgrade.needed(this)
            val upgradeLine=if(upgrading)text("Updating your catalogue…",15,white) else null
            val upgradeDialog=upgradeLine?.let{line->val p=col(22);p.addView(ProgressBar(this).apply{isIndeterminate=true},LinearLayout.LayoutParams(dp(40),dp(40)).apply{gravity=Gravity.CENTER_HORIZONTAL});add(p,line);dialogBuilder().setTitle("One-time update").setView(p).setCancelable(false).create().also{it.show()}}
            listExecutor.execute{
                var upgradeError:String?=null
                var heldAdded=0
                val generation=try{
                    // The key is still made and kept for the password lock, even though the catalogue is not encrypted.
                    if(!CatalogueKey.passwordOn(this))CatalogueKey.ensure(this).fill(0)
                    if(upgrading)try{heldAdded=CatalogueUpgrade.run(this){msg->runOnUiThread{upgradeLine?.text=msg}}}catch(e:CatalogueKey.Locked){throw e}catch(e:Exception){upgradeError=(e as? java.io.IOException)?.message?:"The catalogue could not be updated. Check free storage and try again.";throw e}
                    val opened=db
                    opened.ftsReady() // Opens and migrates on a worker before rendering anything.
                    Presets.read(this)
                    opened.session
                }catch(_:Exception){null}
                runOnUiThread{
                    preparing=false
                    if(upgradeDialog?.isShowing==true)upgradeDialog.dismiss()
                    if(!foreground||isFinishing||isDestroyed)return@runOnUiThread
                    if(lockDue()){launchUnlock();return@runOnUiThread}
                    upgradeError?.let{msg->upgradeFailed(msg);return@runOnUiThread}
                    if(generation==null){keyLost();return@runOnUiThread}
                    if(heldAdded>0)toast(String.format(Locale.UK,"Added %,d entries found while the app was locked",heldAdded))
                    readySession=generation
                    refreshAfterUnlock=true
                    showAfterOpening()
                }
            }
            return
        }
        root.visibility=View.VISIBLE
        val opened=db
        var ready=opened.ftsReady()
        SearchIndexer.listener={
            if(!ready && runCatching{opened.ftsReady()}.getOrDefault(false)){
                ready=true
                runOnUiThread{if(page==1&&foreground&&!lockDue()&&dialogs.none{it.isShowing})refreshResults()}
            }
        }
        SearchIndexer.kick(this)
        TranslationWorker.kick(this)
        listExecutor.execute{if(Catalogue.isCurrent(opened.session))SearchAlerts.check(applicationContext,true)}
        if(!prefs.getBoolean("onboard",false)){onboarding();return}
        incomingAlert?.let{token->incomingAlert=null;openPreset(token);refreshAfterUnlock=true}
        if(pendingDocument!=null||refreshAfterUnlock||(!fileJob&&dialogs.none{it.isShowing})){
            refreshAfterUnlock=false
            screen()
            pendingDocument?.let{pendingDocument=null;dispatchDocument(it.first,it.second)}
        }
    }
    private fun dp(x:Int)=(x*resources.displayMetrics.density+0.5f).toInt()
    private fun box(colour:Int=card,radius:Int=22,stroke:Int=line)=GradientDrawable().apply {setColor(colour);cornerRadius=dp(radius).toFloat();if(stroke!=0)setStroke(dp(1),stroke)}
    private fun gradient(radius:Int=18)=GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,intArrayOf(cyan,green)).apply{cornerRadius=dp(radius).toFloat()}
    private fun text(s:String,size:Int=15,col:Int=white,bold:Boolean=false)=TextView(this).apply{this.text=s;textSize=size.toFloat();setTextColor(col);if(bold)setTypeface(Typeface.DEFAULT,Typeface.BOLD);setLineSpacing(dp(3).toFloat(),1f);includeFontPadding=true}
    private fun col(pad:Int=0)=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(pad),dp(pad),dp(pad),dp(pad))}
    private fun row()=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL}
    private fun gap(n:Int)=Space(this).apply{layoutParams=LinearLayout.LayoutParams(1,dp(n))}
    private fun margin(v:View,top:Int=10) {v.layoutParams=LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(top)}}
    private fun add(parent:LinearLayout,v:View,top:Int=10) {margin(v,top);parent.addView(v)}
    private fun button(label:String,primary:Boolean=true,action:()->Unit)=text(label,16,if(primary)navy else cyan,true).apply{gravity=Gravity.CENTER;minHeight=dp(53);setPadding(dp(14),dp(10),dp(14),dp(10));background=if(primary)gradient() else box(Color.rgb(12,32,45),16,Color.rgb(24,85,100));isClickable=true;isFocusable=true;setOnClickListener{action()}}
    private fun panel(title:String,body:String?=null)=col(17).apply{background=box();addView(text(title,18,white,true));if(body!=null)add(this,text(body,14,muted),6)}
    private fun base() { root=col();root.background=Backdrop(); if(android.os.Build.VERSION.SDK_INT>=35) root.setOnApplyWindowInsetsListener { v,insets -> val p=insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime());v.setPadding(p.left,p.top,p.right,p.bottom);insets };if(pinStore.enabled&&stoppedAt!=0L)root.visibility=View.INVISIBLE;setContentView(root) }
    private fun splash(){base();root.gravity=Gravity.CENTER;val art=NetworkArt();root.addView(art,LinearLayout.LayoutParams(dp(200),dp(190)));val name=text("DHT Crawler Pro",33,white,true);name.gravity=Gravity.CENTER;root.addView(name);val tag=text("Privacy by design",16,cyan);tag.gravity=Gravity.CENTER;root.addView(tag);art.alpha=0.1f;art.scaleX=.86f;art.scaleY=.86f;art.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(1200).start();handler.postDelayed({if(!isFinishing&&!isDestroyed){loaded=true;showAfterOpening()}},2000)}
    private fun scroll(parent:LinearLayout):LinearLayout {val sc=ScrollView(this).apply{isFillViewport=false;clipToPadding=false};val c=col(20);c.setPadding(dp(20),dp(8),dp(20),dp(22));sc.addView(c);parent.addView(sc,LinearLayout.LayoutParams(-1,0,1f));return c}
    private fun onboarding(){base();val header=col(20);header.addView(text("Step ${step+1} of 4  ·  ${listOf("Welcome","Your index","Privacy","Ready")[step]}",15,cyan,true));val progress=row();repeat(4){i->progress.addView(View(this).apply{background=if(i<=step)gradient(4) else box(line,4,0)},LinearLayout.LayoutParams(0,dp(5),1f).apply{rightMargin=dp(5)})};add(header,progress,10);root.addView(header);val c=scroll(root);val art=NetworkArt();art.background=box();c.addView(art,LinearLayout.LayoutParams(-1,dp(205)));val titles=listOf("Discover your own index","Your searchable collection","Your privacy matters","You're ready to begin");val descriptions=listOf("A private catalogue for your BitTorrent metadata and magnet links.","Import torrent files or magnet links, or switch on the background crawler to discover public torrents for you. Search names, filenames and infohashes instantly.","Your catalogue stays on your phone. DHT checks and the optional background crawler only exchange lookups and torrent details with the DHT. Your chosen torrent client handles downloads.","Start with an empty catalogue. Add something you know and find it again whenever you need it.");add(c,text(titles[step],30,white,true),22);add(c,text(descriptions[step],16,muted),9);add(c,panel(listOf("Local by design","Organised automatically","VPN awareness","Your collection, your control")[step],listOf("No accounts, advertisements or cloud database.","Search, categorise, favourite and manage your own entries.","A dismissible reminder indicates when Android reports no active VPN. It is not a guarantee of anonymity.","Remove an individual entry or clear the catalogue at any time.")[step]),22);val footer=row();footer.setPadding(dp(20),dp(10),dp(20),dp(15));if(step>0)footer.addView(button("‹ Back",false){step--;onboarding()},LinearLayout.LayoutParams(0,-2,1f));footer.addView(button(if(step==3)"Get started  →" else "Next  →"){if(step==3){prefs.edit().putBoolean("onboard",true).apply();screen()}else{step++;onboarding()}},LinearLayout.LayoutParams(0,-2,1.6f).apply{leftMargin=dp(12)});root.addView(footer)}
    private fun screen(){if(isFinishing||isDestroyed)return;if(lockDue()){if(!unlockInProgress)launchUnlock();return};searchJob?.let(handler::removeCallbacks);searchJob=null;liveJob?.let(handler::removeCallbacks);liveJob=null;listGeneration++;base();val header=col(20);header.setPadding(dp(20),dp(12),dp(20),dp(7));header.addView(text(if(page==0)"DHT CRAWLER PRO" else "DHT CRAWLER PRO  /  ${tabs[page].uppercase(Locale.ROOT)}",12,cyan,true));if(page!=1){countLine=null;results=null};if(page!=1)add(header,text(if(page==0)"Your network index" else tabs[page],29,white,true),4) else searchHeader(header);root.addView(header);content=scroll(root);when(page){0->home();1->search();2->recent();3->favourites();4->settings()};val nav=row();nav.background=box(Color.rgb(9,20,34),0,0);for(i in tabs.indices){val item=col(4);item.gravity=Gravity.CENTER;val icon=text(glyphs[i],25,if(i==page)cyan else muted,true);icon.gravity=Gravity.CENTER;item.addView(icon);val label=text(tabs[i],11,if(i==page)cyan else muted,i==page);label.gravity=Gravity.CENTER;item.addView(label);item.contentDescription=tabs[i];item.isClickable=true;item.setOnClickListener{page=i;screen()};nav.addView(item,LinearLayout.LayoutParams(0,dp(66),1f))};root.addView(nav)}
    private fun vpnActive():Boolean = try {
        val cm=getSystemService(ConnectivityManager::class.java)
        cm.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN)==true
    }catch(_:Exception){false}
    private fun home(){if(!vpnActive()&&!vpnDismissed&&prefs.getBoolean("vpnNotice",true)){val p=panel("VPN not detected","Android does not report an active VPN. Your IP address may be visible when a DHT check or torrent client connects.");add(p,button("Dismiss",false){vpnDismissed=true;screen()},12);add(content,p,6)};val hero=panel("Local index");hero.addView(NetworkArt(),LinearLayout.LayoutParams(-1,dp(135)));val total=text("%,d".format(Locale.UK,db.count()),43,cyan,true);add(hero,total,0);add(hero,text("Items in your catalogue",15,muted),0);add(content,hero,12);add(content,crawlerPanel(total),12);val r=row();r.addView(button("＋ Magnet"){addMagnet()},LinearLayout.LayoutParams(0,-2,1f));r.addView(button("Import torrent",false){pickFile()},LinearLayout.LayoutParams(0,-2,1f).apply{leftMargin=dp(9)});add(content,r,14);add(content,panel("Your data stays here","No cloud storage, tracking or accounts. Open an entry to request a limited DHT availability check, or let the background crawler fill your index."),17);add(content,text("Recently added",20,white,true),22);val p=content;val g=++listGeneration;loadList(p,g,{visibleList(limit=6)}){renderEntries(p,it)}}
    private var filt=SearchFilter()
    private var countLine:TextView?=null
    private val cleanOn get()=prefs.getBoolean("cleanTitles",true)
    private val groupOn get()=prefs.getBoolean("groupVersions",true)
    private val trackersOn get()=prefs.getBoolean("trackers",false)
    private fun display(e:Entry)=if(cleanOn)CleanTitle.clean(e.title) else e.title
    private fun terms(key:String)=SearchAlerts.terms(this,key)
    private fun visibleList(limit:Int=150)=db.search(SearchFilter(sort="Newest"),limit,0,terms("blocked"),terms("allowed"))
    private val GB=1024L*1024*1024
    private val sizeOptions=listOf("Any size" to (-1L to -1L),"Under 1 GB" to (-1L to GB),"1–5 GB" to (GB to 5*GB),"5–20 GB" to (5*GB to 20*GB),"20 GB+" to (20*GB to -1L))
    private val seedOptions=listOf(0,1,10,50,100)
    private val seenOptions=listOf("Any time" to 0L,"Last 24 hours" to 86_400_000L,"Last 7 days" to 7*86_400_000L,"Last 30 days" to 30*86_400_000L)
    private val hideOptions=listOf("Dead torrents (no seeds or peers reported)","Ones you've already opened","Ones you've marked as junk")
    private fun gb(n:Long)=if(n%GB==0L)"${n/GB} GB" else String.format(Locale.UK,"%.1f GB",n.toDouble()/GB)
    private fun sizeLabel(f:SearchFilter):String{sizeOptions.firstOrNull{it.second==(f.minBytes to f.maxBytes)}?.let{return if(it.first=="Any size")"Size" else it.first};return when{f.minBytes>=0&&f.maxBytes>=0->"${gb(f.minBytes)}–${gb(f.maxBytes)}";f.minBytes>=0->"${gb(f.minBytes)}+";else->"Under ${gb(f.maxBytes)}"}}
    private fun typeLabel(f:SearchFilter)=when(f.types.size){0->"Type";1->Categories.label(f.types.first());else->"${Categories.label(Categories.all.first{it in f.types})} +${f.types.size-1}"}
    private fun seedsLabel(f:SearchFilter)=(if(f.minSeeds>0)"${f.minSeeds}+ seeds" else "Seeds")+(if(f.fresh)" · fresh" else "")
    private fun seenLabel(f:SearchFilter)=seenOptions.firstOrNull{it.second==f.seenWithin}?.first?.takeIf{f.seenWithin>0}?.removePrefix("Last ")?.let{"New: $it"}?:"First seen"
    private fun qualityLabel(f:SearchFilter)=when(f.quality.size){0->"Quality";1->f.quality.first();else->"${Quality.tags.first{it in f.quality}} +${f.quality.size-1}"}
    private fun hideCount(f:SearchFilter)=listOf(f.hideDead,f.hideOpened,f.hideJunk).count{it}
    private fun hideActive(f:SearchFilter)=f.hideDead||f.hideOpened||!f.hideJunk
    private fun filterSummary(f:SearchFilter)=listOfNotNull(f.query.ifBlank{"All keywords"},f.types.takeIf{it.isNotEmpty()}?.joinToString("/"){Categories.label(it)},sizeLabel(f).takeIf{it!="Size"},seedsLabel(f).takeIf{it!="Seeds"},seenLabel(f).takeIf{it!="First seen"},f.quality.takeIf{it.isNotEmpty()}?.joinToString("/"),f.sort).joinToString(" · ")
    private fun chip(label:String,active:Boolean,action:()->Unit)=text(label,14,if(active)white else muted,active).apply{gravity=Gravity.CENTER;setSingleLine(true);setPadding(dp(14),dp(7),dp(14),dp(7));background=if(active)box(Color.rgb(6,78,92),16,cyan) else box(Color.rgb(12,25,40),16,line);isClickable=true;isFocusable=true;contentDescription=label;setOnClickListener{action()}}
    private fun sheet(b:AlertDialog.Builder){val d=b.create();d.window?.setGravity(Gravity.BOTTOM);d.show();d.window?.setLayout(-1,-2)}
    private fun pick(title:String,options:List<String>,current:Int,neutral:Pair<String,()->Unit>?=null,action:(Int)->Unit){val b=dialogBuilder().setTitle(title).setSingleChoiceItems(options.toTypedArray(),current){d,i->d.dismiss();action(i)}.setNegativeButton("Cancel",null);if(neutral!=null)b.setNeutralButton(neutral.first){_,_->neutral.second()};sheet(b)}
    private fun pickMany(title:String,options:List<String>,checked:BooleanArray,action:(BooleanArray)->Unit){sheet(dialogBuilder().setTitle(title).setMultiChoiceItems(options.toTypedArray(),checked){_,i,v->checked[i]=v}.setNegativeButton("Cancel",null).setNeutralButton("Clear"){_,_->action(BooleanArray(options.size))}.setPositiveButton("Apply"){_,_->action(checked)})}
    private fun applyFilter(f:SearchFilter){filt=f;screen()}
    private fun customSize(){val c=col(12)
        fun field(h:String,v:Long)=EditText(this).apply{hint=h;inputType=android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL;setSingleLine(true);if(v>=0)setText(String.format(Locale.UK,"%.2f",v.toDouble()/GB).trimEnd('0').trimEnd('.'))}
        val lo=field("From (GB), blank for none",filt.minBytes);val hi=field("Up to (GB), blank for none",filt.maxBytes);c.addView(lo);add(c,hi)
        dialogBuilder().setTitle("Custom size").setView(c).setNegativeButton("Cancel",null).setPositiveButton("Apply"){_,_->
            fun bytes(t:EditText)=t.text.toString().trim().replace(',','.').toDoubleOrNull()?.takeIf{it>=0&&it<1_000_000}?.let{(it*GB).toLong()}?:-1L
            var a=bytes(lo);var b=bytes(hi);if(a>=0&&b>=0&&b<a){val t=a;a=b;b=t};applyFilter(filt.copy(minBytes=a,maxBytes=b))}.show()}
    private fun searchHeader(header:LinearLayout){
        val top=row()
        val input=EditText(this).apply{setTextColor(white);setHintTextColor(muted);hint=if(TranslationSettings.enabled(this@MainActivity))"Search titles (English works too), files or hashes" else "Search titles, files or hashes";textSize=16f;setSingleLine(true);imeOptions=android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH;filters=arrayOf(android.text.InputFilter.LengthFilter(500));setPadding(dp(16),dp(11),dp(16),dp(11));background=box();setText(filt.query)}
        top.addView(input,LinearLayout.LayoutParams(0,-2,1f))
        val menu=text("⋮",26,cyan,true).apply{gravity=Gravity.CENTER;setPadding(dp(12),dp(4),dp(6),dp(4));contentDescription="Search menu";isClickable=true;setOnClickListener{searchMenu()}};top.addView(menu)
        add(header,top,10)
        val chips=row();fun c(v:View){chips.addView(v,LinearLayout.LayoutParams(-2,-2).apply{rightMargin=dp(7)})}
        if(filt.active)c(chip("✕ Clear",true){applyFilter(SearchFilter(query=filt.query,sort=filt.sort))})
        c(chip(typeLabel(filt),filt.types.isNotEmpty()){val ck=BooleanArray(Categories.all.size){Categories.all[it] in filt.types};pickMany("Type",Categories.all.map{Categories.label(it)},ck){v->applyFilter(filt.copy(types=Categories.all.filterIndexed{i,_->v[i]}.toSet()))}})
        c(chip(sizeLabel(filt),filt.minBytes>=0||filt.maxBytes>=0){val cur=sizeOptions.indexOfFirst{it.second==(filt.minBytes to filt.maxBytes)};pick("Size",sizeOptions.map{it.first}+"Custom range…",if(cur>=0)cur else sizeOptions.size){i->if(i==sizeOptions.size)customSize() else applyFilter(filt.copy(minBytes=sizeOptions[i].second.first,maxBytes=sizeOptions[i].second.second))}})
        c(chip(seedsLabel(filt),filt.minSeeds>0||filt.fresh){pick("Seeds · DHT estimates",seedOptions.map{if(it==0)"Any seeds" else "$it+ seeds"},seedOptions.indexOf(filt.minSeeds).coerceAtLeast(0),(if(filt.fresh)"Fresh only: on" else "Fresh only: off") to {applyFilter(filt.copy(fresh=!filt.fresh))}){i->applyFilter(filt.copy(minSeeds=seedOptions[i]))}})
        c(chip(seenLabel(filt),filt.seenWithin>0){pick("First seen",seenOptions.map{it.first},seenOptions.indexOfFirst{it.second==filt.seenWithin}.coerceAtLeast(0)){i->applyFilter(filt.copy(seenWithin=seenOptions[i].second))}})
        c(chip(qualityLabel(filt),filt.quality.isNotEmpty()){val ck=BooleanArray(Quality.tags.size){Quality.tags[it] in filt.quality};pickMany("Quality · read from the title",Quality.tags,ck){v->applyFilter(filt.copy(quality=Quality.tags.filterIndexed{i,_->v[i]}.toSet()))}})
        c(chip(if(hideActive(filt))"Hide · ${hideCount(filt)}" else "Hide",hideActive(filt)){val ck=booleanArrayOf(filt.hideDead,filt.hideOpened,filt.hideJunk);pickMany("Hide",hideOptions,ck){v->applyFilter(filt.copy(hideDead=v[0],hideOpened=v[1],hideJunk=v[2]))}})
        c(chip("Sort: ${filt.sort}",filt.sort!="Best match"){pick("Sort",SearchFilter.sorts,SearchFilter.sorts.indexOf(filt.sort).coerceAtLeast(0)){i->applyFilter(filt.copy(sort=SearchFilter.sorts[i]))}})
        c(chip(if(groupOn)"✓ Group versions" else "Group versions",groupOn){prefs.edit().putBoolean("groupVersions",!groupOn).apply();screen()})
        val hs=HorizontalScrollView(this).apply{isHorizontalScrollBarEnabled=false;clipToPadding=false;addView(chips)};add(header,hs,9)
        val line=text("Whole words · use * for word starts, \"quotes\" for a phrase, -word to exclude",12,muted);countLine=line;add(header,line,6)
        input.setOnEditorActionListener{_,action,_->if(action==android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH){rememberSearch(filt.query);searchJob?.let(handler::removeCallbacks);searchJob=null;getSystemService(android.view.inputmethod.InputMethodManager::class.java).hideSoftInputFromWindow(input.windowToken,0);refreshResults();true}else false}
        input.addTextChangedListener(object:TextWatcher{override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int){};override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){filt=filt.copy(query=s?.toString()?:"");searchJob?.let(handler::removeCallbacks);searchJob=Runnable{refreshResults()};handler.postDelayed(searchJob!!,250)};override fun afterTextChanged(s:Editable?) {}})
    }
    private var results:LinearLayout?=null
    private fun search(){val r=col();results=r;add(content,r,0);refreshResults()}
    private fun refreshResults(){val r=results?:return;r.removeAllViews();renderList(r,filt,groupOn,true)}
    private fun searchMenu(){val items=mutableListOf("Save this search","Saved searches");if(prefs.getBoolean("historyEnabled",false))items+="Search history";items+="Export these results…";choose("Search",items){when(it){"Save this search"->saveSearch();"Saved searches"->showPresets();"Search history"->showHistory();else->exportStart(true)}}}
    private fun indexNote():String?{if(db.ftsReady())return null;val (done,all)=db.indexProgress();val pct=if(all<=0)0 else (done*100/all).toInt();return "Building the word index ($pct%). Until it's ready, words also match inside longer words."}
    private fun renderList(p:LinearLayout,f:SearchFilter,grouping:Boolean,showCount:Boolean){
        val generation=++listGeneration;var offset=0;val shown=HashSet<String>();val qterms=QueryText.parse(f.query);val blocked=terms("blocked");val allowed=terms("allowed")
        if(showCount){countLine?.text=getString(R.string.searching);listExecutor.execute{if(generation!=listGeneration)return@execute;val line=try{val (n,g)=db.countMatches(f,blocked,allowed);val note=indexNote();(if(n==0)"No results" else String.format(Locale.UK,"%,d %s",n,if(n==1)"result" else "results")+(if(grouping&&g<n)String.format(Locale.UK," · %,d %s",g,if(g==1)"title" else "titles") else ""))+(if(note!=null)"\n$note" else "")}catch(_:Exception){null};runOnUiThread{if(generation==listGeneration&&line!=null)countLine?.text=line}}}
        fun append(){val loading=text("Loading catalogue…",14,muted);add(p,loading);if(listExecutor.isShutdown)return
            listExecutor.execute{if(generation!=listGeneration)return@execute
                try{val list=db.search(f,100,offset,blocked,allowed);val counts=if(grouping)db.versionCounts(f,list.mapNotNull{it.gkey.ifEmpty{null}},blocked,allowed) else emptyMap()
                    runOnUiThread{if(generation!=listGeneration||isFinishing||isDestroyed||(pinStore.enabled&&!unlocked))return@runOnUiThread;p.removeView(loading)
                        if(offset==0&&list.isEmpty())add(p,panel("No matching entries",if(page==1)"Try fewer words, a word start with *, or clear some filters. Check your keyword filters in Settings." else "Nothing here yet."),10)
                        for(e in list){val k=e.gkey.ifEmpty{"#"+e.hash};if(grouping&&!k.startsWith("#")&&!shown.add(k))continue;entryCard(p,e,qterms,if(grouping)counts[k]?:0 else 0,f)}
                        offset+=list.size;if(list.size==100){val more=button("Load more",false){};more.setOnClickListener{p.removeView(more);append()};add(p,more)}}
                }catch(_:Exception){runOnUiThread{if(generation==listGeneration&&!isFinishing&&!isDestroyed){p.removeView(loading);add(p,panel("Unable to load catalogue","Try again or return to the Home screen."))}}}}}
        append()
    }
    private fun recent(){add(content,text("Your latest imports and crawler finds, newest first.",14,muted),4);renderList(content,SearchFilter(sort="Newest"),false,false)}
    private fun favourites(){add(content,text("Keep regularly used entries close at hand. Swipe a card sideways to add or remove a favourite.",14,muted),4);renderList(content,SearchFilter(favourites=true,hideJunk=false,sort="Newest"),false,false)}
    private fun loadList(p:LinearLayout,generation:Long,load:()->List<Entry>,done:(List<Entry>)->Unit){val loading=text("Loading catalogue…",14,muted);add(p,loading);if(listExecutor.isShutdown)return;listExecutor.execute{if(Thread.currentThread().isInterrupted||generation!=listGeneration)return@execute;try{val list=load();runOnUiThread{if(generation==listGeneration&&!isFinishing&&!isDestroyed&&(!pinStore.enabled||unlocked)){p.removeView(loading);done(list)}}}catch(_:Exception){runOnUiThread{if(generation==listGeneration&&!isFinishing&&!isDestroyed){p.removeView(loading);add(p,panel("Unable to load catalogue","Try again or return to the Home screen."))}}}}}
    private fun renderEntries(p:LinearLayout,entries:List<Entry>){if(entries.isEmpty())add(p,panel("Nothing here yet","Import a torrent file or magnet link to begin building your private catalogue."),10);else entries.forEach{entryCard(p,it,emptyList(),0,null)}}
    private fun highlight(s:String,t:List<Term>):CharSequence{if(t.isEmpty())return s;val ranges=QueryText.highlights(s,t);if(ranges.isEmpty())return s;val sp=android.text.SpannableString(s);for(r in ranges){val end=minOf(r.last+1,s.length);if(r.first>=end)continue;sp.setSpan(android.text.style.ForegroundColorSpan(cyan),r.first,end,android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);sp.setSpan(android.text.style.BackgroundColorSpan(Color.argb(55,5,209,224)),r.first,end,android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)};return sp}
    private fun publicEntry(entry:Entry):Entry? {
        if(lockDue()||!foreground)return null
        val current=try{db.get(entry.hash)}catch(_:Exception){null}
        if(current==null){toast("Entry unavailable. Refresh your catalogue.");return null}
        if(current.privateTorrent){toast("Private or unverified entry. Use the original torrent file.");return null}
        return current
    }
    private fun copyMagnet(e:Entry){
        val current=publicEntry(e)?:return
        val clip=ClipData.newPlainText("Magnet",magnet(current))
        clip.description.extras=android.os.PersistableBundle().apply{putBoolean("android.content.extra.IS_SENSITIVE",true)}
        getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
        toast("Magnet copied")
    }
    @android.annotation.SuppressLint("ClickableViewAccessibility") private fun entryCard(p:LinearLayout,e:Entry,qterms:List<Term>,versions:Int,f:SearchFilter?){
        val item=col(if(compact)12 else 16);item.background=box();val head=row();val shownTitle=display(e)
        val title=text("",if(compact)15 else 17,white,true);title.text=highlight(shownTitle,qterms);head.addView(title,LinearLayout.LayoutParams(0,-2,1f))
        var fav=e.favourite;val star=text(if(fav)"★" else "☆",24,if(fav)violet else muted,true);star.setPadding(dp(10),dp(1),dp(4),dp(1));star.contentDescription="Toggle favourite"
        fun toggle(){fav=!fav;star.text=if(fav)"★" else "☆";star.setTextColor(if(fav)violet else muted);val v=fav;listExecutor.execute{try{db.favourite(e.hash,v)}catch(_:Exception){}};toast(if(v)"Added to favourites" else "Removed from favourites")}
        star.setOnClickListener{toggle()};head.addView(star);item.addView(head)
        if(cleanOn&&shownTitle!=e.title)add(item,text(e.title,11,muted),2)
        if(e.titleEn.isNotEmpty()&&TranslationSettings.showEnglish(this))add(item,text("",if(compact)13 else 14,english).apply{text=highlight("EN  ${e.titleEn}",qterms)},4)
        val files=e.fileCount;add(item,text(listOfNotNull(Categories.label(e.category),formatSize(e.size),if(files>1)String.format(Locale.UK,"%,d files",files) else null,if(e.crawled)"Crawled" else null,if(e.junk)"Junk" else null,if(e.privateTorrent)"Private or unverified" else null,if(e.incomplete)"Partial file list" else null).joinToString("  ·  "),14,cyan),5)
        add(item,text(status(e),12,if((e.peers>0||e.seeds>0)&&System.currentTimeMillis()-e.checked<86_400_000L)green else muted),5)
        if(versions>1&&f!=null)add(item,text(String.format(Locale.UK,"▸  %,d versions",versions),13,violet,true).apply{setPadding(0,dp(4),0,dp(2));isClickable=true;setOnClickListener{showVersions(e,f)}},4)
        if(!compact)add(item,text("${e.hash.take(12)}…${if(!e.privateTorrent)"   ·   Hold to copy magnet" else ""}",12,muted),3)
        var swiped=false
        val detector=android.view.GestureDetector(this,object:android.view.GestureDetector.SimpleOnGestureListener(){override fun onFling(e1:android.view.MotionEvent?,e2:android.view.MotionEvent,vx:Float,vy:Float):Boolean{if(e1==null)return false;val dx=e2.x-e1.x;val dy=e2.y-e1.y;if(kotlin.math.abs(dx)>dp(80)&&kotlin.math.abs(dx)>kotlin.math.abs(dy)*2&&kotlin.math.abs(vx)>dp(350)){swiped=true;item.animate().translationX(if(dx>0)dp(56).toFloat() else -dp(56).toFloat()).setDuration(110).withEndAction{item.animate().translationX(0f).setDuration(170).start()}.start();toggle();return true};return false}})
        item.setOnTouchListener{_,ev->if(ev.actionMasked==android.view.MotionEvent.ACTION_DOWN)swiped=false;detector.onTouchEvent(ev);false}
        item.setOnClickListener{if(swiped)return@setOnClickListener;if(page==1)rememberSearch(filt.query);details(e,f)}
        item.setOnLongClickListener{if(swiped)return@setOnLongClickListener false;copyMagnet(e);true}
        add(p,item,9)
    }
    private fun showVersions(e:Entry,f:SearchFilter){val box=col(8);val list=col();box.addView(list);val scroll=ScrollView(this);scroll.addView(box);val d=dialogBuilder().setTitle(display(e).take(80)).setView(scroll).setNegativeButton("Close",null).create();d.show();val g=listGeneration
        listExecutor.execute{val items=try{db.versions(f,e.gkey.ifEmpty{e.groupKey},terms("blocked"),terms("allowed"))}catch(_:Exception){emptyList()};runOnUiThread{if(!d.isShowing||g!=listGeneration)return@runOnUiThread;add(list,text(String.format(Locale.UK,"%,d versions, most seeds first",items.size),13,muted),4);items.forEach{v->entryCard(list,v,QueryText.parse(f.query),0,null)}}}}
    private fun status(e:Entry):String {if(e.privateTorrent)return "Public checks disabled";if(e.checked==0L)return if(e.lastAttempt>0L)"Availability unknown" else "Availability not checked";val parts=mutableListOf<String>();if(e.seeds>=0)parts.add("~${e.seeds} seeds");if(e.peers>=0)parts.add("${e.peers} peer reports");if(parts.isEmpty())parts.add("Availability unknown");if(System.currentTimeMillis()-e.checked>=86_400_000L)parts.add("stale");if(e.lastAttempt>e.checked)parts.add("last attempt inconclusive");return parts.joinToString(" · ")}
    private fun formatSize(n:Long):String{if(n<0)return "Size unknown";if(n<1024)return "$n B";val units=listOf("KB","MB","GB","TB","PB");var x=n.toDouble()/1024;var i=0;while(x>=1024&&i<units.lastIndex){x/=1024;i++};return String.format(Locale.UK,"%.1f %s",x,units[i])}
    private fun magnet(e:Entry)=Magnets.link(e,trackersOn)
    private fun details(shownEntry:Entry,f:SearchFilter?=null){val e=try{db.get(shownEntry.hash)}catch(_:Exception){null}?:run{toast("Entry unavailable");return};if(!e.opened)listExecutor.execute{try{db.markOpened(e.hash)}catch(_:Exception){}}
        val c=col(16);val clean=display(e);c.addView(text(clean,22,white,true));if(clean!=e.title)add(c,text("Original name\n${e.title}",13,muted),6);if(e.titleEn.isNotEmpty())add(c,text("English: ${e.titleEn}",16,english),6);add(c,text(listOfNotNull(Categories.label(e.category),formatSize(e.size),if(e.fileCount>1)String.format(Locale.UK,"%,d files",e.fileCount) else null,if(e.crawled)"Crawled" else "Imported").joinToString(" · "),15,cyan));add(c,text("First seen: ${java.text.SimpleDateFormat("dd/MM/yyyy HH:mm",Locale.UK).format(java.util.Date(e.added))}",13,muted),6);add(c,text("Infohash\n${e.hash}\n\n${status(e)}",14,muted));if(e.checked>0)add(c,text("Checked: ${java.text.SimpleDateFormat("dd/MM/yyyy HH:mm",Locale.UK).format(java.util.Date(e.checked))}\nDHT reports are estimates, not guaranteed current seeders.",12,muted));if(e.incomplete)add(c,text("Only part of the file list is stored. Search and export cover the saved names.",13,muted));if(e.files.isNotBlank())add(c,text("${if(e.files.length>15000)"Files (preview)" else "Files"}\n${e.files.take(15000)}${if(e.files.length>15000)"\n…" else ""}",14,white));val scroll=ScrollView(this);scroll.addView(c);val d=dialogBuilder().setView(scroll).setNegativeButton("Close",null).setNeutralButton("Delete"){_,_->confirmDelete(e)}.create()
        if(e.privateTorrent){
            add(c,text("Private or unverified torrent. Public checks and magnet actions are disabled. Open the original .torrent in a trusted client. For older imports, reimport the original file here to verify its private flag.",14,cyan))
        }else{
            add(c,button("Check DHT availability",false){d.dismiss();confirmCheck(e)});add(c,button("Open in torrent client"){openMagnet(e)});if(prefs.getString("preferredClient","").orEmpty().isNotEmpty())add(c,button("Choose another client",false){openMagnet(e,true)});add(c,button("Copy magnet",false){copyMagnet(e)});add(c,button("Share magnet",false){val current=publicEntry(e)?:return@button;startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply{type="text/plain";putExtra(Intent.EXTRA_TEXT,magnet(current))},"Share magnet"))})
        }
        if(e.gkey.isNotEmpty()&&!e.gkey.startsWith("#"))add(c,button("Other versions",false){d.dismiss();showVersions(e,(f?:SearchFilter()).copy(query="",favourites=false))})
        add(c,button(if(e.junk)"Not junk: show it again" else "Mark as junk",false){val v=!e.junk;d.dismiss();listExecutor.execute{try{db.setJunk(e.hash,v)}catch(_:Exception){};runOnUiThread{toast(if(v)"Marked as junk. It's hidden unless you untick Hide › junk." else "No longer junk");screen()}}})
        d.show()}
    private fun saveSearch(){val c=col(12);val input=EditText(this).apply{hint="Search name";setText(filt.query.ifBlank{"My search"}.take(80));filters=arrayOf(android.text.InputFilter.LengthFilter(80));setSingleLine()};c.addView(input);val alert=CheckBox(this).apply{setText(R.string.alert_new);setTextColor(white)};add(c,alert,8)
        val d=dialogBuilder().setTitle("Save this search").setMessage("Keeps your words, filters and sort on this phone.").setView(c).setNegativeButton("Cancel",null).setPositiveButton("Save",null).create();d.setOnShowListener{d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{val n=input.text.toString().trim();if(n.isBlank()){input.error="Enter a name";return@setOnClickListener};val old=Presets.read(this).filterNot{it.name.equals(n,true)};Presets.write(this,listOf(Preset(n,filt.copy(favourites=false),alert.isChecked,if(alert.isChecked)System.currentTimeMillis() else 0,floor=db.changeCursor()))+old);rememberSearch(filt.query);d.dismiss();if(alert.isChecked)askNotifications();toast(if(alert.isChecked)"Search saved. You'll be told about new crawler finds." else "Search saved")}};d.show()}
    private fun askNotifications(){if(android.os.Build.VERSION.SDK_INT>=33&&checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED)requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS),49)}
    private fun openPreset(token:String){val p=Presets.read(this).firstOrNull{it.token==token}?:return;filt=p.filter;page=1;SearchAlerts.clear(this,p)}
    private fun showPresets(){val values=Presets.read(this);if(values.isEmpty()){toast("No saved searches yet.");return}
        dialogBuilder().setTitle("Saved searches").setItems(values.map{p->p.name+(if(p.alert)"  🔔" else "")+(if(p.pending>0)String.format(Locale.UK,"  · %,d new",p.pending) else "")}.toTypedArray()){_,i->val p=values[i]
            dialogBuilder().setTitle(p.name).setMessage(filterSummary(p.filter)+"\n\nAlerts: "+(if(p.alert)"on — the crawler tells you about new matches." else "off")).setNeutralButton("Remove"){_,_->Presets.write(this,Presets.read(this).filterNot{it.name==p.name});toast("Saved search removed")}.setNegativeButton(if(p.alert)"Alerts off" else "Alerts on"){_,_->Presets.update(this,p.name){it.copy(alert=!p.alert,since=if(!p.alert)System.currentTimeMillis() else 0,pending=0,token=java.util.UUID.randomUUID().toString(),floor=db.changeCursor())};if(!p.alert)askNotifications();toast(if(p.alert)"Alerts off" else "Alerts on")}.setPositiveButton("Open"){_,_->openPreset(p.token);screen()}.show()}.setNegativeButton("Close",null).show()}
    private fun history():List<String>{return try{val a=org.json.JSONArray(SecureSearchPrefs.get(this,"history","[]"));(0 until minOf(a.length(),20)).map{a.optString(it).take(500)}.filter{it.isNotBlank()}}catch(_:Exception){emptyList()}}
    private fun rememberSearch(q:String){if(!prefs.getBoolean("historyEnabled",false)||q.isBlank())return;val a=org.json.JSONArray();(listOf(q.trim().take(500))+history().filterNot{it.equals(q.trim(),true)}).take(20).forEach{a.put(it)};SecureSearchPrefs.put(this,"history",a.toString())}
    private fun showHistory(){val h=history();if(h.isEmpty()){toast("No searches recorded yet. Press Search on your keyboard to record one.");return};dialogBuilder().setTitle("Recent searches").setItems(h.toTypedArray()){_,i->filt=filt.copy(query=h[i]);screen()}.setNegativeButton("Close",null).setNeutralButton("Clear"){_,_->SecureSearchPrefs.put(this,"history",null);toast("Search history cleared")}.show()}
    private var pendingExport:Triple<String,Exporter.Format,Int>?=null;private var exportFilter=SearchFilter()
    private fun exportStart(fromSearch:Boolean){val f=filt;listExecutor.execute{val counts=try{Triple(db.count(),db.favouriteCount(),if(fromSearch)db.countMatches(f,terms("blocked"),terms("allowed")).first else -1)}catch(_:Exception){null};runOnUiThread{if(!foreground||lockDue()||counts==null||isFinishing||isDestroyed)return@runOnUiThread
        val scopes=mutableListOf<Pair<String,Int>>();if(fromSearch)scopes+="This search" to counts.third;scopes+="Favourites" to counts.second;scopes+="Whole catalogue" to counts.first
        choose("What to export",scopes.map{String.format(Locale.UK,"%s (%,d)",it.first,it.second)}){label->val (scope,count)=scopes.first{label.startsWith(it.first)};if(count==0){toast("Nothing to export there.");return@choose};val formats=Exporter.Format.values().toList()
            choose("Export format",formats.map{"${it.label} — ${it.detail}"}){l->val fmt=formats.first{l.startsWith(it.label)};pendingExport=Triple(scope,fmt,count);exportFilter=f;val zip=Exporter.zipped(fmt,count)
                val note=(if(zip&&fmt!=Exporter.Format.DATABASE)String.format(Locale.UK,"Over %,d entries, so it's saved as a .zip. ",Exporter.ZIP_ABOVE) else "")+(if(fmt==Exporter.Format.HTML)"File lists are trimmed to 2,000 characters per entry in the page; CSV and database backups include all stored names. Incomplete source lists stay incomplete. " else "")+"Private or unverified entries have no magnet link. The file isn't encrypted, so save it somewhere private if you want it kept private."
                dialogBuilder().setTitle(String.format(Locale.UK,"Export %,d entries?",count)).setMessage(note).setNegativeButton("Cancel",null).setPositiveButton("Choose where to save"){_,_->createDocument(50,Exporter.mime(fmt,count),Exporter.fileName(fmt,count))}.show()}}}}}
    private fun runExport(uri:Uri){val job=pendingExport?:run{toast("Choose the export again.");return};pendingExport=null;val f=exportFilter;val (scope,fmt,count)=job;val blocked=terms("blocked");val allowed=terms("allowed");val title=when(scope){"This search"->"Search: "+f.query.ifBlank{"all"};else->scope}
        runTask("Exporting ${String.format(Locale.UK,"%,d",count)} entries",{cancel->contentResolver.openOutputStream(uri,"wt")?.use{out->Exporter.write(this,fmt,count,title,trackersOn,out,cancel){visit->when(scope){"This search"->db.forEachMatching(f,blocked,allowed,visit);"Favourites"->db.forEachMatching(SearchFilter(favourites=true,hideJunk=false,sort="Newest"),visit=visit);else->db.forEachEntry(visit)}}}?:error("Unable to write the selected file.")}){n->toast(String.format(Locale.UK,"Exported %,d entries",n))}}
    private fun runImport(uri:Uri){runTask("Importing backup",{cancel->contentResolver.openInputStream(uri)?.use{CrawlerService.withoutPendingSaves(this){Exporter.import(this,it,db,cancel){}}}?:error("Unable to open that file.")}){r->dialogBuilder().setTitle("Backup imported").setMessage(String.format(Locale.UK,"%,d new entries added. %,d were already in your catalogue and kept their data. Private restrictions are preserved. Older imported files without privacy flags need the original torrent to verify public access.",r.added,r.read-r.added)).setPositiveButton("OK",null).show();SearchIndexer.kick(this)}}
    private fun confirmCheck(e:Entry){
        if(publicEntry(e)==null)return
        if(activeCheck!=null){toast("An availability check is already running.");return}
        val vpn=vpnActive()||CrawlerSettings.requireVpn(this)
        AndroidDht.warning(this)?.let{toast(it);return}
        val notice=if(vpn)"The check stops if the VPN route changes." else "No VPN detected. Your network address will be visible to DHT nodes."
        dialogBuilder().setTitle("Check this infohash?")
            .setMessage("This one-off request shares the selected infohash with the public DHT. No peer addresses are saved. $notice")
            .setNegativeButton("Cancel",null).setPositiveButton("Check"){_,_->if(publicEntry(e)!=null)checkAvailability(e,vpn)}.show()
    }
    private fun checkAvailability(e:Entry,vpn:Boolean){val opened=db;val cancel=java.util.concurrent.atomic.AtomicBoolean(false);activeCheck=cancel;val p=col(20);p.addView(ProgressBar(this).apply{isIndeterminate=true},LinearLayout.LayoutParams(dp(40),dp(40)).apply{gravity=Gravity.CENTER_HORIZONTAL});add(p,text("Checking reported availability…",15,white));add(p,text("Only this selected infohash is being checked.",13,muted));val d=dialogBuilder().setView(p).setTitle("DHT availability").setNegativeButton("Cancel"){_,_->AndroidDht.cancel(cancel)}.create();d.setOnCancelListener{AndroidDht.cancel(cancel)};d.show();Thread{try{if(opened.get(e.hash)?.privateTorrent!=false)error("Public check unavailable.");val result=AndroidDht.lookup(this,e.hash,cancel,vpn);if(!cancel.get()&&Catalogue.isCurrent(opened.session)){opened.recordAvailability(e.hash,result);runOnUiThread{if(!isFinishing&&!isDestroyed&&foreground&&!lockDue()&&!cancel.get()){d.dismiss();screen();toast(if(result.replies==0||(result.peers<0&&result.seeds<0))"No new availability data. Any previous report was kept." else "Availability report updated.")}}}}catch(ex:Exception){runOnUiThread{if(!cancel.get()&&!isFinishing&&!isDestroyed){d.dismiss();toast(ex.message?:"Availability check failed.")}}}finally{runOnUiThread{if(activeCheck===cancel)activeCheck=null;if(d.isShowing)d.dismiss()}}}.start()}
    private fun availableClients():List<Pair<String,String>>{val intent=Intent(Intent.ACTION_VIEW,Uri.parse("magnet:?xt=urn:btih:0000000000000000000000000000000000000000"));return packageManager.queryIntentActivities(intent,0).map{it.activityInfo.packageName to it.loadLabel(packageManager).toString()}.distinctBy{it.first}.sortedBy{it.second.lowercase(Locale.ROOT)}}
    private fun openMagnet(original:Entry,forceChooser:Boolean=false){val e=publicEntry(original)?:return;val clients=availableClients();if(clients.isEmpty()){toast("Install a compatible torrent client first.");return};val intent=Intent(Intent.ACTION_VIEW,Uri.parse(magnet(e)));val preferred=prefs.getString("preferredClient","").orEmpty();try{if(!forceChooser&&clients.any{it.first==preferred})startActivity(intent.setPackage(preferred))else startActivity(Intent.createChooser(intent,"Open torrent client"))}catch(_:ActivityNotFoundException){toast("Selected torrent client is no longer available.")}}
    private fun chooseClient(){val clients=availableClients();val labels=listOf("Always ask")+clients.map{it.second};dialogBuilder().setTitle("Preferred torrent client").setItems(labels.toTypedArray()){_,i->prefs.edit().putString("preferredClient",if(i==0)"" else clients[i-1].first).apply();screen()}.setNegativeButton("Cancel",null).show()}
    private fun confirmDelete(e:Entry){dialogBuilder().setTitle("Delete catalogue entry?").setMessage("This removes only the metadata stored in DHT Crawler Pro.").setNegativeButton("Cancel",null).setPositiveButton("Delete"){_,_->db.delete(e.hash);screen()}.show()}
    private fun addMagnet(){val input=EditText(this).apply{hint="magnet:?xt=urn:btih:…";setSingleLine(false);setTextColor(white)};val d=dialogBuilder().setTitle("Add magnet").setMessage("Paste a BitTorrent v1 magnet link for an item you have permission to access.").setView(input).setNegativeButton("Cancel",null).setPositiveButton("Add",null).create();d.setOnShowListener{d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{try{db.save(TorrentImport.magnet(input.text.toString()));d.dismiss();toast("Added to index");screen()}catch(ex:Exception){input.error=ex.message?:"Invalid magnet"}}};d.show()}
    private fun pickFile(){try{startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply{type="*/*";addCategory(Intent.CATEGORY_OPENABLE)},42)}catch(_:ActivityNotFoundException){toast("No document picker available.")}}
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?){
        super.onActivityResult(requestCode,resultCode,data)
        if(requestCode==47){
            unlockInProgress=false
            if(resultCode==UnlockActivity.RESULT_ERASED){
                resetScreen()
                unlocked=!pinStore.enabled
            }else if(resultCode==RESULT_OK&&CatalogueKey.consumeUnlock(data)){
                unlocked=true
            }else{
                pendingDocument=null
                CatalogueKey.lock(this,CrawlerService.alive)
                finishAndRemoveTask()
                return
            }
            stoppedAt=0
            refreshAfterUnlock=true
            updateSecureFlag()
            showAfterOpening()
            return
        }
        if(resultCode!=RESULT_OK)return;val uri=data?.data?:return
        if(!loaded||!foreground||lockDue()){pendingDocument=requestCode to uri;if(loaded&&lockDue())launchUnlock();return}
        dispatchDocument(requestCode,uri)
    }
    private fun dispatchDocument(requestCode:Int,uri:Uri){
        when(requestCode){
            42->runTask("Reading torrent metadata",{cancel->val bytes=contentResolver.openInputStream(uri)?.use{stream->val out=java.io.ByteArrayOutputStream();val buf=ByteArray(8192);while(true){if(cancel.get())throw java.util.concurrent.CancellationException();val n=stream.read(buf);if(n<0)break;require(out.size()+n<=8_388_608){"Torrent metadata exceeds 8 MB."};out.write(buf,0,n)};out.toByteArray()}?:error("Unable to open file.");val e=TorrentImport.torrent(bytes);if(cancel.get())throw java.util.concurrent.CancellationException();db.save(e)}){toast("Added to index");screen()}
            50->runExport(uri)
            51->runImport(uri)
            45->passphraseDialog(true){pass->writeBackup(uri,pass)}
            46->passphraseDialog(false){pass->restorePreview(uri,pass)}
        }
    }
    private fun <T> runTask(title:String,task:(java.util.concurrent.atomic.AtomicBoolean)->T,cancelAllowed:Boolean=true,done:(T)->Unit){
        if(fileJob||lockDue()){toast("Another file operation is running.");return};fileJob=true;val cancel=java.util.concurrent.atomic.AtomicBoolean(false);activeFileCancel=cancel
        val p=col(22);p.addView(ProgressBar(this).apply{isIndeterminate=true},LinearLayout.LayoutParams(dp(40),dp(40)).apply{gravity=Gravity.CENTER_HORIZONTAL});add(p,text(title,15,white));val builder=dialogBuilder().setTitle("Please wait").setView(p).setCancelable(cancelAllowed);if(cancelAllowed)builder.setNegativeButton("Cancel"){_,_->cancel.set(true)};val d=builder.create();d.setOnCancelListener{cancel.set(true)};d.show()
        val session=CatalogueKey.generation
        Thread{
            val result=try{Result.success(task(cancel))}catch(e:Exception){Result.failure(e)}
            runOnUiThread{
                if(activeFileCancel===cancel){activeFileCancel=null;fileJob=false}
                if(d.isShowing)d.dismiss()
                if(isFinishing||isDestroyed)return@runOnUiThread
                val error=result.exceptionOrNull()
                if(error is CatalogueGuard.Erased||error is CatalogueKey.EraseFailed){
                    resetScreen()
                    unlocked=!pinStore.enabled
                    updateSecureFlag()
                    toast(error.message?:"Catalogue was reset")
                    showAfterOpening()
                    return@runOnUiThread
                }
                if(!foreground||lockDue()||!CatalogueKey.isCurrent(session)){
                    refreshAfterUnlock=true
                    if(foreground && lockDue())launchUnlock()
                    return@runOnUiThread
                }
                if(error!=null)toast(if(cancel.get()||error is java.util.concurrent.CancellationException)"Operation cancelled. Any incomplete export should be discarded." else error.message?:"Operation failed.")
                else done(result.getOrThrow())
            }
        }.start()
    }
    private fun createDocument(code:Int,mime:String,name:String){try{startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply{type=mime;addCategory(Intent.CATEGORY_OPENABLE);putExtra(Intent.EXTRA_TITLE,name)},code)}catch(_:ActivityNotFoundException){toast("No document picker available.")}}
    private fun passphraseDialog(creating:Boolean,action:(CharArray)->Unit){
        val c=col(12);val p=EditText(this).apply{hint="Passphrase";inputType=android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD;filters=arrayOf(android.text.InputFilter.LengthFilter(128))};c.addView(pwBox(p));val confirmation=EditText(this).apply{hint="Confirm passphrase";inputType=p.inputType;filters=arrayOf(android.text.InputFilter.LengthFilter(128))};if(creating)add(c,pwBox(confirmation));val d=dialogBuilder().setTitle(if(creating)"Encrypt your backup" else "Unlock backup").setMessage(if(creating)"Use at least 8 characters. Keep the passphrase safe; it cannot be recovered." else "Enter the passphrase used to encrypt this backup.").setView(c).setNegativeButton("Cancel",null).setPositiveButton(if(creating)"Encrypt" else "Unlock",null).create()
        d.setOnShowListener{d.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{if(p.text.length !in 8..128){p.error="Use 8–128 characters";return@setOnClickListener};if(creating&&p.text.toString()!=confirmation.text.toString()){confirmation.error="Passphrases do not match";return@setOnClickListener};val pass=CharArray(p.text.length){p.text[it]};p.text.clear();confirmation.text.clear();d.dismiss();action(pass)}};d.setOnDismissListener{p.text.clear();confirmation.text.clear()};d.show()
    }
    private fun backupSettings():Map<String,String>{
        val out=LinkedHashMap<String,String>()
        for((key,default) in BackupCodec.booleanPrefs)out[key]=prefs.getBoolean(key,default).toString()
        for((key,default) in BackupCodec.intPrefs)out[key]=prefs.getInt(key,default).toString()
        for((key,default) in BackupCodec.stringPrefs)out[key]=prefs.getString(key,default)?:default
        for(key in BackupCodec.sensitiveKeys){
            if(key=="history"&&!prefs.getBoolean("historyEnabled",false))continue
            out[key]=SecureSearchPrefs.get(this,key,if(key=="presets"||key=="history")"[]" else "")
        }
        return out
    }
    private fun writeBackup(uri:Uri,pass:CharArray){
        if(fileJob||lockDue()){pass.fill('\u0000');return}
        val opened=db
        runTask("Encrypting catalogue",{cancel->
            try{
                val settings=backupSettings()
                // Only ciphertext is staged. Unlink before use, then publish to the new
                // document only after validation and final authentication succeeded.
                val temp=java.io.File.createTempFile("backup-",".part",cacheDir)
                try{
                    java.io.RandomAccessFile(temp,"rw").use { buf->
                        check(temp.delete()){ "Unable to prepare private backup storage." }
                        val target=object:java.io.OutputStream(){
                            override fun write(b:Int)=buf.write(b)
                            override fun write(b:ByteArray,off:Int,len:Int)=buf.write(b,off,len)
                        }
                        val count=BackupCodec.writeStream(target,pass,settings,cancel){visit->opened.forEachEntry(visit)}
                        if(cancel.get()||!Catalogue.isCurrent(opened.session))throw java.util.concurrent.CancellationException()
                        buf.seek(0)
                        contentResolver.openOutputStream(uri,"wt")?.use{out->
                            val chunk=ByteArray(131072)
                            while(true){
                                if(cancel.get()||!Catalogue.isCurrent(opened.session))throw java.util.concurrent.CancellationException()
                                val len=buf.read(chunk)
                                if(len<0)break
                                out.write(chunk,0,len)
                            }
                            out.flush()
                        }?:error("Unable to write the selected backup.")
                        count
                    }
                }finally{if(temp.exists())temp.delete()}
            }finally{pass.fill('\u0000')}
        }){n->toast("Encrypted backup saved · $n entries")}
    }
    private fun restorePreview(uri:Uri,pass:CharArray){
        if(fileJob||lockDue()){pass.fill('\u0000');return}
        runTask("Verifying entire backup",{cancel->
            try{
                val info=contentResolver.openInputStream(uri)?.use{BackupCodec.readStream(it,pass,cancel)}?:error("Unable to read backup.")
                info.preferences["presets"]?.let{Presets.rebase(it,0)}
                info
            }finally{pass.fill('\u0000')}
        }){s->
            val p=s.preferences
            fun choice(key:String)=when(p[key]){"true"->"on";"false"->"off";else->"unchanged"}
            val version=if(s.version==1)"Older backup. File entries without a privacy flag are restricted until reimported. " else ""
            val note="$version${s.count} entries. Existing entries will be kept, including any stricter privacy restrictions.\n\nMerge + settings also replaces saved searches, filters, display and available network settings. VPN required ${choice("crawlVpnOnly")}, metered use ${choice("metered")}, public trackers ${choice("trackers")}, history ${choice("historyEnabled")}. It stops the crawler. Password and biometric settings stay on this phone.\n\nRe-enter the passphrase to confirm."
            dialogBuilder().setTitle("Restore preview").setMessage(note).setNegativeButton("Cancel",null)
                .setNeutralButton("Entries only"){_,_->passphraseDialog(false){mergeBackup(uri,s,false,it)}}
                .setPositiveButton("Merge + settings"){_,_->passphraseDialog(false){mergeBackup(uri,s,true,it)}}.show()
        }
    }
    private fun restoreSettings(p:Map<String,String>,opened:Catalogue)=synchronized(Presets){
        val values=mutableMapOf<String,String?>()
        p.filterKeys{it in BackupCodec.sensitiveKeys}.forEach{(k,v)->values[k]=v}
        if(p["historyEnabled"]=="false"||p["historyEnabled"]==null&&!prefs.getBoolean("historyEnabled",false))values["history"]=null
        val previous=Presets.read(this).map{it.token}.toSet()
        p["presets"]?.let{values["presets"]=Presets.rebase(it,opened.changeCursor())}
        val editor=prefs.edit()
        for((key,value)in p)when(key){
            in BackupCodec.booleanPrefs->editor.putBoolean(key,value.toBooleanStrict())
            in BackupCodec.intPrefs->editor.putInt(key,value.toInt())
            in BackupCodec.stringPrefs->editor.putString(key,value)
        }
        synchronized(CatalogueKey){
            check(Catalogue.isCurrent(opened.session))
            SecureSearchPrefs.update(this,values)
            check(editor.commit()){ "Entries restored. Settings could not be confirmed. Check free space and retry." }
        }
        if("presets" in values){
            SearchAlerts.dismissAll(this)
            opened.retireAlerts(previous)
        }
    }
    private fun mergeBackup(uri:Uri,s:BackupInfo,includeSettings:Boolean,pass:CharArray){
        if(fileJob||lockDue()){pass.fill('\u0000');return}
        val opened=db
        runTask("Verifying and merging catalogue",{cancel->
            try{
                CrawlerService.withoutPendingSaves(this){
                    val n=contentResolver.openInputStream(uri)?.use{input->
                        opened.restoreStreaming({cancel.get()}){
                            visit->BackupCodec.readStream(input,pass,cancel,s,visit)
                        }
                    }?:error("Unable to open backup.")
                    if(includeSettings){
                        CrawlerService.stop(this)
                        restoreSettings(s.preferences,opened)
                    }
                    n
                }
            }finally{pass.fill('\u0000')}
        }){n->
            compact=prefs.getBoolean("compact",false)
            toast("Restored $n new entries. Existing entries kept.")
            SearchIndexer.kick(this)
            TranslationWorker.kick(this)
            screen()
        }
    }




    private fun editTerms(key:String){val isBlock=key=="blocked";val input=EditText(this).apply{hint="One phrase per line";setText(terms(key).joinToString("\n"));minLines=4;maxLines=9;filters=arrayOf(android.text.InputFilter.LengthFilter(4000))};val d=dialogBuilder().setTitle(if(isBlock)"Blocked keywords" else "Allowed keywords").setMessage(if(isBlock)"Hide entries that contain any listed phrase. This never deletes the entry." else "When not empty, only show entries containing at least one listed phrase. Blocked phrases still take precedence.").setView(input).setNegativeButton("Cancel",null).setPositiveButton("Save",null).create();d.setOnShowListener{d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{val lines=input.text.toString().lineSequence().map{it.trim()}.filter{it.isNotBlank()}.distinct().toList();if(lines.size>30||lines.any{it.length>100}){input.error="Maximum 30 phrases of up to 100 characters";return@setOnClickListener};SecureSearchPrefs.put(this,key,lines.joinToString("\n"));d.dismiss();screen()}};d.show()}
    private fun pwBox(e:EditText)=PasswordBox.wrap(e,muted)
    private fun passwordField(label:String)=EditText(this).apply{hint=label;inputType=android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD;filters=arrayOf(android.text.InputFilter.LengthFilter(256));setSingleLine(true)}
    private fun chars(e:EditText)=CharArray(e.text.length){e.text[it]}
    /** Turns the password on, or changes it. Same rules as the Torus File Manager vault. */
    private fun configurePassword(){
        if(fileJob){toast("Wait for the current operation first.");return};val changing=pinStore.enabled;val form=col(12)
        val old=passwordField("Current password");val pw=passwordField("New password (at least ${CatalogueKey.MIN_PASSWORD} characters)");val confirm=passwordField("Confirm new password");if(changing)form.addView(pwBox(old));add(form,pwBox(pw),if(changing)8 else 0);add(form,pwBox(confirm))
        val d=dialogBuilder().setTitle(if(changing)"Change password" else "Turn on password").setMessage("A password locks the app: the catalogue, searches and settings can't be opened until it is entered. It is checked with Argon2id, and wrong guesses make you wait longer each time. The crawler keeps running while the app is locked.\n\nUse a long, unique passphrase. It can't be recovered: if you forget it and can't use fingerprint or face unlock, the only way back in is to reset the app, which erases the catalogue.").setView(form).setNegativeButton("Cancel",null).setPositiveButton("Save",null).create()
        d.setOnShowListener{d.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{val a=chars(pw);val b=chars(confirm);if(a.size<CatalogueKey.MIN_PASSWORD||!a.contentEquals(b)){pw.error="Enter matching passwords of at least ${CatalogueKey.MIN_PASSWORD} characters";a.fill('\u0000');b.fill('\u0000');return@setOnClickListener};b.fill('\u0000');val o=chars(old);old.text.clear();pw.text.clear();confirm.text.clear();d.dismiss()
            runTask(if(changing)"Changing your password" else "Turning on the password",{_->try{if(changing)CatalogueKey.changePassword(this,o,a) else{CatalogueKey.setPassword(this,a);runCatching{CrawlInbox.ensureKeys(this)}};null}catch(e:CatalogueGuard.Erased){throw e}catch(e:CatalogueKey.EraseFailed){throw e}catch(e:Exception){e.message?:"Unable to save the password"}finally{a.fill('\u0000');o.fill('\u0000')}},false){err->if(err!=null)toast(err) else {unlocked=true;updateSecureFlag();toast(if(changing)"Password changed" else "Password turned on");if(!changing&&LockStore.biometricAvailable(this))offerBiometrics()};screen()}}}
        d.setOnDismissListener{old.text.clear();pw.text.clear();confirm.text.clear()};d.show()
    }
    private fun offerBiometrics(){dialogBuilder().setTitle("Use fingerprint or face too?").setMessage("You can unlock with your fingerprint or face instead of typing the password. Your password still works, and is needed if a new fingerprint or face is added to the phone.").setNegativeButton("Not now",null).setPositiveButton("Turn on"){_,_->CatalogueBiometrics.enroll(this){e->toast(e?:"Fingerprint or face unlock turned on");screen()}}.show()}
    private fun removePassword(){
        val form=col(12);val cur=passwordField("Current password");form.addView(pwBox(cur))
        val d=dialogBuilder().setTitle("Turn off password?").setMessage("Anyone using your unlocked phone will be able to open the app and your catalogue.").setView(form).setNegativeButton("Cancel",null).setPositiveButton("Turn off",null).create()
        d.setOnShowListener{d.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{val c=chars(cur);cur.text.clear();d.dismiss();runTask("Checking your password",{_->try{CatalogueKey.removePassword(this,c);null}catch(e:CatalogueGuard.Erased){throw e}catch(e:CatalogueKey.EraseFailed){throw e}catch(e:Exception){e.message?:"Incorrect password."}finally{c.fill('\u0000')}},false){err->if(err!=null)toast(err) else {unlocked=true;updateSecureFlag();toast("Password turned off")};screen()}}}
        d.setOnDismissListener{cur.text.clear()};d.show()
    }
    private fun securityPanel():LinearLayout{val p=panel("Security",if(pinStore.enabled)"Your password locks the app. The crawler keeps indexing while it is locked. The catalogue is kept in the app's private storage, which other apps can't read, and is protected by your phone's own encryption." else "The catalogue is kept in the app's private storage, which other apps can't read, and is protected by your phone's own encryption. Turn on a password to lock the app.")
        add(p,button(if(pinStore.enabled)"Change password" else "Turn on password",false){configurePassword()})
        if(pinStore.enabled){val times=linkedMapOf("Immediately" to 0L,"30 seconds" to 30_000L,"1 minute" to 60_000L,"5 minutes" to 300_000L);val current=times.entries.firstOrNull{it.value==pinStore.timeout}?.key?:"30 seconds";add(p,button("Auto-lock: $current",false){choose("Lock after leaving the app",times.keys.toList()){pinStore.setTimeout(times[it]!!);screen()}})
            if(LockStore.biometricAvailable(this)){add(p,Switch(this).apply{setText(R.string.allow_biometrics);setTextColor(white);isChecked=pinStore.biometric;setOnCheckedChangeListener{_,v->if(v==pinStore.biometric)return@setOnCheckedChangeListener;if(v)CatalogueBiometrics.enroll(this@MainActivity){e->toast(e?:"Fingerprint or face unlock turned on");screen()} else {toast(if(CatalogueBiometrics.forget(this@MainActivity))"Fingerprint or face unlock turned off" else "Unable to confirm removal. Please retry.");screen()}}})}else add(p,text("Fingerprint or face unlock isn't set up on this phone. Your password still works.",13,muted))
            add(p,Switch(this).apply{setText(R.string.erase_after_ten);setTextColor(white);isChecked=pinStore.eraseAfterTen;setOnCheckedChangeListener{_,v->if(!v){pinStore.setEraseAfterTen(false);return@setOnCheckedChangeListener};dialogBuilder().setTitle("Erase after 10 wrong passwords?").setMessage("After 10 wrong passwords in a row, the local catalogue, searches, history, keyword filters, lock and key are erased. General settings and files you exported remain.").setNegativeButton("Cancel"){_,_->isChecked=false}.setOnCancelListener{isChecked=false}.setPositiveButton("Turn on"){_,_->pinStore.setEraseAfterTen(true)}.show()}})
            add(p,text("After three wrong passwords you have to wait before the next try: 30 seconds, then 1 minute, rising to 3 hours. Restarting the phone or changing its clock doesn't shorten a wait.",12,muted),2)
            add(p,text("The app locks even when the crawler is running. Only active crawling keeps the catalogue open. If it stops or pauses while locked, unlock the app to resume.",12,muted),4)
            add(p,button("Lock now",false){launchUnlock()});add(p,button("Turn off password",false){removePassword()})}
        return p}
    private fun settings(){
        val p=panel("Privacy","Your local database is not uploaded or synced. DHT checks and the optional background crawler talk only to the public DHT and to peers for torrent details. No node or peer addresses are saved. Optional translation runs on this phone; titles are never sent anywhere.");val sw=Switch(this).apply{setText(R.string.vpn_reminder);setTextColor(white);isChecked=prefs.getBoolean("vpnNotice",true);setOnCheckedChangeListener{_,v->prefs.edit().putBoolean("vpnNotice",v).apply();if(v)vpnDismissed=false}};add(p,sw);add(p,text(if(vpnActive())"VPN reported active by Android" else "VPN not detected",14,if(vpnActive())green else muted));add(content,p,4);add(content,securityPanel())
        val network=panel("Availability checks","Checks run only when you select an entry and confirm. The VPN requirement below covers checks and crawling. Metered access requires permission here for both. Reports become stale after 24 hours. An inconclusive check keeps the last useful report.");add(network,Switch(this).apply{setText(R.string.allow_metered);setTextColor(white);isChecked=prefs.getBoolean("metered",false);setOnCheckedChangeListener{_,v->prefs.edit().putBoolean("metered",v).apply()}});add(content,network);crawlerSettings()
        val clients=panel("Torrent client","Downloads are handled by a separate installed torrent client.");val preferred=prefs.getString("preferredClient","").orEmpty();add(clients,text(availableClients().firstOrNull{it.first==preferred}?.second?:"Always ask",14,cyan));add(clients,button("Choose preferred client",false){chooseClient()});add(clients,Switch(this).apply{setText(R.string.add_trackers);setTextColor(white);isChecked=trackersOn;setOnCheckedChangeListener{_,v->prefs.edit().putBoolean("trackers",v).apply()}});add(clients,text("Off by default. Optional trackers receive the infohash when a client uses the link. Private and unverified file imports have no magnet actions.",12,muted),2);add(content,clients)
        val display=panel("Appearance");val cs=Switch(this).apply{setText(R.string.compact_search);setTextColor(white);isChecked=compact;setOnCheckedChangeListener{_,v->compact=v;prefs.edit().putBoolean("compact",v).apply()}};add(display,cs);add(display,Switch(this).apply{setText(R.string.clean_titles);setTextColor(white);isChecked=cleanOn;setOnCheckedChangeListener{_,v->prefs.edit().putBoolean("cleanTitles",v).apply()}});add(display,text("Hides site adverts like \"www.site.org -\" and turns dots into spaces. Display only: the original name, infohash and magnet link are never changed, and the original is shown underneath.",12,muted),2);add(display,Switch(this).apply{setText(R.string.group_versions);setTextColor(white);isChecked=groupOn;setOnCheckedChangeListener{_,v->prefs.edit().putBoolean("groupVersions",v).apply()}});add(content,display);translationSettings()
        val filters=panel("Keyword filters","Filters hide matching entries locally, without deleting them. Backups and exports still include hidden items.");add(filters,button("Blocked keywords (${terms("blocked").size})",false){editTerms("blocked")});add(filters,button("Allowed keywords (${terms("allowed").size})",false){editTerms("allowed")});add(content,filters)
        val historyPanel=panel("Search privacy","History is off by default. Turning it off removes the saved history; named searches are kept separately. Alerts hide names and counts.");add(historyPanel,Switch(this).apply{setText(R.string.record_history);setTextColor(white);isChecked=prefs.getBoolean("historyEnabled",false);setOnCheckedChangeListener{_,v->val editor=prefs.edit().putBoolean("historyEnabled",v);if(!v)SecureSearchPrefs.put(this@MainActivity,"history",null);editor.apply()}});add(historyPanel,button("Clear search history",false){SecureSearchPrefs.put(this,"history",null);toast("Search history cleared")});add(content,historyPanel)
        val data=panel("Catalogue",String.format(Locale.UK,"%,d saved items. Export as an HTML page, CSV, magnet list or a database backup that opens on a computer and imports on another phone.",db.count()));add(data,button("Export…",false){exportStart(false)});add(data,button("Import database backup",false){try{startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply{type="*/*";addCategory(Intent.CATEGORY_OPENABLE)},51)}catch(_:ActivityNotFoundException){toast("No document picker available.")}});add(data,button("Clear entire index",false){dialogBuilder().setTitle("Clear the catalogue?").setMessage("This stops crawling and removes entries, favourites, searches, history and keyword filters. Your lock, general settings and external exports remain.").setNegativeButton("Cancel",null).setPositiveButton("Clear"){_,_->val opened=db
                // The activity can be stopped before completion. Drop potentially sensitive
                // UI state at confirmation, even if the callback never reaches this instance.
                listGeneration++
                searchJob?.let(handler::removeCallbacks)
                searchJob=null
                filt=SearchFilter()
                incomingAlert=null
                pendingExport=null
                exportFilter=SearchFilter()
                pendingDocument=null
                refreshAfterUnlock=true
                runTask("Clearing the catalogue",{_->
                    CrawlerService.discardAndStop(this)
                    check(CrawlInbox.discard(this)){"Could not remove entries found while locked. Please retry."}
                    synchronized(Presets){
                        opened.clear()
                        check(SecureSearchPrefs.erase(this)){"Could not confirm removal of search data. Please retry."}
                        SearchAlerts.dismissAll(this)
                    }
                },false){resetScreen();refreshAfterUnlock=true;showAfterOpening()}}.show()});add(content,data)
        val backups=panel("Encrypted backup","Encrypt up to 2,000,000 entries and supported settings with a passphrase. Save a new file and keep your previous copy until verified. Allow free space for a temporary encrypted copy.");add(backups,button("Create encrypted backup"){createDocument(45,"application/octet-stream","DHTCrawler_${System.currentTimeMillis()}.dhtbackup")});add(backups,button("Restore encrypted backup",false){try{startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply{type="*/*";addCategory(Intent.CATEGORY_OPENABLE)},46)}catch(_:ActivityNotFoundException){toast("No document picker available.")}});add(content,backups)
        val diagnostics=panel("Diagnostics","Database storage: ${formatSize(db.databaseBytes())}\nNo remote diagnostics or peer addresses are stored.");add(diagnostics,button("Check database health",false){runTask("Checking local database",{_->db.quickCheck()}){r->dialogBuilder().setTitle("Database health").setMessage(if(r=="ok")"SQLite integrity check passed." else "SQLite reported: $r").setPositiveButton("OK",null).show()}});add(diagnostics,button("Clear stale availability reports",false){dialogBuilder().setTitle("Clear older availability reports?").setMessage("Only reports over 24 hours old will be removed. Catalogue entries and favourites will remain.").setNegativeButton("Cancel",null).setPositiveButton("Clear"){_,_->runTask("Clearing stale reports",{_->db.clearStaleReports()}){count->toast("Cleared $count stale reports");screen()}}.show()});add(content,diagnostics)
        val about=panel("About","DHT Crawler Pro ${TorusApps.installedVersionName(this)}\nDeveloped by Jonathan Jackson © 2026\nBased on DHT Crawler Pro by Jonathan Jackson – torusapps.com. Free software under GPL-3.0.\nPrivacy by design\nCheck for updates reads the public app list on torusapps.com and checks its signature. Nothing about you or your catalogue is sent, and nothing is downloaded.\nThe viewer in database backups uses sql.js (MIT licence). The catalogue database uses SQLCipher Community Edition (© Zetetic LLC, BSD-style licence) and AndroidX SQLite (Apache 2.0).");add(about,button("Website",false){external(TorusApps.PAGE)});add(about,button("Check for updates",false){checkForUpdate()});add(about,button("More apps",false){external(TorusApps.HOME)});add(about,button("Privacy policy",false){external("https://torusapps.com/dhtcrawlerpro/privacy/")});add(about,button("Email hello@torusapps.com",false){try{startActivity(Intent(Intent.ACTION_SENDTO,Uri.parse("mailto:hello@torusapps.com")))}catch(_:ActivityNotFoundException){toast("No email app available")}});add(about,button("Open source (GPL-3.0): view source and licence",false){external("https://github.com/CustomGPTer/dhtcrawlerpro")});add(content,about)
    }
    private var translateJob:Runnable?=null
    private fun translationLine():String{val counts=db.translationCounts();val parts=TranslationPacks.packs.mapNotNull{p->counts[p.lang]?.let{(done,waiting)->String.format(Locale.UK,"%s %,d translated%s",p.label,done,if(waiting>0)String.format(Locale.UK,", %,d waiting",waiting) else "")}};val live=TranslationWorker.status;return (listOfNotNull(live.ifEmpty{null})+parts.ifEmpty{listOf("No Russian, Chinese or Japanese titles found yet.")}).joinToString("\n")}
    private fun translationSettings(){
        val p=panel("Translation","Shows Russian, Chinese and Japanese titles in English, and lets English words find them in Search.")
        if(!NativeTranslator.supported){add(p,text("Translation needs a phone with a 64-bit ARM processor, which this phone does not report.",13,muted));add(content,p);return}
        val on=TranslationSettings.enabled(this)
        add(p,Switch(this).apply{setText(R.string.translate_titles);setTextColor(white);isChecked=on;setOnCheckedChangeListener{_,v->if(v&&TranslationPacks.installedLangs(this@MainActivity).isEmpty()){isChecked=false;offerPacks()}else{TranslationSettings.setEnabled(this@MainActivity,v);if(v)TranslationWorker.kick(this@MainActivity);screen()}}})
        val status=text("Counting…",13,if(on)green else muted);if(on)add(p,status,4)
        for(pack in TranslationPacks.packs){val installed=TranslationPacks.installed(this,pack.lang);val size=formatSize(pack.bytes)
            add(p,button(if(installed)"${pack.label} → English: installed ($size) · Remove" else "${pack.label} → English: download ($size)",false){if(installed)dialogBuilder().setTitle("Remove the ${pack.label} pack?").setMessage("Frees $size. English already worked out for ${pack.label} titles is kept. Download the pack again to translate new ones.").setNegativeButton("Cancel",null).setPositiveButton("Remove"){_,_->TranslationPacks.remove(this,pack.lang);screen()}.show() else downloadPacks(listOf(pack.lang))},8)}
        add(p,Switch(this).apply{setText(R.string.translate_show);setTextColor(white);isChecked=TranslationSettings.showEnglish(this@MainActivity);setOnCheckedChangeListener{_,v->prefs.edit().putBoolean("translateShow",v).apply()}},10)
        if(on)add(p,button("Translate everything again",false){dialogBuilder().setTitle("Translate everything again?").setMessage("Clears the English worked out so far and translates every Russian, Chinese and Japanese title again in the background.").setNegativeButton("Cancel",null).setPositiveButton("Translate again"){_,_->listExecutor.execute{db.clearTranslations();runOnUiThread{TranslationWorker.kick(this);screen()}}}.show()},8)
        add(p,text("Translation happens on this phone, using Mozilla's open-source Firefox translation engine. Titles never leave the phone. Each language pack downloads once from Mozilla's file server and is checked before use. Translating runs in the background at low priority and waits during Battery Saver unless the phone is charging.",12,muted),8)
        add(p,text("Open-source parts: Mozilla Bergamot translation engine and language packs (Mozilla Public License 2.0, source at github.com/mozilla/translations), Marian (MIT), SentencePiece and Ruy (Apache 2.0), PCRE2 (BSD).",11,muted),6)
        add(content,p)
        if(on){translateJob?.let(handler::removeCallbacks);val job=object:Runnable{override fun run(){if(page!=4||!foreground||isFinishing||isDestroyed||listExecutor.isShutdown)return;listExecutor.execute{val line=try{translationLine()}catch(_:Exception){null};if(line!=null)runOnUiThread{status.text=line}};handler.postDelayed(this,2000)}};translateJob=job;handler.post(job)}
    }
    private fun offerPacks(){val labels=TranslationPacks.packs.map{"${it.label} (${formatSize(it.bytes)})"}.toTypedArray();val picked=BooleanArray(labels.size){true}
        dialogBuilder().setTitle("Download language packs").setMultiChoiceItems(labels,picked){_,i,v->picked[i]=v}.setMessage(null).setNegativeButton("Cancel",null).setPositiveButton("Download"){_,_->val langs=TranslationPacks.packs.filterIndexed{i,_->picked[i]}.map{it.lang};if(langs.isNotEmpty())downloadPacks(langs,enable=true)}.show()
        toast("Each pack downloads once from Mozilla's file server. Wi-Fi is recommended.")}
    private fun downloadPacks(langs:List<String>,enable:Boolean=false){
        val cancel=java.util.concurrent.atomic.AtomicBoolean(false);val box=col(22);val label=text("Starting download…",15,white);val bar=ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal).apply{max=1000;progressTintList=android.content.res.ColorStateList.valueOf(cyan)}
        box.addView(label);add(box,bar,12);add(box,text("Downloaded from Mozilla's file server and checked before use.",13,muted))
        val d=dialogBuilder().setTitle("Language packs").setView(box).setCancelable(false).setNegativeButton("Cancel"){_,_->cancel.set(true)}.create();d.show()
        Thread{var error:String?=null
            try{for((n,lang) in langs.withIndex()){val pack=TranslationPacks.pack(lang);var last=0L;TranslationPacks.download(this,lang,cancel){done,total->val now=System.currentTimeMillis();if(now-last>150||done==total){last=now;runOnUiThread{label.text=String.format(Locale.UK,"%s (%d of %d): %s of %s",pack.label,n+1,langs.size,formatSize(done),formatSize(total));bar.progress=(done*1000/total.coerceAtLeast(1)).toInt()}}}}}
            catch(_:java.util.concurrent.CancellationException){error="Download cancelled."}
            catch(_:java.io.IOException){error="The download stopped. Check your connection and try again."}
            catch(e:Exception){error=e.message?:"The download failed."}
            runOnUiThread{if(!isFinishing&&!isDestroyed){try{d.dismiss()}catch(_:Exception){};if(error==null){if(enable||TranslationSettings.enabled(this)){TranslationSettings.setEnabled(this,true);TranslationWorker.kick(this)};toast("Language packs ready. Titles are being translated in the background.")}else toast(error!!);screen()}}
        }.start()
    }
    private fun crawlerPanel(total:TextView):LinearLayout{
        val on=CrawlerSettings.enabled(this);val p=panel("Background crawler")
        val status=text(CrawlerState.line(this),14,if(on)green else muted);add(p,status,6)
        val numbers=text(CrawlerState.numbers(this),13,cyan);if(on)add(p,numbers,4)
        add(p,button(if(on)"Stop crawler" else "Start background crawler",!on){toggleCrawler(!on)},12)
        if(on&&!batteryExempt())add(p,button("Keep crawling with the screen off",false){requestBatteryExemption()})
        add(p,button("Crawler settings",false){page=4;screen()})
        liveJob?.let(handler::removeCallbacks);var ticks=0
        val job=object:Runnable{override fun run(){if(page!=0||!foreground||isFinishing||isDestroyed)return;status.text=CrawlerState.line(this@MainActivity);numbers.text=CrawlerState.numbers(this@MainActivity);if(++ticks%2==0&&!listExecutor.isShutdown)listExecutor.execute{val n=try{db.count()}catch(_:Exception){-1};if(n>=0)runOnUiThread{total.text=String.format(Locale.UK,"%,d",n)}};handler.postDelayed(this,1500)}}
        liveJob=job;handler.postDelayed(job,1500);return p
    }
    private fun toggleCrawler(on:Boolean){
        if(!on){CrawlerService.stop(this);toast("Stopping the background crawler…");screen();return}
        if(CrawlerService.stopping){toast("Wait for the crawler to finish stopping.");screen();return}
        if(CrawlerSettings.enabled(this)&&CrawlerService.alive)return
        val protected=vpnActive()||CrawlerSettings.requireVpn(this)
        if(protected&&prefs.getBoolean("crawlIntro",false)){startCrawler(true);return}
        val notice=if(!protected)"\n\nNo VPN is active. Start only if you accept a direct connection." else "\n\nCrawling will wait if a permitted VPN is unavailable."
        dialogBuilder().setTitle("Start background crawling?").setMessage("DHT Crawler Pro will join the public BitTorrent DHT as an ordinary node, collect the infohashes other nodes share, and fetch only the name, size and file list of each torrent from peers. No content is downloaded and no addresses are saved.\n\nYour IP address is visible to DHT nodes and peers while it runs, so a VPN is recommended. The DHT carries material shared by other people, some of which may be unlawful or copyrighted. Adult content is skipped by default and your blocked keywords apply.\n\nA notification stays visible while it runs, and you can stop it at any time.$notice").setNegativeButton("Cancel"){_,_->screen()}.setOnCancelListener{screen()}.setPositiveButton("Start"){_,_->prefs.edit().putBoolean("crawlIntro",true).apply();startCrawler(protected)}.show()
    }
    private fun startCrawler(requireVpn:Boolean){
        if(android.os.Build.VERSION.SDK_INT>=33&&checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED)requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS),48)
        try{CrawlerService.start(this,requireVpn);toast("Starting background crawler…")}catch(_:Exception){CrawlerSettings.setEnabled(this,false);toast("Android did not allow the crawler to start. Please try again.")}
        screen()
    }
    private fun batteryExempt()=getSystemService(android.os.PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)
    @android.annotation.SuppressLint("BatteryLife") private fun requestBatteryExemption(){try{startActivity(Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,Uri.parse("package:$packageName")))}catch(_:Exception){try{startActivity(Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))}catch(_:Exception){toast("Open Android battery settings and set DHT Crawler Pro to Unrestricted.")}}}
    private fun chooseKeyed(title:String,options:Map<String,String>,key:String){choose(title,options.values.toList()){label->prefs.edit().putString(key,options.entries.first{it.value==label}.key).apply();screen()}}
    private fun crawlerSwitch(label:Int,key:String,default:Boolean)=Switch(this).apply{setText(label);setTextColor(white);isChecked=prefs.getBoolean(key,default);setOnCheckedChangeListener{_,v->prefs.edit().putBoolean(key,v).apply()}}
    private fun crawlerSettings(){
        val p=panel("Background crawler","Discovers public torrents by sampling the DHT, fetches each one's name, size and file list from peers, and adds it to your catalogue. Nothing else is downloaded and no node or peer addresses are stored.")
        add(p,Switch(this).apply{setText(R.string.crawl_background);setTextColor(white);isChecked=CrawlerSettings.enabled(this@MainActivity);setOnCheckedChangeListener{_,v->toggleCrawler(v)}})
        add(p,text(CrawlerState.line(this),13,if(CrawlerSettings.enabled(this))green else muted),4)
        add(p,button("When to crawl: ${CrawlerSettings.networkModes[CrawlerSettings.network(this)]}",false){chooseKeyed("When to crawl",CrawlerSettings.networkModes,"crawlNetwork")})
        add(p,button("Speed: ${CrawlerSettings.speeds[CrawlerSettings.speed(this)]}",false){chooseSpeed()})
        if(CrawlerSettings.speed(this)=="ultra")add(p,crawlerSwitch(R.string.crawl_ultra_guard,"crawlUltraGuard",true))
        val steps=CrawlerSettings.nodeSteps;val nodesLabel=text(String.format(Locale.UK,"DHT nodes to search: %,d",CrawlerSettings.nodes(this)),15,white,true);add(p,nodesLabel,10)
        add(p,SeekBar(this).apply{max=steps.lastIndex;progress=steps.indexOf(CrawlerSettings.nodes(this@MainActivity)).coerceAtLeast(0);contentDescription="DHT nodes to search";progressTintList=android.content.res.ColorStateList.valueOf(cyan);thumbTintList=android.content.res.ColorStateList.valueOf(cyan)
            setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener{
                override fun onProgressChanged(b:SeekBar,v:Int,user:Boolean){nodesLabel.text=String.format(Locale.UK,"DHT nodes to search: %,d",steps[v])}
                override fun onStartTrackingTouch(b:SeekBar){}
                override fun onStopTrackingTouch(b:SeekBar){prefs.edit().putInt("crawlNodes",steps[b.progress]).apply()}})},2)
        add(p,text("More nodes covers more of the DHT, so the crawler finds more torrents. It uses a little more memory (about 15 MB at 50,000 and 30 MB at 100,000), not more data. The table fills over the first few minutes of each run. Ultra works best with 50,000 or more.",12,muted),2)
        add(p,text("Gentle uses the least battery and data. Normal suits most phones. Fast and Extra fast find more torrents but work the phone, battery and connection harder; Extra fast is best on Wi-Fi while charging. Ultra (Pro) is the fastest: it can use several GB a day, so by default it only runs on Wi-Fi while charging and drops to Extra fast otherwise. Wi-Fi modes wait for a confirmed Wi-Fi route, including underneath a VPN. Cellular requires Any allowed connection. Metered access also needs permission above.",12,muted),4)
        add(p,crawlerSwitch(R.string.crawl_vpn_only,"crawlVpnOnly",false));add(p,crawlerSwitch(R.string.crawl_pause_saver,"crawlPauseSaver",true));add(p,crawlerSwitch(R.string.crawl_skip_adult,"crawlSkipAdult",true));add(p,crawlerSwitch(R.string.crawl_skip_blocked,"crawlSkipBlocked",true))
        add(p,text("The crawler keeps going whether the app is open, closed or locked, and saves what it finds straight into your catalogue.",12,muted),4)
        add(p,text("The VPN switch covers crawling and one-off DHT checks. A session that uses a VPN pauses if protection is lost. To allow a direct crawl, disable this switch, stop, then explicitly restart without a VPN.",12,muted),4)
        add(p,button(String.format(Locale.UK,"Keep up to %,d crawled entries",CrawlerSettings.limit(this)),false){val labels=CrawlerSettings.limits.map{String.format(Locale.UK,"%,d entries",it)};choose("Crawler storage limit",labels){l->prefs.edit().putInt("crawlLimit",CrawlerSettings.limits[labels.indexOf(l)]).apply();screen()}})
        add(p,text("At 500,000 entries the catalogue takes about 1–3 GB. When the limit is reached, entries with zero seeds and zero peers go first, then unknown reports and finally positive reports, oldest first. Favourites, your own imports and anything matching a saved search with search words are kept (unless saved searches alone would push the catalogue more than 10% over the limit).",12,muted),4)
        add(p,button("Daily crawler data limit: ${CrawlerSettings.dataLimits[CrawlerSettings.dailyMb(this)]}",false){val keys=CrawlerSettings.dataLimits.keys.toList();choose("Daily crawler data limit",CrawlerSettings.dataLimits.values.toList()){l->prefs.edit().putInt("crawlDailyMb",keys[CrawlerSettings.dataLimits.values.indexOf(l)]).apply();screen()}})
        add(p,text("Counts estimated crawler traffic on cellular, metered and unidentified routes. Unmetered Wi-Fi is excluded. Traffic already in flight, DNS and network overhead may exceed this estimate.",12,muted),4)
        val exempt=batteryExempt();add(p,text(if(exempt)"Battery use: unrestricted. Crawling carries on with the screen off." else "Battery use: optimised. Android may pause crawling while the screen is off.",13,if(exempt)green else muted))
        if(!exempt)add(p,button("Allow unrestricted battery use",false){requestBatteryExemption()})
        add(p,text(String.format(Locale.UK,"Found today %,d · found in total %,d · data today %s",CrawlerState.savedToday(this),CrawlerState.savedTotal(this),CrawlerState.size(CrawlerState.bytesToday(this))),13,cyan))
        add(p,button("Remove crawled entries",false){dialogBuilder().setTitle("Remove crawled entries?").setMessage("Everything the crawler added will be removed, except entries you have marked as favourites. Your own imports are not affected.").setNegativeButton("Cancel",null).setPositiveButton("Remove"){_,_->runTask("Removing crawled entries",{_->CrawlerService.withoutPendingSaves(this){check(CrawlInbox.discard(this)){"Could not remove entries found while locked. Please retry."};db.clearCrawled()}}){n->toast(String.format(Locale.UK,"Removed %,d crawled entries",n));screen()}}.show()})
        add(content,p)
    }
    private fun chooseSpeed(){choose("Crawler speed",CrawlerSettings.speeds.values.toList()){label->val key=CrawlerSettings.speeds.entries.first{it.value==label}.key
        if(key!="ultra"){prefs.edit().putString("crawlSpeed",key).apply();screen();return@choose}
        dialogBuilder().setTitle("Use Ultra speed?").setMessage("Ultra sends up to 600 DHT queries a second and fetches up to 96 torrents' details at once. It finds far more, but it can use several GB of data a day, warms the phone and uses more battery.\n\nBy default Ultra only runs on Wi-Fi while the phone is charging, and drops to Extra fast at other times. You can change that under Speed.").setNegativeButton("Cancel",null).setPositiveButton("Use Ultra"){_,_->prefs.edit().putString("crawlSpeed","ultra").apply();screen()}.show()}}
    private fun choose(title:String,values:List<String>,action:(String)->Unit){dialogBuilder().setTitle(title).setItems(values.toTypedArray()){_,i->action(values[i])}.show()}
    private fun checkForUpdate(){val up=getSharedPreferences("torusapps_update",Context.MODE_PRIVATE);val before=up.getLong("checked",0);toast("Checking torusapps.com…");TorusApps.checkForUpdate(this,true){newer->if(!isFinishing&&!isDestroyed)when{newer!=null->dialogBuilder().setTitle("Update available").setMessage("DHT Crawler Pro $newer is on torusapps.com. You have ${TorusApps.installedVersionName(this)}.").setNegativeButton("Later",null).setPositiveButton("Open page"){_,_->external(TorusApps.PAGE)}.create().show();up.getLong("checked",0)>before->toast("DHT Crawler Pro is up to date");else->toast("Couldn't reach torusapps.com. Try again later.")}}}
    private fun external(url:String){try{startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(url)))}catch(e:ActivityNotFoundException){toast("No browser available")}}
    private fun toast(msg:String){Toast.makeText(this,msg,Toast.LENGTH_LONG).show()}
    inner class Backdrop:Drawable(){
        private val paint=Paint(Paint.ANTI_ALIAS_FLAG);private var fill:Shader?=null;private val spacing=dp(54).toFloat()
        override fun onBoundsChange(b:Rect){super.onBoundsChange(b);if(b.width()>0&&b.height()>0)fill=LinearGradient(b.left.toFloat(),b.top.toFloat(),b.right.toFloat(),b.bottom.toFloat(),intArrayOf(Color.rgb(7,35,51),navy,Color.rgb(24,18,44)),null,Shader.TileMode.CLAMP)}
        override fun draw(c:Canvas){paint.shader=fill;paint.color=navy;c.drawRect(bounds,paint);paint.shader=null;paint.color=0x123E6582;paint.strokeWidth=1f;var x=bounds.left.toFloat();while(x<bounds.right){c.drawLine(x,bounds.top.toFloat(),x,bounds.bottom.toFloat(),paint);x+=spacing};var y=bounds.top.toFloat();while(y<bounds.bottom){c.drawLine(bounds.left.toFloat(),y,bounds.right.toFloat(),y,paint);y+=spacing}}
        override fun setAlpha(alpha:Int){};override fun setColorFilter(cf:ColorFilter?){};@Deprecated("Required by Drawable") override fun getOpacity()=PixelFormat.OPAQUE
    }
    inner class NetworkArt:View(this@MainActivity){
        private val paint=Paint(Paint.ANTI_ALIAS_FLAG);private val xs=FloatArray(6);private val ys=FloatArray(6);private var cx=0f;private var cy=0f;private var radius=0f;private var halo:Shader?=null;private var centre:Shader?=null
        private val dot=dp(6).toFloat();private val ring=dp(11).toFloat();private val core=dp(25).toFloat();private val coreDot=dp(7).toFloat();private val stroke=dp(2).toFloat()
        override fun onSizeChanged(w:Int,h:Int,oldw:Int,oldh:Int){super.onSizeChanged(w,h,oldw,oldh);cx=w/2f;cy=h/2f;radius=minOf(w,h)*.34f;if(radius<=0)return;halo=RadialGradient(cx,cy,radius*1.8f,intArrayOf(0x3900CDDC,0x0000CDDC),null,Shader.TileMode.CLAMP);centre=RadialGradient(cx,cy,dp(24).toFloat(),intArrayOf(green,cyan,0x0006D1E0),null,Shader.TileMode.CLAMP);for(i in 0..5){val a=Math.PI/3*i-Math.PI/2;xs[i]=cx+(kotlin.math.cos(a)*radius).toFloat();ys[i]=cy+(kotlin.math.sin(a)*radius).toFloat()}}
        override fun onDraw(c:Canvas){super.onDraw(c);if(radius<=0)return;paint.shader=halo;c.drawCircle(cx,cy,radius*1.8f,paint);paint.shader=null;paint.strokeWidth=stroke;paint.color=0xAA436D9D.toInt();for(i in 0..5){val j=(i+1)%6;c.drawLine(xs[i],ys[i],xs[j],ys[j],paint);c.drawLine(xs[i],ys[i],cx,cy,paint)};for(i in 0..5){paint.color=if(i%2==0)cyan else violet;c.drawCircle(xs[i],ys[i],dot,paint);paint.color=0x605B9ECF;c.drawCircle(xs[i],ys[i],ring,paint)};paint.shader=centre;c.drawCircle(cx,cy,core,paint);paint.shader=null;paint.color=white;c.drawCircle(cx,cy,coreDot,paint)}
    }
}
