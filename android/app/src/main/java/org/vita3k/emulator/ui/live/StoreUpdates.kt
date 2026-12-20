package org.vita3k.emulator.ui.live

import org.vita3k.emulator.NativeLib
import org.vita3k.emulator.data.AppInfo
import java.io.File

/** How many installed games have a newer update in the store list (titles_psvupdates.tsv of PKGj). */
object StoreUpdates {
    private fun version(v: String): Double? = v.trim().toDoubleOrNull()

    /** Null when the list is not there (extension not installed). */
    fun count(apps: List<AppInfo>): Int? {
        val list = File(NativeLib.getCurrentEmulatorPath(), "ux0/pkgj/titles_psvupdates.tsv")
        if (!list.isFile) return null
        val installed = apps.filter { it.appVer.isNotBlank() }.associate { it.titleId to version(it.appVer) }
        val newest = HashMap<String, Double>()
        runCatching {
            list.bufferedReader().useLines { lines ->
                lines.drop(1).forEach { line ->
                    val p = line.split('\t')
                    if (p.size < 4) return@forEach
                    val id = p[0]
                    if (!installed.containsKey(id)) return@forEach
                    val v = version(p[3]) ?: return@forEach
                    if (v > (newest[id] ?: 0.0)) newest[id] = v
                }
            }
        }
        return newest.count { (id, v) -> (installed[id] ?: v) + 0.0001 < v }
    }
}
