package com.roviora.adkit.demo

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import com.roviora.adkit.AdKit
import com.roviora.adkit.AdKitDebugApi
import com.roviora.adkit.demo.databinding.FragmentDebugBinding

@OptIn(AdKitDebugApi::class)
class DebugFragment : Fragment() {
    private var _binding: FragmentDebugBinding? = null
    private val binding get() = _binding!!

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentDebugBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        binding.openPanel.setOnClickListener { AdKit.openDebugPanel(requireActivity()) }
        binding.adInspector.setOnClickListener { AdKit.openAdInspector(requireActivity()) }
        binding.suppressAppOpen.setOnClickListener { AdKit.suppressNextAppOpen() }
        binding.premium.isChecked = AdKit.isPremium
        binding.premium.setOnCheckedChangeListener { _, on -> AdKit.setPremium(on) }
        collectWhileStarted(AdKit.configInfo) {
            binding.extra.text = getString(R.string.debug_extra, AdKit.placementExtra("files_native", "every_n_items", default = 8))
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
