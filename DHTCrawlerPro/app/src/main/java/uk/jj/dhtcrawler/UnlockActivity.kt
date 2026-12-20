// SPDX-License-Identifier: GPL-3.0-only
// DHT Crawler Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.dhtcrawler

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.*

/** Non-exported authentication gate. The caller treats every non-success result as locked. */
class UnlockActivity:Activity(){
    private lateinit var store:LockStore;private lateinit var input:EditText;private lateinit var status:TextView;private lateinit var submit:Button
    private val handler=Handler(Looper.getMainLooper());private var verifying=false;private var showingDelay=false;private var biometricBusy=false
    private val navy=Color.rgb(8,17,30);private val cyan=Color.rgb(5,209,224);private val green=Color.rgb(0,210,153);private val white=Color.rgb(232,243,254);private val muted=Color.rgb(145,165,190)
    private fun dp(n:Int)=(n*resources.displayMetrics.density+.5f).toInt()
    private fun text(s:String,size:Int,col:Int,bold:Boolean=false)=TextView(this).apply{text=s;textSize=size.toFloat();setTextColor(col);gravity=Gravity.CENTER;if(bold)setTypeface(Typeface.DEFAULT,Typeface.BOLD)}
    @Suppress("DEPRECATION") override fun onCreate(state:Bundle?){super.onCreate(state);setResult(RESULT_CANCELED);store=LockStore(this);if(!store.enabled){setResult(RESULT_OK);finish();return};window.addFlags(WindowManager.LayoutParams.FLAG_SECURE);if(Build.VERSION.SDK_INT<35)window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        val wrapper=ScrollView(this).apply{isFillViewport=true;background=GradientDrawable(GradientDrawable.Orientation.TL_BR,intArrayOf(Color.rgb(7,35,51),navy,Color.rgb(24,18,44)))}
        if(Build.VERSION.SDK_INT>=35)wrapper.setOnApplyWindowInsetsListener{v,insets->val p=insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime());v.setPadding(p.left,p.top,p.right,p.bottom);insets}
        val root=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;gravity=Gravity.CENTER;setPadding(dp(30),dp(40),dp(30),dp(30))};wrapper.addView(root,FrameLayout.LayoutParams(-1,-2));setContentView(wrapper)
        val icon=ImageView(this).apply{setImageResource(R.drawable.icon);contentDescription="DHT Crawler Pro"};root.addView(icon,LinearLayout.LayoutParams(dp(96),dp(96)))
        fun add(v:android.view.View,margin:Int=12){root.addView(v,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(margin)})}
        add(text("DHT Crawler Pro",31,white,true),16);add(text("Catalogue locked",18,cyan,true),2);add(text("Enter your password to unlock your encrypted catalogue.",15,muted),14)
        input=EditText(this).apply{hint="Password";setTextColor(white);setHintTextColor(muted);inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD;filters=arrayOf(InputFilter.LengthFilter(256));imeOptions=EditorInfo.IME_ACTION_DONE;gravity=Gravity.CENTER;textSize=21f;isSingleLine=true;setPadding(dp(18),dp(12),dp(18),dp(12));background=GradientDrawable().apply{setColor(Color.rgb(17,31,50));cornerRadius=dp(18).toFloat();setStroke(dp(1),Color.rgb(42,79,99))}};add(PasswordBox.wrap(input,muted,centred=true),24)
        status=text("",14,muted);add(status,6)
        submit=Button(this).apply{setText(R.string.unlock);setTextColor(navy);isAllCaps=false;textSize=17f;background=GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,intArrayOf(cyan,green)).apply{cornerRadius=dp(18).toFloat()};minHeight=dp(54);setOnClickListener{verify()}};add(submit)
        input.setOnEditorActionListener{_,action,_->if(action==EditorInfo.IME_ACTION_DONE){verify();true}else false}
        if(store.biometric&&LockStore.biometricAvailable(this)){add(Button(this).apply{setText(R.string.unlock_biometrics);isAllCaps=false;setTextColor(cyan);background=GradientDrawable().apply{setColor(Color.rgb(17,31,50));cornerRadius=dp(18).toFloat();setStroke(dp(1),Color.rgb(24,85,100))};setOnClickListener{biometric()}})}
        add(text("Privacy by design",13,muted),23);tick();if(store.biometric&&LockStore.biometricAvailable(this))handler.postDelayed({biometric()},300)
    }
    private fun remaining()=try{CatalogueKey.guard(this).remaining()}catch(_:Exception){0L}
    private fun tick(){if(isFinishing||isDestroyed)return;val left=remaining();if(left>0){showingDelay=true;submit.isEnabled=false;status.text="Too many wrong passwords. Try again in ${CatalogueGuard.describe(left)}."}else if(!verifying){submit.isEnabled=true;if(showingDelay){showingDelay=false;status.text=null}};handler.postDelayed({tick()},1000)}
    private fun verify(){if(verifying||remaining()>0)return;val pw=CharArray(input.text.length){input.text[it]};input.text.clear();if(pw.size<CatalogueKey.MIN_PASSWORD){pw.fill('\u0000');status.text="Passwords have at least ${CatalogueKey.MIN_PASSWORD} characters.";return};verifying=true;submit.isEnabled=false;status.text="Checking your password…"
        Thread{var lost=false;val error:String?=try{CatalogueKey.unlock(applicationContext,pw);null}catch(e:CatalogueGuard.Erased){erased=true;e.message}catch(e:CatalogueKey.KeyLost){lost=true;"This phone can no longer read the key that protects your catalogue, so it can't be opened."}catch(e:Exception){e.message?:"Incorrect password."}finally{pw.fill('\u0000')}
            runOnUiThread{if(isFinishing||isDestroyed)return@runOnUiThread;verifying=false;if(error==null)success() else if(erased){status.text=error;submit.isEnabled=false;handler.postDelayed({setResult(RESULT_OK);finish()},3500)} else {status.text=error;submit.isEnabled=remaining()==0L;if(lost)offerFreshStart()}}}.start()}
    private fun offerFreshStart(){android.app.AlertDialog.Builder(this).setTitle("Catalogue can't be opened").setMessage("The key that protects your catalogue can no longer be read on this phone (for example after a security reset), so no password can open it. You can start a new, empty catalogue. Your settings are kept.").setNegativeButton("Not now",null).setPositiveButton("Start a new catalogue"){_,_->CatalogueKey.erase(applicationContext);setResult(RESULT_OK);finish()}.show()}
    @Volatile private var erased=false
    private fun biometric(){if(verifying||biometricBusy||!store.biometric)return;biometricBusy=true;CatalogueBiometrics.unlock(this){error->biometricBusy=false;if(isFinishing||isDestroyed)return@unlock;if(error==null&&CatalogueKey.isOpen)success() else if(error!=null)status.text=error}}
    private fun success(){setResult(RESULT_OK);finish()}
    override fun onDestroy(){CatalogueBiometrics.cancel();handler.removeCallbacksAndMessages(null);super.onDestroy()}
}
