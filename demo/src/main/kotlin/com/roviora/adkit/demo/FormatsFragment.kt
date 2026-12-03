package com.roviora.adkit.demo

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.roviora.adkit.AdKit
import com.roviora.adkit.demo.databinding.FragmentFormatsBinding
import kotlinx.coroutines.launch

class FormatsFragment : Fragment() {
    private var _binding: FragmentFormatsBinding? = null
    private val binding get() = _binding!!
    private val lines = ArrayDeque<String>()

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentFormatsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        binding.interstitial.setOnClickListener {
            AdKit.showInterstitial(requireActivity(), "pdf_saved") { add("onDone(pdf_saved)") }
        }
        binding.rewarded.setOnClickListener {
            AdKit.showRewarded(requireActivity(), "unlock_export", onReward = { add("onReward(unlock_export)") }) {
                add("onDone(unlock_export)")
            }
        }
        binding.rewardedInterstitial.setOnClickListener {
            AdKit.showRewardedInterstitial(requireActivity(), "bonus", onReward = { add("onReward(bonus)") }) {
                add("onDone(bonus)")
            }
        }
        // Events are collected for the fragment's whole life so nothing is missed while hidden.
        viewLifecycleOwner.lifecycleScope.launch { AdKit.events.collect { add(it.toString()) } }
    }

    private fun add(line: String) {
        lines.addLast("${formatTime(System.currentTimeMillis()).takeLast(8)}  $line")
        while (lines.size > 300) lines.removeFirst()
        _binding?.events?.text = lines.joinToString("\n")
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
