package com.roviora.adkit.demo

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.roviora.adkit.AdKit
import com.roviora.adkit.AdKitDebugApi
import com.roviora.adkit.UnitCacheInfo
import com.roviora.adkit.demo.databinding.FragmentFormatsBinding
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(AdKitDebugApi::class)
class FormatsFragment : Fragment() {
    private var _binding: FragmentFormatsBinding? = null
    private val binding get() = _binding!!

    private val pickPhoto = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        DemoLog.add("photo picker returned ${if (uri == null) "nothing" else "a photo"}")
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentFormatsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        binding.interstitial.setOnClickListener {
            AdKit.showInterstitial(requireActivity(), "pdf_saved", DemoLog.counted("showInterstitial(pdf_saved)", "onDone"))
        }
        binding.rewarded.setOnClickListener {
            AdKit.showRewarded(
                requireActivity(), "unlock_export",
                onReward = DemoLog.counted("showRewarded(unlock_export)", "onReward"),
                onDone = DemoLog.counted("showRewarded(unlock_export)", "onDone"),
            )
        }
        binding.rewardedInterstitial.setOnClickListener {
            AdKit.showRewardedInterstitial(
                requireActivity(), "bonus",
                onReward = DemoLog.counted("showRewardedInterstitial(bonus)", "onReward"),
                onDone = DemoLog.counted("showRewardedInterstitial(bonus)", "onDone"),
            )
        }
        binding.suppress.setOnClickListener { AdKit.suppressNextAppOpen(); DemoLog.add("suppressNextAppOpen()") }
        binding.pickSuppressed.setOnClickListener {
            AdKit.suppressNextAppOpen()
            DemoLog.add("suppressNextAppOpen() + photo picker")
            pickPhoto.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }
        binding.pickPlain.setOnClickListener {
            DemoLog.add("photo picker (no suppression)")
            pickPhoto.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }
        binding.splashDemo.setOnClickListener { startActivity(SplashActivity.demoIntent(requireContext())) }
        binding.excluded.setOnClickListener { startActivity(Intent(requireContext(), ExcludedDemoActivity::class.java)) }
        binding.showThenFinish.setOnClickListener { startActivity(Intent(requireContext(), ShowThenFinishActivity::class.java)) }
        binding.clearLog.setOnClickListener { DemoLog.clear() }
        binding.bannerScreen.setOnClickListener { startActivity(Intent(requireContext(), BannerDemoActivity::class.java)) }
        binding.nativeScreen.setOnClickListener { startActivity(Intent(requireContext(), NativeDemoActivity::class.java)) }
        binding.rapid.setOnClickListener { rapidTriggers(200) }
        binding.premiumMidAd.setOnClickListener {
            // Robustness: premium turns on while the interstitial is on screen.
            AdKit.showInterstitial(requireActivity(), "pdf_saved", DemoLog.counted("premiumMidAd(pdf_saved)", "onDone"))
            Handler(Looper.getMainLooper()).postDelayed({ AdKit.setPremium(true); DemoLog.add("setPremium(true) while the ad is up") }, 4000)
        }
        binding.noFill.setOnCheckedChangeListener { _, on -> AdKit.setSimulateNoFill(on); DemoLog.add("simulate no fill = $on") }
        binding.shortExpiry.setOnCheckedChangeListener { _, on -> AdKit.setDebugExpirySeconds(if (on) 30 else null); DemoLog.add("short expiry = $on") }

        collectWhileStarted(DemoLog.lines) { lines ->
            binding.log.text = lines.joinToString("\n")
            binding.logScroll.post { _binding?.logScroll?.fullScroll(View.FOCUS_DOWN) }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (true) {
                    renderCache(AdKit.unitCacheInfo())
                    delay(1000)
                }
            }
        }
    }

    /** Fires [n] interstitial triggers in one frame; each onDone must fire exactly once. */
    private fun rapidTriggers(n: Int) {
        val fired = IntArray(n)
        val activity = requireActivity()
        repeat(n) { i -> AdKit.showInterstitial(activity, "pdf_saved") { fired[i]++ } }
        DemoLog.add("rapid: $n triggers sent")
        Handler(Looper.getMainLooper()).postDelayed({
            val once = fired.count { it == 1 }
            val dup = fired.count { it > 1 }
            val missing = fired.count { it == 0 }
            DemoLog.add("rapid: onDone once=$once duplicates=$dup pending=$missing (pending = the one shown ad, until closed)")
        }, 3000)
    }

    private fun renderCache(units: List<UnitCacheInfo>) {
        val b = _binding ?: return
        b.rewardedReady.text = getString(R.string.formats_rewarded_ready, AdKit.isRewardedReady("unlock_export").toString())
        b.cache.text = if (units.isEmpty()) getString(R.string.formats_cache_empty) else units.joinToString("\n") { u ->
            buildString {
                append(u.unit.padEnd(28)).append(u.state.padEnd(8))
                u.ageMs?.let { append(" age ${it / 1000}s") }
                u.waterfallIndex?.let { append(" wf[$it]") }
                if (u.attempt > 0) append(" attempt ${u.attempt}")
                u.retryInMs?.let { append(" retry in ${it / 1000}s") }
                u.lastError?.let { append("\n    ").append(it.take(90)) }
            }
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
