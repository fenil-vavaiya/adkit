package com.roviora.adkit.demo

import android.annotation.SuppressLint
import android.os.Bundle
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.roviora.adkit.AdKit
import com.roviora.adkit.AdKitEvent
import com.roviora.adkit.AdKitNativeList
import com.roviora.adkit.NativeTemplate
import com.roviora.adkit.demo.databinding.ActivityNativeDemoBinding
import com.roviora.adkit.demo.databinding.ItemContentBinding
import com.roviora.adkit.demo.databinding.ItemNativeAdBinding
import com.roviora.adkit.demo.databinding.ItemNativeHeaderBinding
import kotlinx.coroutines.launch

/** Both native templates, then a list with a native ad every `extras.every_n_items` rows. */
class NativeDemoActivity : AppCompatActivity() {
    private lateinit var binding: ActivityNativeDemoBinding
    private val ads = AdKitNativeList("list_native", defaultEveryN = 5)
    private val adapter = DemoAdapter()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        binding = ActivityNativeDemoBinding.inflate(layoutInflater)
        setContentView(binding.root)
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        binding.list.layoutManager = LinearLayoutManager(this)
        binding.list.adapter = adapter
        // Ad rows appear/disappear with premium and config changes.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                AdKit.events.collect { if (it is AdKitEvent.PremiumChanged || it is AdKitEvent.ConfigApplied) adapter.refresh() }
            }
        }
    }

    private inner class DemoAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        @SuppressLint("NotifyDataSetChanged") // the ad positions all move
        fun refresh() = notifyDataSetChanged()

        // Position 0 is the header (two standalone natives); the list follows.
        override fun getItemCount() = 1 + ads.totalCount(CONTENT_COUNT)

        override fun getItemViewType(position: Int) = when {
            position == 0 -> HEADER
            ads.isAdPosition(position - 1) -> AD
            else -> ITEM
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val inflater = LayoutInflater.from(parent.context)
            return when (viewType) {
                HEADER -> HeaderHolder(ItemNativeHeaderBinding.inflate(inflater, parent, false))
                AD -> AdHolder(ItemNativeAdBinding.inflate(inflater, parent, false))
                else -> ItemHolder(ItemContentBinding.inflate(inflater, parent, false))
            }
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (holder) {
                is HeaderHolder -> holder.bind()
                is AdHolder -> ads.bind(holder.b.adContainer, this@NativeDemoActivity, NativeTemplate.SMALL)
                is ItemHolder -> {
                    val index = ads.contentPosition(position - 1)
                    holder.b.title.text = getString(R.string.native_item, index + 1)
                    holder.b.subtitle.text = getString(R.string.native_item_sub, index + 1, CONTENT_COUNT)
                }
            }
        }
    }

    private inner class HeaderHolder(val b: ItemNativeHeaderBinding) : RecyclerView.ViewHolder(b.root) {
        fun bind() {
            AdKit.bindNative(b.small, this@NativeDemoActivity, "native_small", NativeTemplate.SMALL)
            AdKit.bindNative(b.medium, this@NativeDemoActivity, "files_native", NativeTemplate.MEDIUM)
            b.premium.setOnCheckedChangeListener(null)
            b.premium.isChecked = AdKit.isPremium
            b.premium.setOnCheckedChangeListener { _, on -> AdKit.setPremium(on) }
        }
    }

    private class AdHolder(val b: ItemNativeAdBinding) : RecyclerView.ViewHolder(b.root)
    private class ItemHolder(val b: ItemContentBinding) : RecyclerView.ViewHolder(b.root)

    private companion object {
        const val CONTENT_COUNT = 40
        const val HEADER = 0
        const val ITEM = 1
        const val AD = 2
    }
}
