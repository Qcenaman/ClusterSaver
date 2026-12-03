package com.qcenaman.clustersaver.core

/** Decides which apps get frozen while the cluster runs. Only user-installed apps are ever candidates. */
object FreezePlan {
    val ALWAYS_KEEP = setOf(
        "com.qcenaman.clustersaver",
        "moe.shizuku.privileged.api",
        "com.catchingnow.icebox",
        "com.anthropic.claude",
        "com.qcenaman.mobiletokensaver",
        "com.tailscale.ipn",
    ) + KillPlan.NEVER_STOP + A11y.SYSTEM
    val DEFAULT_KEEP = listOf("com.whatsapp", "com.whatsapp.w4b")

    private val PKG = Regex("^[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+$")

    fun isValidPackage(p: String): Boolean = PKG.matches(p)

    fun parsePackageList(output: String): List<String> =
        output.lineSequence()
            .map { it.trim() }
            .filter { it.startsWith("package:") }
            .map { it.removePrefix("package:").trim() }
            .filter { isValidPackage(it) }
            .distinct()
            .toList()

    fun parseKeep(text: String): Set<String> =
        text.split(',', '\n', ' ', ';').map { it.trim() }.filter { isValidPackage(it) }.toSet()

    fun candidates(installed: List<String>, keep: Set<String>): List<String> =
        installed.filter { it !in ALWAYS_KEEP && it !in keep && isValidPackage(it) }.sorted()

    /**
     * Some phones (Red Magic) freeze background apps while the screen is off, foreground service or not,
     * which would stop this app in the middle of a run. This keeps the given apps unfrozen
     * for as long as their process lives. Older Android has no such command and just prints an error.
     * Red Magic (ZTE) also blocks apps from being started in the background unless they are on its
     * auto-launch list, so Start cluster from another device couldn't wake this app; other phones have no
     * AutoLaunch service and just print an error.
     */
    fun keepRunningScript(packages: List<String>): String =
        packages.filter { isValidPackage(it) }
            .joinToString("\n") {
                "am unfreeze --sticky $it > /dev/null 2>&1\ndumpsys AutoLaunch -a $it > /dev/null 2>&1"
            }

    fun freezeScript(packages: List<String>, userId: Int): String =
        packages.filter { isValidPackage(it) && it !in ALWAYS_KEEP }
            .joinToString("\n") { "am force-stop $it; pm suspend --user $userId $it > /dev/null 2>&1" } +
            "\nam kill-all\necho FROZEN"

    /** Shell (Shizuku) commands that take apps off battery limits: the same as Unrestricted in Settings. */
    fun unrestrictScript(packages: List<String>): String =
        packages.filter { isValidPackage(it) }.joinToString("\n") {
            "cmd deviceidle whitelist +$it > /dev/null 2>&1; cmd appops set $it RUN_ANY_IN_BACKGROUND allow > /dev/null 2>&1"
        } + "\necho UNRESTRICTED"

    fun restoreScript(packages: List<String>, userId: Int): String =
        packages.filter { isValidPackage(it) }
            .joinToString("\n") { "pm unsuspend --user $userId $it > /dev/null 2>&1" } +
            "\necho RESTORED"
}
