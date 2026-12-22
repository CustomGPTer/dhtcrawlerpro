// SPDX-License-Identifier: GPL-3.0-only
// DHT Crawler Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.dhtcrawler

import android.app.Activity
import android.content.Intent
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
    companion object { const val RESULT_ERASED = Activity.RESULT_FIRST_USER + 1 }
    private var request: String? = null
    private var resumed = false
    private var completed = false
    private var pendingProof: Intent? = null
    private var automaticBiometric = true
    private var needsRecovery = false
    private lateinit var store:LockStore;private lateinit var input:EditText;private lateinit var status:TextView;private lateinit var submit:Button
    private val handler=Handler(Looper.getMainLooper());private var verifying=false;private var showingDelay=false;private var biometricBusy=false
    private val navy=Color.rgb(8,17,30);private val cyan=Color.rgb(5,209,224);private val green=Color.rgb(0,210,153);private val white=Color.rgb(232,243,254);private val muted=Color.rgb(145,165,190)
    private fun dp(n:Int)=(n*resources.displayMetrics.density+.5f).toInt()
    private fun text(s:String,size:Int,col:Int,bold:Boolean=false)=TextView(this).apply{text=s;textSize=size.toFloat();setTextColor(col);gravity=Gravity.CENTER;if(bold)setTypeface(Typeface.DEFAULT,Typeface.BOLD)}
    @Suppress("DEPRECATION") override fun onCreate(state:Bundle?){super.onCreate(state);setResult(RESULT_CANCELED);store=LockStore(this);if(!store.enabled){finish();return};window.addFlags(WindowManager.LayoutParams.FLAG_SECURE);if(Build.VERSION.SDK_INT<35)window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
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
        add(text("Privacy by design",13,muted),23);tick()
    }
    override fun onResume() {
        super.onResume()
        if (isFinishing || completed || !::input.isInitialized) return
        resumed = true
        pendingProof?.let { pendingProof = null; success(it); return }
        if (request == null) {
            request = try { CatalogueKey.beginUnlock() } catch (_: Exception) { finish(); return }
            needsRecovery = CatalogueKey.recoveryNeeded(this)
            if (needsRecovery) {
                status.text = "The catalogue key is unavailable."
                submit.isEnabled = false
                recovery()
            } else if (automaticBiometric && store.biometric && LockStore.biometricAvailable(this)) {
                automaticBiometric = false
                val current = request
                handler.postDelayed({ if (request == current && resumed) biometric() }, 300)
            }
        }
    }
    private fun remaining() = try { CatalogueKey.guard(this).remaining() } catch (_: Exception) { 0L }
    private fun tick() {
        if (isFinishing || isDestroyed || completed) return
        val left = remaining()
        submit.isEnabled = !verifying && !biometricBusy && !needsRecovery && left == 0L
        if (left > 0 && !needsRecovery && !verifying) {
            showingDelay = true
            status.text = "Too many wrong passwords. Try again in ${CatalogueGuard.describe(left)}."
        } else if (!verifying && showingDelay) {
            showingDelay = false
            status.text = null
        }
        handler.postDelayed({ tick() }, 1000)
    }
    private fun verify() {
        val current = request ?: return
        if (!resumed || verifying || biometricBusy || completed || needsRecovery || remaining() > 0L) return
        val pw = CharArray(input.text.length) { input.text[it] }
        input.text.clear()
        if (pw.size < CatalogueKey.MIN_PASSWORD) {
            pw.fill('\u0000')
            status.text = "Passwords have at least ${CatalogueKey.MIN_PASSWORD} characters."
            return
        }
        verifying = true
        submit.isEnabled = false
        status.text = "Checking your password…"
        Thread {
            val outcome = try { Result.success(CatalogueKey.unlock(applicationContext, pw, current)) }
                catch (e: Exception) { Result.failure(e) } finally { pw.fill('\u0000') }
            runOnUiThread {
                if (isFinishing || isDestroyed || completed) return@runOnUiThread
                val error = outcome.exceptionOrNull()
                if (error is CatalogueGuard.Erased) { erased(); return@runOnUiThread }
                if (request != current) return@runOnUiThread
                verifying = false
                val data = outcome.getOrNull()
                if (data != null) { success(data); return@runOnUiThread }
                status.text = error?.message ?: "Unable to unlock. Try again."
                needsRecovery = error is CatalogueKey.KeyLost || error is CatalogueKey.EraseFailed
                submit.isEnabled = !needsRecovery && remaining() == 0L
                if (needsRecovery) recovery()
            }
        }.start()
    }
    private fun recovery() {
        if (isFinishing || isDestroyed) return
        android.app.AlertDialog.Builder(this).setTitle("Catalogue unavailable")
            .setMessage("The catalogue key or protected settings could not be read, or a previous erase is incomplete. This may be temporary. Check storage and retry before resetting. A reset deletes the local catalogue. An existing backup can be restored afterwards in Settings.")
            .setCancelable(false)
            .setNegativeButton("Close") { _, _ -> finish() }
            .setPositiveButton("Retry") { _, _ -> recreate() }
            .setNeutralButton("Reset options") { _, _ ->
                android.app.AlertDialog.Builder(this).setTitle("Permanently erase this catalogue?")
                    .setMessage("This removes the local catalogue, password, saved searches, history and keyword filters. It cannot be undone. Your exported files remain separate.")
                    .setCancelable(false)
                    .setNegativeButton("Cancel") { _, _ -> recovery() }
                    .setPositiveButton("Erase and start over") { _, _ ->
                        status.text = "Erasing the catalogue…"
                        verifying = true
                        Thread {
                            val ok = try { CatalogueKey.erase(applicationContext); true } catch (_: Exception) { false }
                            runOnUiThread {
                                if (isFinishing || isDestroyed) return@runOnUiThread
                                verifying = false
                                if (ok) erased() else {
                                    status.text = "Cleanup could not be verified. Retry when storage is available."
                                    recovery()
                                }
                            }
                        }.start()
                    }.show()
            }.show()
    }
    private fun erased() {
        completed = true
        setResult(RESULT_ERASED)
        Toast.makeText(applicationContext, "The local catalogue and saved searches were erased.", Toast.LENGTH_LONG).show()
        finish()
    }
    private fun biometric() {
        val current = request ?: return
        if (!resumed || verifying || biometricBusy || completed || needsRecovery || !store.biometric || Build.VERSION.SDK_INT < 30) return
        biometricBusy = true
        submit.isEnabled = false
        CatalogueBiometrics.unlock(this, current) { data, error ->
            if (request != current || completed || isFinishing || isDestroyed) return@unlock
            biometricBusy = false
            if (data != null) success(data) else {
                submit.isEnabled = remaining() == 0L
                status.text = error ?: "Use your password to continue."
            }
        }
    }
    private fun success(data:Intent) {
        if (completed || isFinishing || isDestroyed) return
        // Authentication may finish while the window is losing focus. Only
        // deliver to the caller if still visible. Stopping revokes the ticket.
        if (!resumed) { pendingProof = data; return }
        completed = true
        setResult(RESULT_OK, data)
        finish()
    }
    override fun onPause() { resumed = false; super.onPause() }
    override fun onStop() {
        CatalogueBiometrics.cancel(this)
        if (!completed) request?.let { CatalogueKey.cancelUnlock(applicationContext, it) }
        request = null
        pendingProof = null
        biometricBusy = false
        verifying = false
        if (::input.isInitialized) {
            input.text.clear()
            PasswordBox.mask(input, true)
        }
        super.onStop()
    }
    override fun onDestroy() {
        CatalogueBiometrics.cancel(this)
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}
