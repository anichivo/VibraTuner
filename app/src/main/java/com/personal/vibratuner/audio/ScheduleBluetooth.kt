package com.personal.vibratuner.audio

data class ScheduleBluetooth(
    val enabled: Boolean = false,
    val deviceName: String = ""
) {
    fun allowsPlayback(connectedNames: Collection<String>): Boolean {
        if (!enabled) return true
        val required = deviceName.trim()
        return required.isNotEmpty() && connectedNames.any { it.trim().equals(required, ignoreCase = true) }
    }
}

data class ScheduleConnection(
    val settings: ScheduleBluetooth,
    val connectedNames: Set<String>
) {
    val allowed: Boolean get() = settings.allowsPlayback(connectedNames)
}
