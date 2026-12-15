package dev.nate.uiagent

fun secs(ms: Long): String = "%.1fs".format(ms / 1000.0)

fun humanDuration(ms: Long): String {
    val seconds = ms / 1000
    return when {
        seconds < 60 -> "${seconds}s"
        seconds < 3600 -> "${seconds / 60}m${"%02d".format(seconds % 60)}s"
        else -> "${seconds / 3600}h${"%02d".format((seconds % 3600) / 60)}m"
    }
}

fun ago(deltaMs: Long): String {
    val minutes = deltaMs / 60_000
    return when {
        minutes < 1 -> "just now"
        minutes < 60 -> "${minutes}m ago"
        minutes < 60 * 24 -> "${minutes / 60}h ago"
        else -> "${minutes / (60 * 24)}d ago"
    }
}
