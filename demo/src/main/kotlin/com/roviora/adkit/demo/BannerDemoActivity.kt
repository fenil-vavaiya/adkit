package com.roviora.adkit.demo

import android.os.Bundle
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.roviora.adkit.AdKit
import com.roviora.adkit.AdKitDebugApi
import com.roviora.adkit.demo.databinding.ActivityBannerDemoBinding

/** Every banner size, XML and code binding, and a collapsible banner anchored at the bottom. */
@OptIn(AdKitDebugApi::class)
class BannerDemoActivity : AppCompatActivity() {
    private lateinit var binding: ActivityBannerDemoBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        binding = ActivityBannerDemoBinding.inflate(layoutInflater)
        setContentView(binding.root)
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        bindAll()
        binding.rebind.setOnClickListener {
            listOf(binding.fixed, binding.mrec, binding.collapsible).forEach { AdKit.unbind(it) }
            bindAll()
            DemoLog.add("banners re-bound")
        }
        binding.premium.isChecked = AdKit.isPremium
        binding.premium.setOnCheckedChangeListener { _, on -> AdKit.setPremium(on) }
        binding.noFill.setOnCheckedChangeListener { _, on -> AdKit.setSimulateNoFill(on) }
    }

    private fun bindAll() {
        // home_banner binds itself (AdKitBannerView in XML); the rest are code bindings.
        AdKit.bindBanner(binding.fixed, this, "banner_fixed")
        AdKit.bindBanner(binding.mrec, this, "banner_mrec")
        AdKit.bindBanner(binding.collapsible, this, "banner_collapsible")
    }

    override fun onDestroy() {
        if (isFinishing) AdKit.setSimulateNoFill(false)
        super.onDestroy()
    }
}
