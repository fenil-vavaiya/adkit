package com.roviora.adkit.demo

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.roviora.adkit.AdKit
import com.roviora.adkit.AdKitDebugApi
import com.roviora.adkit.ConsentDebugGeography
import com.roviora.adkit.OverrideResult
import com.roviora.adkit.demo.databinding.FragmentConfigBinding
import kotlinx.coroutines.launch

@OptIn(AdKitDebugApi::class)
class ConfigFragment : Fragment() {
    private var _binding: FragmentConfigBinding? = null
    private val binding get() = _binding!!

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentConfigBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val geos = ConsentDebugGeography.entries
        binding.geography.adapter = ArrayAdapter(requireContext(), android.R.layout.simple_spinner_dropdown_item, geos.map { it.name })
        binding.geography.onSelected { AdKit.setConsentDebugGeography(geos[it]) }

        binding.forceFetch.setOnClickListener {
            AdKit.forceFetchConfig()
            binding.overrideResult.setText(R.string.config_fetch_requested)
        }
        binding.gatherConsent.setOnClickListener {
            AdKit.gatherConsent(requireActivity()) { _binding?.overrideResult?.setText(R.string.config_consent_done) }
        }
        binding.resetConsent.setOnClickListener { AdKit.resetConsent() }
        binding.privacyOptions.setOnClickListener { AdKit.showPrivacyOptions(requireActivity()) }

        binding.applyOverride.setOnClickListener { applyOverride(binding.overrideJson.text.toString()) }
        binding.resetOverride.setOnClickListener {
            viewLifecycleOwner.lifecycleScope.launch {
                AdKit.clearLocalOverride()
                _binding?.overrideResult?.setText(R.string.config_override_cleared)
            }
        }
        binding.presetCounter.setOnClickListener { binding.overrideJson.setText(Presets.counter("daily")) }
        binding.presetAfterShow.setOnClickListener { binding.overrideJson.setText(Presets.counter("after_show")) }
        binding.presetFormats.setOnClickListener { binding.overrideJson.setText(Presets.FORMATS) }
        binding.presetBroken.setOnClickListener { binding.overrideJson.setText(Presets.BROKEN) }

        collectWhileStarted(AdKit.configInfo) { info ->
            if (info == null) return@collectWhileStarted
            binding.status.text = buildString {
                appendLine("firebase      ${if (info.firebaseAvailable) "available" else "NOT initialised (local defaults + last good)"}")
                appendLine("last fetch    ${if (info.lastFetchMillis > 0) formatTime(info.lastFetchMillis) else getString(R.string.never)}")
                appendLine("fetch status  ${info.lastFetchStatus}")
                appendLine("override      ${if (info.hasLocalOverride) "ACTIVE" else getString(R.string.none)}")
                append("last error    ${info.lastError ?: getString(R.string.none)}")
            }
            if (binding.overrideJson.text.isNullOrEmpty() && info.localOverrideJson != null) {
                binding.overrideJson.setText(info.localOverrideJson)
            }
            val width = info.entries.maxOfOrNull { it.path.length } ?: 0
            binding.entries.text = info.entries.joinToString("\n") { e ->
                "${e.path.padEnd(width)}  ${e.value}  · ${e.source}"
            }
        }
        collectWhileStarted(AdKit.consentInfo) { c ->
            if (c == null) return@collectWhileStarted
            binding.consent.text = buildString {
                appendLine("canRequestAds   ${c.canRequestAds}")
                appendLine("status          ${c.status} (gathered this launch: ${c.gatheredThisLaunch})")
                appendLine("privacyOptions  ${if (c.privacyOptionsRequired) "REQUIRED" else "not required"}")
                appendLine("debugGeography  ${c.debugGeography}")
                appendLine("SDK             ${c.sdkState}, test ads: ${c.testAds}")
                append("error           ${c.lastError ?: getString(R.string.none)}")
            }
            binding.privacyOptions.isEnabled = c.privacyOptionsRequired
            val pos = c.debugGeography.ordinal
            if (binding.geography.selectedItemPosition != pos) binding.geography.setSelection(pos)
        }
    }

    private fun applyOverride(json: String) {
        viewLifecycleOwner.lifecycleScope.launch {
            val msg = when (val r = AdKit.setLocalOverride(json)) {
                is OverrideResult.Applied ->
                    if (r.warnings.isEmpty()) getString(R.string.config_override_applied)
                    else getString(R.string.config_override_applied_warnings, r.warnings.joinToString("; "))
                is OverrideResult.Rejected -> getString(R.string.config_override_rejected, r.reason)
            }
            _binding?.overrideResult?.text = msg
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}

/** Ready-made overrides for the Session 1 "done when" checks. */
object Presets {
    fun counter(reset: String): String = """
        {
          "new_user": { "grace_sessions": 0, "grace_minutes": 0 },
          "fullscreen": { "cooldown_sec": 0 },
          "placements": {
            "pdf_saved": { "start_after": 1, "show_every": 3, "reset": "$reset", "cooldown_sec": 0 }
          }
        }
    """.trimIndent()

    /** Session 2 format checks: every trigger eligible, short app-open background, waits + overlay. */
    val FORMATS: String = """
        {
          "new_user": { "grace_sessions": 0, "grace_minutes": 0 },
          "fullscreen": { "cooldown_sec": 0, "max_per_session": 50, "max_per_day": 100, "loading_overlay_ms": 600 },
          "app_open": { "min_background_sec": 10, "cooldown_sec": 0, "skip_after_fullscreen_sec": 10, "cold_start_timeout_ms": 8000 },
          "placements": {
            "pdf_saved": { "start_after": 0, "show_every": 1, "reset": "session", "load_timeout_ms": 5000 },
            "unlock_export": { "load_timeout_ms": 5000 },
            "bonus": { "start_after": 0, "show_every": 1 }
          }
        }
    """.trimIndent()

    const val BROKEN = """{ "ads_enabled": false, "fullscreen": { "cooldown_sec": 0 """
}
