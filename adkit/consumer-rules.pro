# AdKit consumer rules — merged into every host app that minifies.

# Public API (reflection-free, but keep names stable for host stack traces and the debug panel).
-keep public class com.roviora.adkit.** { public *; }

# Config data classes are built from org.json by hand (no reflection), nothing else to keep.

# Next-Gen GMA SDK and the Meta adapter ship their own consumer rules; keep the adapter class
# that mediation instantiates by name, in case an older adapter AAR lacks it.
-keep class com.google.ads.mediation.facebook.** { *; }
-dontwarn com.facebook.infer.annotation.**
