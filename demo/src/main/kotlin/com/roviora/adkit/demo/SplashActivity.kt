package com.roviora.adkit.demo

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import com.roviora.adkit.AdKit

/** Launcher splash: runSplash (consent → config → cold-start app open) → Main. Also the splash demo. */
class SplashActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_splash)
        val demo = intent.getBooleanExtra(EXTRA_DEMO, false)
        AdKit.runSplash(this, DemoLog.counted("runSplash(${if (demo) "demo" else "launch"})", "onDone") {
            if (isFinishing || isDestroyed) return@counted
            if (!demo) startActivity(Intent(this, MainActivity::class.java))
            finish()
        })
    }

    companion object {
        private const val EXTRA_DEMO = "demo"
        fun demoIntent(context: Context) = Intent(context, SplashActivity::class.java).putExtra(EXTRA_DEMO, true)
    }
}
