package dev.nate.uiagent.cli

data class StepSpec(val command: String, val criterion: String?) {
    companion object {
        const val SEPARATOR = " :: "

        fun parse(text: String): StepSpec {
            val separatorAt = text.indexOf(SEPARATOR)
            if (separatorAt < 0) return StepSpec(text.trim(), null)
            return StepSpec(
                command = text.take(separatorAt).trim(),
                criterion = text.substring(separatorAt + SEPARATOR.length).trim().ifEmpty { null },
            )
        }
    }
}
