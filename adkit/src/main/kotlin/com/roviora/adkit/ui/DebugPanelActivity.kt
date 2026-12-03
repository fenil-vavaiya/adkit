package com.roviora.adkit.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.roviora.adkit.AdKit
import com.roviora.adkit.AdKitDebugApi
import com.roviora.adkit.R
import com.roviora.adkit.util.guard
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * AdKit's own debug panel (AdKit.openDebugPanel): status, consent, premium, counters / caps /
 * cooldowns per placement, cache state per unit, the last 50 events and warnings/errors, and the
 * resolved config with sources. Refreshes every second while visible.
 */
@OptIn(AdKitDebugApi::class)
internal class DebugPanelActivity : ComponentActivity() {

    private val adapter = LinesAdapter()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val engine = AdKit.engineOrNull
        if (engine == null || (!engine.isDebuggable && !engine.config.debugPanel)) {
            finish()
            return
        }
        setContentView(R.layout.adkit_debug_panel)
        findViewById<RecyclerView>(R.id.adkit_debug_list).apply {
            layoutManager = LinearLayoutManager(this@DebugPanelActivity)
            adapter = this@DebugPanelActivity.adapter
        }
        findViewById<Button>(R.id.adkit_debug_fetch).setOnClickListener {
            AdKit.forceFetchConfig()
            Toast.makeText(this, R.string.adkit_debug_fetch_started, Toast.LENGTH_SHORT).show()
        }
        findViewById<Button>(R.id.adkit_debug_inspector).setOnClickListener { AdKit.openAdInspector(this) }
        findViewById<Button>(R.id.adkit_debug_reset).setOnClickListener {
            guard("reset counters") { engine.gatekeeper.resetCounters() }
            Toast.makeText(this, R.string.adkit_debug_counters_reset, Toast.LENGTH_SHORT).show()
            refresh()
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (true) {
                    refresh()
                    delay(REFRESH_MS)
                }
            }
        }
    }

    private fun refresh() {
        val engine = AdKit.engineOrNull ?: return
        val sections = guard("debug sections") { engine.debugSections() } ?: return
        adapter.submit(sections.flatMap { (title, lines) -> listOf(Row(getString(title), true)) + lines.map { Row(it, false) } })
    }

    private data class Row(val text: String, val header: Boolean)

    private class LinesAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        private var rows: List<Row> = emptyList()

        @Suppress("NotifyDataSetChanged") // a whole new snapshot every second; positions mean nothing
        fun submit(newRows: List<Row>) {
            if (newRows == rows) return
            rows = newRows
            notifyDataSetChanged()
        }

        override fun getItemCount() = rows.size
        override fun getItemViewType(position: Int) = if (rows[position].header) 1 else 0

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val layout = if (viewType == 1) R.layout.adkit_debug_item_header else R.layout.adkit_debug_item_line
            val v = LayoutInflater.from(parent.context).inflate(layout, parent, false)
            return object : RecyclerView.ViewHolder(v) {}
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            (holder.itemView as TextView).text = rows[position].text
        }
    }

    private companion object {
        const val REFRESH_MS = 1_000L
    }
}

