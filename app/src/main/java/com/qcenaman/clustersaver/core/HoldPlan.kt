package com.qcenaman.clustersaver.core

/**
 * Kill all's second step. An app that keeps coming back after being stopped is frozen for the run instead
 * (disabled, the way IceBox freezes): it can't start again, so there is no stop / restart loop eating CPU
 * and heating the phone. Restore, or the next start of ClusterSaver after a crash, switches them back on.
 */
object HoldPlan {
    /** Stopped this many times and back again: frozen from then on. */
    const val FREEZE_AFTER = 2

    /**
     * Never frozen, even when they keep coming back: the phone, its screen and keyboard, and what other apps
     * can't work without. These are only left alone once they keep coming back.
     */
    private val NEVER = setOf(
        "android", "com.android.systemui", "com.android.phone", "com.android.settings", "com.android.shell",
        "com.android.server.telecom", "com.android.bluetooth", "com.android.networkstack",
        "com.google.android.networkstack", "com.android.permissioncontroller",
        "com.google.android.permissioncontroller", "com.android.packageinstaller",
        "com.google.android.packageinstaller", "com.android.se", "com.android.nfc", "com.android.externalstorage",
        "com.android.mtp", "com.android.webview", "com.google.android.webview", "com.google.android.trichromelibrary",
        "com.google.android.gms", "com.google.android.gsf", "com.google.android.ext.services",
        "com.google.android.ext.shared", "com.android.launcher3", "com.sec.android.app.launcher",
        "com.samsung.android.honeyboard", "com.google.android.inputmethod.latin", "com.touchtype.swiftkey",
        "com.android.inputmethod.latin", "com.catchingnow.icebox", "com.samsung.android.lool",
        "com.sec.android.app.SecSetupWizard", "com.google.android.setupwizard",
    )
    private val NEVER_PREFIX = listOf(
        "com.android.providers.", "com.samsung.android.providers.", "com.android.ims", "com.sec.ims",
        "com.qualcomm.", "com.qti.", "vendor.", "com.android.inputmethod", "com.zte.mifavor.launcher",
    )

    fun canFreeze(pkg: String): Boolean =
        FreezePlan.isValidPackage(pkg) && pkg !in NEVER && NEVER_PREFIX.none { pkg.startsWith(it) } &&
            pkg !in KillPlan.REMOTE_ACCESS && pkg !in KillPlan.ASSISTANT && pkg !in KillPlan.USER_KEEP &&
            pkg !in KillPlan.CLUSTER && pkg !in A11y.SYSTEM

    /** Freezes [pkgs] for the user; prints FROZE <pkg> for each one Android accepted. */
    fun freezeScript(pkgs: Collection<String>, userId: Int): String =
        pkgs.filter { canFreeze(it) }.sorted().joinToString("\n") {
            "pm disable-user --user $userId $it 2>&1 | grep -q disabled && echo FROZE $it"
        }

    fun parseFrozen(output: String): Set<String> = output.lineSequence()
        .map { it.trim() }
        .filter { it.startsWith("FROZE ") }
        .map { it.removePrefix("FROZE ") }
        .filter { FreezePlan.isValidPackage(it) }
        .toSet()

    fun unfreezeScript(pkgs: Collection<String>, userId: Int): String =
        pkgs.filter { FreezePlan.isValidPackage(it) }.sorted()
            .joinToString("\n") { "pm enable --user $userId $it > /dev/null 2>&1" } + "\necho UNFROZEN"

    /** The app on screen, so Kill all and the freezer never take it away from whoever is using it. */
    const val FOREGROUND_SCRIPT = "dumpsys activity activities | grep -m 4 -E 'topResumedActivity|mResumedActivity|ResumedActivity:'"
    private val ACTIVITY = Regex("u\\d+ ([A-Za-z0-9_.]+)/")

    fun parseForeground(output: String): String? =
        ACTIVITY.find(output)?.groupValues?.get(1)?.takeIf { FreezePlan.isValidPackage(it) }
}
