package com.happy.xiangqi.vision

import android.content.Context
import org.json.JSONObject

/** Reads the piece templates out of the APK's assets. */
class AndroidTemplateSource(private val context: Context) : TemplateSource {

    override fun manifest(): Map<String, List<String>> {
        val json = JSONObject(
            context.assets.open(MANIFEST).bufferedReader().use { it.readText() }
        )
        val codes = json.getJSONObject("codes")
        val out = LinkedHashMap<String, List<String>>()
        val keys = codes.keys()
        while (keys.hasNext()) {
            val code = keys.next()
            val names = codes.getJSONArray(code)
            out[code] = (0 until names.length()).map { names.getString(it) }
        }
        return out
    }

    override fun read(name: String): ByteArray =
        context.assets.open("$DIR/$name.png").use { it.readBytes() }

    companion object {
        const val DIR = "templates"
        const val MANIFEST = "$DIR/templates.json"
    }
}
