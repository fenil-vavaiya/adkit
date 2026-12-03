package com.roviora.adkit.demo

import android.os.Bundle
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.commit
import com.roviora.adkit.demo.databinding.ActivityMainBinding

class MainActivity : AppCompatActivity() {
    private lateinit var binding: ActivityMainBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        ViewCompat.setOnApplyWindowInsetsListener(binding.main) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        binding.bottomNav.inflateMenu(R.menu.bottom_nav)
        binding.bottomNav.setOnItemSelectedListener { item ->
            show(item.itemId)
            true
        }
        if (savedInstanceState == null) binding.bottomNav.selectedItemId = R.id.tab_config
    }

    private fun show(tabId: Int) {
        val tag = tabId.toString()
        supportFragmentManager.commit {
            supportFragmentManager.fragments.forEach { hide(it) }
            val existing = supportFragmentManager.findFragmentByTag(tag)
            if (existing != null) show(existing) else add(R.id.container, create(tabId), tag)
        }
    }

    private fun create(tabId: Int): Fragment = when (tabId) {
        R.id.tab_simulator -> SimulatorFragment()
        R.id.tab_formats -> FormatsFragment()
        R.id.tab_debug -> DebugFragment()
        else -> ConfigFragment()
    }
}
