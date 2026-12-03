package com.roviora.adkit.config

import com.roviora.adkit.AdFormat
import org.json.JSONArray
import org.json.JSONObject

/** Shape of one config value. The validator keeps values that match and drops (and reports) the rest. */
internal sealed class Spec {
    object Bool : Spec()
    data class Num(val min: Long, val max: Long) : Spec()
    object Str : Spec()
    data class OneOf(val values: Set<String>) : Spec()
    object NumList : Spec()
    object StrList : Spec()
    object FreeObject : Spec()
    data class Obj(val fields: Map<String, Spec>) : Spec()
    data class MapOf(val value: Spec) : Spec()
}

internal object ConfigSchema {
    private const val DAY_SEC = 86_400L

    private val placement = Spec.Obj(
        mapOf(
            "enabled" to Spec.Bool,
            "format" to Spec.OneOf(setOf("interstitial", "rewarded", "rewarded_interstitial", "banner", "native")),
            "unit" to Spec.Str,
            "preload" to Spec.OneOf(PreloadMode.entries.map { it.key }.toSet()),
            "extras" to Spec.FreeObject,
            "start_after" to Spec.Num(0, 1_000_000),
            "show_every" to Spec.Num(1, 1_000_000),
            "reset" to Spec.OneOf(CounterReset.entries.map { it.key }.toSet()),
            "cooldown_sec" to Spec.Num(0, DAY_SEC),
            "load_timeout_ms" to Spec.Num(0, 10_000),
            "reward_if_unavailable" to Spec.Bool,
            "size" to Spec.OneOf(BannerSize.entries.map { it.key }.toSet()),
            "collapsible" to Spec.OneOf(Collapsible.entries.map { it.key }.toSet()),
            "reserve_space" to Spec.Bool,
            "template" to Spec.Str,
            "pool_size" to Spec.Num(1, 5),
        )
    )

    val ROOT = Spec.Obj(
        mapOf(
            "schema" to Spec.Num(0, 1_000),
            "ads_enabled" to Spec.Bool,
            "test_mode" to Spec.Bool,
            "debug_panel" to Spec.Bool,
            "min_app_version_code" to Spec.Num(0, Long.MAX_VALUE),
            "disabled_app_version_codes" to Spec.NumList,
            "session_timeout_min" to Spec.Num(1, 24 * 60),
            "new_user" to Spec.Obj(mapOf("grace_sessions" to Spec.Num(0, 100), "grace_minutes" to Spec.Num(0, 60 * 24 * 30))),
            "formats" to Spec.Obj(AdFormat.entries.associate { it.key to Spec.Bool }),
            "fullscreen" to Spec.Obj(
                mapOf(
                    "cooldown_sec" to Spec.Num(0, DAY_SEC),
                    "max_per_session" to Spec.Num(0, 1_000),
                    "max_per_day" to Spec.Num(0, 1_000),
                    "loading_overlay_ms" to Spec.Num(0, 5_000),
                )
            ),
            "retry" to Spec.Obj(
                mapOf(
                    "base_delay_ms" to Spec.Num(500, 600_000),
                    "max_delay_ms" to Spec.Num(1_000, 3_600_000),
                    "max_attempts" to Spec.Num(0, 100),
                )
            ),
            "analytics" to Spec.Obj(mapOf("level" to Spec.OneOf(AnalyticsLevel.entries.map { it.key }.toSet()))),
            "units" to Spec.MapOf(Spec.StrList),
            "app_open" to Spec.Obj(
                mapOf(
                    "enabled" to Spec.Bool,
                    "unit" to Spec.Str,
                    "on_cold_start" to Spec.Bool,
                    "cold_start_timeout_ms" to Spec.Num(0, 15_000),
                    "on_resume" to Spec.Bool,
                    "min_background_sec" to Spec.Num(0, DAY_SEC),
                    "cooldown_sec" to Spec.Num(0, DAY_SEC),
                    "skip_after_fullscreen_sec" to Spec.Num(0, DAY_SEC),
                    "excluded_screens" to Spec.StrList,
                )
            ),
            "placements" to Spec.MapOf(placement),
        )
    )
}

/** Outcome of parsing one config layer. [json] is null when the payload is unusable as a whole. */
internal data class ParsedLayer(val json: JSONObject?, val errors: List<String>)

internal object ConfigParser {

    /** Parses and validates [raw]. Whole-payload failure → json = null; bad values are dropped one by one. */
    fun parse(raw: String?): ParsedLayer {
        if (raw.isNullOrBlank()) return ParsedLayer(JSONObject(), emptyList())
        val root = try {
            JSONObject(raw.trim())
        } catch (e: Exception) {
            return ParsedLayer(null, listOf("unparseable JSON: ${e.message}"))
        }
        val errors = mutableListOf<String>()
        val clean = validateObject(root, ConfigSchema.ROOT, "", errors)
        val schema = clean.optLong("schema", SUPPORTED_SCHEMA.toLong())
        if (schema > SUPPORTED_SCHEMA) {
            errors += "schema $schema > supported $SUPPORTED_SCHEMA: applying known keys only"
        }
        return ParsedLayer(clean, errors)
    }

    private fun validateObject(src: JSONObject, spec: Spec.Obj, path: String, errors: MutableList<String>): JSONObject {
        val out = JSONObject()
        for (key in src.keys()) {
            val fieldSpec = spec.fields[key] ?: continue // unknown keys are ignored by design
            val value = validateValue(src.opt(key), fieldSpec, join(path, key), errors)
            if (value != null) out.put(key, value)
        }
        return out
    }

    /** Returns the cleaned value, or null (after recording an error) when it is invalid. */
    private fun validateValue(value: Any?, spec: Spec, path: String, errors: MutableList<String>): Any? {
        fun bad(why: String): Any? {
            errors += "$path: $why (got ${describe(value)})"
            return null
        }
        return when (spec) {
            Spec.Bool -> value as? Boolean ?: bad("expected boolean")
            is Spec.Num -> {
                val n = integral(value) ?: return bad("expected integer")
                if (n < spec.min || n > spec.max) bad("out of range ${spec.min}..${spec.max}") else n
            }
            Spec.Str -> value as? String ?: bad("expected string")
            is Spec.OneOf -> (value as? String)?.takeIf { it in spec.values } ?: bad("expected one of ${spec.values}")
            Spec.NumList -> {
                val arr = value as? JSONArray ?: return bad("expected array of integers")
                val out = JSONArray()
                for (i in 0 until arr.length()) out.put(integral(arr.opt(i)) ?: return bad("expected array of integers"))
                out
            }
            Spec.StrList -> {
                val arr = value as? JSONArray ?: return bad("expected array of strings")
                val out = JSONArray()
                for (i in 0 until arr.length()) {
                    val s = arr.opt(i) as? String
                    if (s.isNullOrBlank()) return bad("expected array of non-empty strings")
                    out.put(s)
                }
                out
            }
            Spec.FreeObject -> value as? JSONObject ?: bad("expected object")
            is Spec.Obj -> {
                val obj = value as? JSONObject ?: return bad("expected object")
                validateObject(obj, spec, path, errors)
            }
            is Spec.MapOf -> {
                val obj = value as? JSONObject ?: return bad("expected object")
                val out = JSONObject()
                for (key in obj.keys()) {
                    validateValue(obj.opt(key), spec.value, join(path, key), errors)?.let { out.put(key, it) }
                }
                out
            }
        }
    }

    private fun integral(value: Any?): Long? = when (value) {
        is Int -> value.toLong()
        is Long -> value
        is Number -> value.toDouble().takeIf { it % 1.0 == 0.0 && !it.isInfinite() }?.toLong()
        else -> null
    }

    private fun describe(value: Any?): String = when (value) {
        null, JSONObject.NULL -> "null"
        is String -> "\"${value.take(40)}\""
        is JSONObject -> "object"
        is JSONArray -> "array"
        else -> value.toString().take(40)
    }

    private fun join(path: String, key: String) = if (path.isEmpty()) key else "$path.$key"
}
