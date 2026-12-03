# AdKit consumer rules: merged into every host app that minifies.

# Public API: everything public lives in the top-level package com.roviora.adkit (CLAUDE.md rule 11).
# Kept so host stack traces and AdKit.events toString()s stay readable. A single '*' does not match
# subpackages, so AdKit's internals (Kotlin `internal` is public in bytecode) are shrunk and renamed.
-keep public class com.roviora.adkit.* { public *; }

# AdKitBannerView is inflated from XML and DebugPanelActivity is in the manifest: AAPT generates
# keep rules for both, nothing to add. Config is parsed with org.json by hand (no reflection).

# The Next-Gen GMA SDK and the Meta adapter ship their own consumer rules. Mediation instantiates
# the adapter by class name; keep it in case an adapter AAR lacks the rule.
-keep class com.google.ads.mediation.facebook.** { *; }
-dontwarn com.facebook.infer.annotation.**
