package dev.nate.uiagent

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File

class Trace(private val file: File?) {

    fun event(type: String, build: (MutableMap<String, String>) -> Unit = {}) {
        if (file == null) return
        val fields = linkedMapOf<String, String>()
        build(fields)
        val line = buildJsonObject {
            put("ts", System.currentTimeMillis())
            put("type", type)
            fields.forEach { (key, value) -> put(key, value) }
        }
        file.appendText(line.toString() + "\n")
    }

    companion object {
        val DISABLED = Trace(null)

        fun inDir(dir: File): Trace {
            dir.mkdirs()
            return Trace(File(dir, "uiagent-trace-${System.currentTimeMillis()}.jsonl"))
        }
    }
}
