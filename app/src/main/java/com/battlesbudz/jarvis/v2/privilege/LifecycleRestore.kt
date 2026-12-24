package com.battlesbudz.jarvis.v2.privilege

/** Decision 3: choose whether consent allows enabling or rebinding accessibility. */
internal enum class AccessibilityRepairPlan { NONE, ENABLE, REBIND }

/** Decision 3: repair only when consented, enabling a missing entry or rebinding an unbound one. */
internal fun accessibilityRepairPlan(
    inEnabledList: Boolean,
    bound: Boolean,
    consentGranted: Boolean,
): AccessibilityRepairPlan = when {
    !consentGranted -> AccessibilityRepairPlan.NONE
    !inEnabledList -> AccessibilityRepairPlan.ENABLE
    !bound -> AccessibilityRepairPlan.REBIND
    else -> AccessibilityRepairPlan.NONE
}

private fun normalizedComponent(value: String): String {
    val slash = value.indexOf('/')
    if (slash < 0) return value
    val packageName = value.substring(0, slash)
    val className = value.substring(slash + 1)
    return if (className.startsWith('.')) "$packageName/$packageName$className" else value
}

private fun componentEntries(enabledList: String?): List<String> =
    enabledList.orEmpty().split(':').map(String::trim).filter(String::isNotEmpty).distinctBy(::normalizedComponent)

/** Decision 3: detect either Android spelling of the requested accessibility service. */
internal fun listContainsComponent(enabledList: String?, component: String): Boolean =
    componentEntries(enabledList).any { normalizedComponent(it) == normalizedComponent(component) }

/** Decision 3: remove both short and expanded spellings while preserving other services. */
internal fun withoutComponent(enabledList: String?, component: String): String =
    componentEntries(enabledList).filter { normalizedComponent(it) != normalizedComponent(component) }.joinToString(":")

/** Decision 3: retain an existing spelling once, or append the requested service. */
internal fun withComponent(enabledList: String?, component: String): String {
    val entries = componentEntries(enabledList)
    return if (entries.any { normalizedComponent(it) == normalizedComponent(component) }) entries.joinToString(":")
    else (entries + component).joinToString(":")
}

/** Decision 4: report whether wireless debugging can be restored without changing consent or permission. */
internal enum class WirelessDebuggingAction {
    ALREADY_ON, TURN_ON, BLOCKED_NO_CONSENT, BLOCKED_NO_PERMISSION
}

/** Decision 4: enable wireless debugging only with consent and the permission granted by the helper. */
internal fun wirelessDebuggingAction(
    consentGranted: Boolean,
    writeSecureSettingsHeld: Boolean,
    adbWifiEnabled: Int,
): WirelessDebuggingAction = when {
    adbWifiEnabled == 1 -> WirelessDebuggingAction.ALREADY_ON
    !consentGranted -> WirelessDebuggingAction.BLOCKED_NO_CONSENT
    !writeSecureSettingsHeld -> WirelessDebuggingAction.BLOCKED_NO_PERMISSION
    else -> WirelessDebuggingAction.TURN_ON
}

/** Decision 5: a resident helper relaunches Faraday only while its restore wish remains set and installed. */
internal fun shouldRelaunchApp(restoreWish: Boolean, appStillInstalled: Boolean): Boolean =
    restoreWish && appStillInstalled
