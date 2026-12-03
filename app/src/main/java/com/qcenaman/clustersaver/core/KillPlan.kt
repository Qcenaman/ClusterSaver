package com.qcenaman.clustersaver.core

/** An installed package and the Linux user its processes run as. */
data class Pkg(val name: String, val uid: Int)

/** What is running right now: process owners and process names. */
data class Running(val uids: Set<Int>, val names: Set<String>)

/**
 * Kill all: force-stops everything that isn't needed to run the shared model, and keeps stopping whatever
 * starts again. Nothing is disabled or suspended, so a reboot or an app crash simply ends it.
 */
object KillPlan {
    /**
     * Kept so the phone can still be reached from outside: MobileTokenSaver and the Tailscale link it is
     * published through. RustDesk is not kept.
     */
    val REMOTE_ACCESS = setOf("com.tailscale.ipn", "com.qcenaman.mobiletokensaver")

    /** Kept so Claude stays open on the device while the cluster runs. */
    val ASSISTANT = setOf("com.anthropic.claude")

    /** Never stopped or frozen on any device: the XGesture (SlideIndex) bottom gestures and the Nova launcher. */
    val USER_KEEP = setOf("com.slideindex.app", "com.teslacoilsw.launcher", "com.teslacoilsw.launcher.prime")

    /** What the cluster itself runs on. */
    val CLUSTER = setOf(
        "com.qcenaman.clustersaver",
        "moe.shizuku.privileged.api",
    )

    /**
     * ChargeHold keeps plugged-in batteries between its limits from a foreground service. Once force-stopped,
     * Android won't let it start again (not even after a reboot) until it is opened by hand, so it is never
     * stopped, frozen, suspended or restricted, whatever "Apps to keep running" says.
     */
    const val CHARGE_HOLD = "com.qcenaman.chargehold"
    val BATTERY_GUARD = setOf(CHARGE_HOLD)

    /** Built in, on every device: never force-stopped, frozen, suspended or restricted by any step. */
    val NEVER_STOP: Set<String> = REMOTE_ACCESS + ASSISTANT + USER_KEEP + CLUSTER + BATTERY_GUARD

    /** System apps above the Safe and Advanced tiers that are stopped anyway: Google Play services and store. */
    val EXTRA = setOf("com.google.android.gms", "com.google.android.gsf", "com.android.vending")

    private val LINE = Regex("^package:(\\S+)\\s+uid:(\\d+)")

    /** Resource overlays have no process; stopping them frees nothing. */
    fun isOverlay(p: String): Boolean =
        p.contains(".overlay.") || p.endsWith(".overlay") || p.contains("auto_generated") || p.endsWith(".rro")

    fun parseKillable(text: String): Set<String> =
        text.lineSequence().map { it.trim() }.filter { FreezePlan.isValidPackage(it) }.toSet()

    fun listScript(userId: Int): String =
        "echo USER; pm list packages -U -3 --user $userId; echo SYSTEM; pm list packages -U -s -e --user $userId"

    private fun parsePkgs(text: String): List<Pkg> = text.lineSequence().mapNotNull { line ->
        val m = LINE.find(line.trim()) ?: return@mapNotNull null
        val name = m.groupValues[1]
        if (FreezePlan.isValidPackage(name)) Pkg(name, m.groupValues[2].toInt()) else null
    }.distinctBy { it.name }.toList()

    /** User apps and enabled system apps from [listScript]'s output. */
    fun parseLists(output: String): Pair<List<Pkg>, List<Pkg>> =
        parsePkgs(output.substringAfter("USER", "").substringBefore("SYSTEM")) to
            parsePkgs(output.substringAfter("SYSTEM", ""))

    /**
     * Every user app, plus enabled system apps in the Safe and Advanced tiers ([killable]) and [EXTRA].
     * [keep] is what must stay for the phone to be usable (launcher, keyboard, apps with an accessibility
     * service switched on). Android's own accessibility parts ([A11y.SYSTEM]) are never stopped either.
     */
    fun targets(user: List<Pkg>, system: List<Pkg>, killable: Set<String>, keep: Set<String>): List<Pkg> =
        (user + system.filter { (it.name in killable || it.name in EXTRA) && !isOverlay(it.name) })
            .filter {
                it.name !in NEVER_STOP && it.name !in A11y.SYSTEM && it.name !in keep
            }
            .distinctBy { it.name }
            .sortedBy { it.name }

    /** Linux users that more than one package runs as; a process there doesn't say which package it is. */
    fun sharedUids(all: List<Pkg>): Set<Int> =
        all.distinctBy { it.name }.groupBy { it.uid }.filter { it.value.size > 1 }.keys

    const val RUNNING_SCRIPT = "ps -A -o UID,NAME"

    fun parseRunning(output: String): Running {
        val uids = mutableSetOf<Int>()
        val names = mutableSetOf<String>()
        output.lineSequence().forEach { line ->
            val parts = line.trim().split(Regex("\\s+"), 2)
            val uid = parts[0].toIntOrNull() ?: return@forEach
            uids += uid % 100000 // the same app under another Android user (Dual Messenger, Secure Folder)
            if (parts.size == 2) names += parts[1].substringBefore(':')
        }
        return Running(uids, names)
    }

    /**
     * Which targets have a process. A package with its own Linux user is found by that user, whatever its
     * processes are called; packages that share one are found by process name.
     */
    fun alive(targets: List<Pkg>, shared: Set<Int>, now: Running): List<String> =
        targets.filter { if (it.uid in shared) it.name in now.names else it.uid in now.uids }.map { it.name }

    /**
     * Stops [packages] and then clears every cached background process (the "cached processes" list).
     * [NEVER_STOP] is dropped here too, whatever the caller passed. am kill-all only ends cached processes, and
     * a kill (unlike a force-stop) never leaves an app stopped; ChargeHold's foreground service is never cached.
     */
    fun killScript(packages: Collection<String>): String =
        packages.filter { FreezePlan.isValidPackage(it) && it !in NEVER_STOP }.joinToString("\n") { "am force-stop $it" } +
            "\nam kill-all\necho KILLED"
}
