package com.roviora.adkit.config

import com.roviora.adkit.ConfigSource
import org.json.JSONArray
import org.json.JSONObject

/** Deep-merges validated layers and remembers which layer set each leaf. */
internal object ConfigMerger {

    data class Layer(val source: ConfigSource, val json: JSONObject)

    data class Result(val merged: JSONObject, val sources: Map<String, ConfigSource>)

    /** [layers] lowest priority first. Objects merge key by key; anything else (incl. arrays) replaces. */
    fun merge(layers: List<Layer>): Result {
        val merged = JSONObject()
        val sources = HashMap<String, ConfigSource>()
        for (layer in layers) mergeInto(merged, layer.json, "", layer.source, sources)
        return Result(merged, sources)
    }

    private fun mergeInto(target: JSONObject, src: JSONObject, path: String, source: ConfigSource, sources: MutableMap<String, ConfigSource>) {
        for (key in src.keys()) {
            val p = if (path.isEmpty()) key else "$path.$key"
            val value = src.opt(key)
            val existing = target.opt(key)
            if (value is JSONObject) {
                val child = existing as? JSONObject ?: JSONObject().also { target.put(key, it) }
                if (value.length() == 0) sources.putIfAbsent(p, source)
                mergeInto(child, value, p, source, sources)
            } else {
                target.put(key, copy(value))
                sources.keys.removeAll { it.startsWith("$p.") }
                sources[p] = source
            }
        }
    }

    private fun copy(value: Any?): Any? = when (value) {
        is JSONArray -> JSONArray(value.toString())
        else -> value
    }

    /** Flattens [json] into dotted leaf paths (arrays are leaves). */
    fun flatten(json: JSONObject, path: String = "", out: MutableMap<String, String> = LinkedHashMap()): Map<String, String> {
        for (key in json.keys()) {
            val p = if (path.isEmpty()) key else "$path.$key"
            when (val v = json.opt(key)) {
                is JSONObject -> if (v.length() == 0) out[p] = "{}" else flatten(v, p, out)
                else -> out[p] = v.toString()
            }
        }
        return out
    }

    /** Source of [path], or of the nearest ancestor that a layer set as a whole; library default otherwise. */
    fun sourceOf(path: String, sources: Map<String, ConfigSource>): ConfigSource {
        var p = path
        while (true) {
            sources[p]?.let { return it }
            val dot = p.lastIndexOf('.')
            if (dot < 0) return ConfigSource.LIBRARY_DEFAULT
            p = p.substring(0, dot)
        }
    }
}
