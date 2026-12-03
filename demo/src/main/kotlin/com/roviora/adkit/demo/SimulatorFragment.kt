package com.roviora.adkit.demo

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.ViewModel
import com.roviora.adkit.AdKit
import com.roviora.adkit.AdKitDebugApi
import com.roviora.adkit.AdKitSimulator
import com.roviora.adkit.SimulatorResult
import com.roviora.adkit.demo.databinding.FragmentSimulatorBinding

/** Holds the simulator and its log across tab switches and rotation. */
@OptIn(AdKitDebugApi::class)
class SimulatorViewModel : ViewModel() {
    val simulator: AdKitSimulator? = AdKit.createSimulator()
    val log = ArrayDeque<String>()

    fun add(line: String) {
        log.addLast(line)
        while (log.size > MAX_LINES) log.removeFirst()
    }

    private companion object {
        const val MAX_LINES = 600
    }
}

@OptIn(AdKitDebugApi::class)
class SimulatorFragment : Fragment() {
    private var _binding: FragmentSimulatorBinding? = null
    private val binding get() = _binding!!
    private val vm: SimulatorViewModel by viewModels()
    private var placements: List<String> = emptyList()

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentSimulatorBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val sim = vm.simulator ?: return
        binding.premium.isChecked = sim.premium
        binding.adReady.isChecked = sim.adReady
        binding.consentOk.isChecked = sim.consentAllowed
        binding.premium.setOnCheckedChangeListener { _, on -> sim.premium = on; note("premium = $on") }
        binding.adReady.setOnCheckedChangeListener { _, on -> sim.adReady = on; note("ad ready = $on") }
        binding.consentOk.setOnCheckedChangeListener { _, on -> sim.consentAllowed = on; note("consent = $on") }

        binding.trigger.setOnClickListener { selected()?.let { vm.add(format(sim.trigger(it))); render() } }
        binding.trigger100.setOnClickListener {
            selected()?.let { p -> repeat(100) { vm.add(format(sim.trigger(p))) }; render() }
        }
        binding.plusMinute.setOnClickListener { sim.advanceSeconds(60); note("+1 min") }
        binding.plusHour.setOnClickListener { sim.advanceSeconds(3600); note("+1 h") }
        binding.nextDay.setOnClickListener { sim.nextDay(); note("next day → session ${sim.sessionNumber}") }
        binding.newSession.setOnClickListener { sim.newSession(); note("new session ${sim.sessionNumber}") }
        binding.newUser.setOnClickListener { sim.becomeNewUser(); note("new user: counters, caps, sessions wiped") }
        binding.clearLog.setOnClickListener { vm.log.clear(); render() }

        collectWhileStarted(AdKit.configInfo) {
            val now = sim.placements()
            if (now != placements) {
                val keep = selected()
                placements = now
                binding.placement.adapter = ArrayAdapter(
                    requireContext(), android.R.layout.simple_spinner_dropdown_item,
                    now.ifEmpty { listOf(getString(R.string.sim_no_placements)) },
                )
                keep?.let { now.indexOf(it) }?.takeIf { it >= 0 }?.let { binding.placement.setSelection(it) }
            }
        }
        render()
    }

    private fun selected(): String? = placements.getOrNull(binding.placement.selectedItemPosition)

    private fun note(text: String) {
        vm.add("— $text")
        render()
    }

    private fun format(r: SimulatorResult): String {
        val verdict = if (r.shown) "SHOW" else "SKIP(${r.reason})"
        val count = r.counter?.let { "count=$it" } ?: "count=–"
        return "#${r.index.toString().padEnd(3)} ${verdict.padEnd(17)} $count  sess=${r.sessionShows} day=${r.dayShows}  ${r.detail}"
    }

    private fun render() {
        val sim = vm.simulator ?: return
        binding.clock.text = "session ${sim.sessionNumber} · ${formatTime(sim.nowMillis)}"
        binding.log.text = vm.log.joinToString("\n")
        binding.logScroll.post { _binding?.logScroll?.fullScroll(View.FOCUS_DOWN) }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
