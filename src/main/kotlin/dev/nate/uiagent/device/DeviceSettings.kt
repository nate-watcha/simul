package dev.nate.uiagent.device

data class DeviceSetting(val namespace: String, val key: String, val value: String?) {
    override fun toString() = "$namespace.$key = ${show(value)}"

    companion object {
        val NAMESPACES = setOf("system", "secure", "global")
        val KEY = Regex("[A-Za-z0-9_]+")

        fun show(value: String?): String = when {
            value == null -> "unset"
            value.isEmpty() -> "\"\""
            else -> value
        }
    }
}

data class DevicePins(val locale: String? = null, val settings: List<DeviceSetting> = emptyList(), val network: Boolean? = null) {
    companion object {
        val NONE = DevicePins()
        private val LANGUAGE_TAG_LIST = Regex("[A-Za-z]{2,3}(-[A-Za-z0-9]{1,8})*(,[A-Za-z]{2,3}(-[A-Za-z0-9]{1,8})*)*")

        fun parse(deviceBlock: Any?, where: String): DevicePins {
            if (deviceBlock == null) return NONE
            val device = deviceBlock as? Map<*, *>
                ?: throw IllegalArgumentException("$where: `device:` must be a block with `locale:`, `network:` and/or `settings:`")
            val unknown = device.keys.map { it.toString() } - setOf("locale", "network", "settings")
            require(unknown.isEmpty()) { "$where: unknown key(s) under device: $unknown (only `locale`, `network`, `settings`)" }
            val locale = parseLocale(device["locale"], where)
            val network = parseNetwork(device["network"], where)
            return DevicePins(locale, parseSettings(device["settings"], where), network)
        }

        private fun parseLocale(locale: Any?, where: String): String? {
            if (locale == null) return null
            require(locale is String && LANGUAGE_TAG_LIST.matches(locale)) {
                "$where: device.locale must be a language tag like `ko-KR` (or a list `ko-KR,en-US`), got '$locale'"
            }
            return locale
        }

        private fun parseNetwork(network: Any?, where: String): Boolean? = when (network) {
            null -> null
            "on" -> true
            "off" -> false
            else -> throw IllegalArgumentException("$where: device.network must be `on` or `off`, got '$network'")
        }

        private fun parseSettings(settings: Any?, where: String): List<DeviceSetting> {
            if (settings == null) return emptyList()
            require(settings is Map<*, *>) { "$where: device.settings must be a map of `<namespace>.<key>: value`" }
            val namespaces = DeviceSetting.NAMESPACES.joinToString("|")
            return settings.entries.map { (k, v) ->
                val name = k.toString()
                val dot = name.indexOf('.')
                require(dot > 0 && dot < name.length - 1) {
                    "$where: device setting '$name' must be `<namespace>.<key>` (namespace $namespaces)"
                }
                val namespace = name.substring(0, dot)
                val key = name.substring(dot + 1)
                require(namespace in DeviceSetting.NAMESPACES) { "$where: device setting '$name': namespace must be $namespaces" }
                require(DeviceSetting.KEY.matches(key)) { "$where: device setting '$name': key must be [A-Za-z0-9_]+" }
                require(v is String) { "$where: device setting '$name' must be a scalar" }
                val asksToUnset = v == "null" || v == "~"
                DeviceSetting(namespace, key, if (asksToUnset) null else v)
            }
        }
    }
}

data class SettingChange(val setting: DeviceSetting, val was: String?)

object DeviceSettings {
    const val NOT_DEDICATED = "a physical device is left as it is unless it is marked for simul (adb shell settings put global ${AdbOps.DEDICATED_KEY} 1)"

    fun apply(
        ops: DeviceOps,
        wanted: List<DeviceSetting>,
        log: (String) -> Unit,
        sink: MutableList<SettingChange>,
    ) {
        if (wanted.isEmpty()) return
        if (!ops.isDedicatedToSimul()) {
            log("warning: ${wanted.size} device setting(s) ignored — $NOT_DEDICATED")
            return
        }
        for (setting in wanted) {
            val current = ops.settingGet(setting.namespace, setting.key)
            if (current == setting.value) continue
            write(ops, setting, setting.value)
            sink += SettingChange(setting, current)
            log("$setting (was ${DeviceSetting.show(current)})")
        }
    }

    fun restore(ops: DeviceOps, changes: List<SettingChange>, log: (String) -> Unit) {
        for ((setting, was) in changes.asReversed()) {
            val name = "${setting.namespace}.${setting.key}"
            try {
                write(ops, setting, was)
                log("$name restored to ${DeviceSetting.show(was)}")
            } catch (e: Exception) {
                log("warning: could not restore $name to ${DeviceSetting.show(was)}: ${e.message?.lineSequence()?.firstOrNull()}")
            }
        }
    }

    private fun write(ops: DeviceOps, setting: DeviceSetting, value: String?) {
        if (value == null) ops.settingDelete(setting.namespace, setting.key) else ops.settingPut(setting.namespace, setting.key, value)
    }
}
