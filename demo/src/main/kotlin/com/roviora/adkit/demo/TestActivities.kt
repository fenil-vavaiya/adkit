package com.roviora.adkit.demo

import android.os.Bundle
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.roviora.adkit.AdKit

/** In app_open.excluded_screens: an app open ad must never show here. */
class ExcludedDemoActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(TextView(this).apply {
            setText(R.string.excluded_text)
            setPadding(48, 160, 48, 48)
        })
    }
}

/** Calls showInterstitial and finishes immediately: onDone must still fire exactly once. */
class ShowThenFinishActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(TextView(this).apply { setText(R.string.show_finish_text) })
        AdKit.showInterstitial(this, "pdf_saved", DemoLog.counted("showInterstitial(pdf_saved) then finish()", "onDone"))
        finish()
    }
}
