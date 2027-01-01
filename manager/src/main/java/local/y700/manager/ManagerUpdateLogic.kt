package local.y700.manager

internal object ManagerUpdateLogic {
    const val FOTOO_COMPONENT = "local.y700.googlevoice/local.y700.sensevoice.FotooDateService"
    private val validServices = Regex("^[A-Za-z0-9_.:/]*$")

    fun installMode(deviceOwner: Boolean, sdkInt: Int, installerMatches: Boolean): String = when {
        deviceOwner -> "device_owner"
        sdkInt >= 31 && installerMatches -> "store_silent"
        else -> "manual"
    }

    fun shouldAutoCommit(deviceOwner: Boolean, sdkInt: Int, installerMatches: Boolean): Boolean =
        deviceOwner || (sdkInt >= 31 && installerMatches)

    fun hasAccessibilityComponent(current: String?, component: String = FOTOO_COMPONENT): Boolean {
        val clean = normalizeServices(current)
        if (clean.isEmpty()) return false
        return clean.split(':').any { it == component }
    }

    /** Returns updated enabled_accessibility_services value if [component] needs to be added,
     *  or null if already present or if [current] contains unexpected characters. */
    fun mergeAccessibilityService(current: String?, component: String = FOTOO_COMPONENT): String? {
        val clean = normalizeServices(current)
        if (!validServices.matches(clean) || !validServices.matches(component)) return null
        val entries = if (clean.isEmpty()) emptyList() else clean.split(':').filter { it.isNotEmpty() }
        if (component in entries) return null
        return (entries + component).joinToString(":")
    }

    private fun normalizeServices(raw: String?): String =
        raw?.trim().orEmpty().let { if (it.equals("null", ignoreCase = true)) "" else it }
}
