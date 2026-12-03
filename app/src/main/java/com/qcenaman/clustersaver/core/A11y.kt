package com.qcenaman.clustersaver.core

/**
 * Accessibility: what Kill all and the freezer must never touch, and how a service that dropped is put back.
 * XGesture's bottom gestures run as an accessibility service: stopping Android's own accessibility parts, or
 * the app behind a switched-on service, knocks the gestures out even when XGesture itself is left alone.
 */
object A11y {
    /** Android's accessibility parts (Google and Samsung builds). Never stopped, never frozen. */
    val SYSTEM = setOf(
        "com.google.android.marvin.talkback",
        "com.android.systemui.accessibility.accessibilitymenu",
        "com.google.android.accessibility.switchaccess",
        "com.android.talkback",
        "com.samsung.accessibility",
        "com.samsung.android.accessibility.talkback",
    )

    const val SETTING = "enabled_accessibility_services"
    const val READ_SCRIPT = "settings get secure $SETTING"

    private val COMPONENT = Regex("^[A-Za-z0-9_.]+/[A-Za-z0-9_.$]+$")

    /** "a/.B:c/d.E" -> its components; "null" or blank -> none. */
    fun parseEnabled(text: String): List<String> {
        val t = text.trim()
        if (t.isEmpty() || t == "null") return emptyList()
        return t.split(':').map { it.trim() }.filter { COMPONENT.matches(it) }.distinct()
    }

    /** The apps behind [components]: never stopped or frozen while their service is switched on. */
    fun packages(components: List<String>): Set<String> = components.map { it.substringBefore('/') }.toSet()

    /** Prints "<package> <pid>" for each of [pkgs], or "<package> GONE" when it has no process. */
    fun pidScript(pkgs: Collection<String>): String =
        pkgs.filter { FreezePlan.isValidPackage(it) }.sorted().joinToString("\n") {
            "P=\$(pidof $it | cut -d' ' -f1); echo \"$it \${P:-GONE}\""
        }

    fun parsePids(output: String): Map<String, String> = output.lineSequence()
        .map { it.trim().split(' ') }
        .filter { it.size == 2 && FreezePlan.isValidPackage(it[0]) }
        .associate { it[0] to it[1] }

    /**
     * Which of the [wanted] services need putting back: switched off since, or their app has no process, or its
     * process restarted (a restarted app can come back without its service bound, which is how the gestures
     * died on the Red Magic). [before] and [now] are package -> pid from [parsePids].
     */
    fun needsRestore(wanted: List<String>, enabledNow: List<String>, before: Map<String, String>, now: Map<String, String>): Boolean =
        wanted.any { c ->
            val p = c.substringBefore('/')
            c !in enabledNow || now[p] == null || now[p] == "GONE" || (before[p] != null && before[p] != now[p])
        }

    /** Switches the list off and back on with every [wanted] service, so Android binds each of them again. */
    /** Only services whose app has a process can be watched; one living in a separate process name would loop. */
    fun running(wanted: List<String>, pids: Map<String, String>): List<String> =
        wanted.filter { c -> pids[c.substringBefore('/')].let { it != null && it != "GONE" } }

    fun restoreScript(wanted: List<String>, enabledNow: List<String>): String {
        val list = (enabledNow + wanted).filter { COMPONENT.matches(it) }.distinct().joinToString(":")
        return "settings put secure $SETTING ''\nsleep 1\nsettings put secure $SETTING '$list'\n" +
            "settings put secure accessibility_enabled 1\necho A11Y_RESTORED\n"
    }
}
