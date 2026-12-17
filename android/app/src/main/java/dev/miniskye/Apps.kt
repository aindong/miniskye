package dev.miniskye

import android.content.Context
import android.content.Intent

private fun launcher() = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)

fun Context.installedApps() =
    packageManager.queryIntentActivities(launcher(), 0).associateBy { it.loadLabel(packageManager).toString() }

/** Returns null if it worked, or a note for the model. */
fun Context.openInstalled(name: String): String? {
    val apps = installedApps()
    val match = apps.entries.firstOrNull { it.key.equals(name, true) }
        ?: apps.entries.firstOrNull { it.key.contains(name, true) || name.contains(it.key, true) }
        ?: return "no app called $name. Installed: ${apps.keys.sorted().joinToString(", ")}"
    val info = match.value.activityInfo
    startActivity(launcher().setClassName(info.packageName, info.name)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED))
    return null
}
