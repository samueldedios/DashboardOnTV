// SPDX-License-Identifier: GPL-3.0-only
package com.samueldedios.dashboardontv

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.media.tv.TvContract
import android.media.tv.TvInputInfo
import android.media.tv.TvInputManager
import android.os.Build

class AppEntry(val label: String, val image: Drawable, val isBanner: Boolean, val launch: Intent) {
    val id get() = "app:" + launch.component!!.flattenToString()
}
class InputEntry(val label: String, val open: Intent)

object Device {
    /** Apps de TV primero; luego las que solo tienen ícono normal, frecuentes en TV box. */
    fun apps(context: Context): List<AppEntry> {
        val pm = context.packageManager
        return listOf(Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER)
            .flatMap { pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(it), 0) }
            .filter { it.activityInfo.packageName != context.packageName }
            .distinctBy { it.activityInfo.packageName }
            .map {
                val info = it.activityInfo
                val banner = info.loadBanner(pm)
                val launch = Intent(Intent.ACTION_MAIN)
                    .setClassName(info.packageName, info.name)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
                AppEntry(it.loadLabel(pm).toString(), banner ?: it.loadIcon(pm), banner != null, launch)
            }
            .sortedBy { it.label.lowercase() }
    }

    /** Entradas físicas que el fabricante expone. En un TV box la lista normalmente está vacía. */
    fun inputs(context: Context): List<InputEntry> = runCatching {
        val manager = context.getSystemService(Context.TV_INPUT_SERVICE) as? TvInputManager ?: return emptyList()
        // La antena la muestra la app de TV del equipo; no es una entrada que se pueda abrir directamente.
        val antenna = Intent(Intent.ACTION_VIEW, TvContract.Channels.CONTENT_URI)
            .takeIf { manager.tvInputList.any { i -> i.type == TvInputInfo.TYPE_TUNER } && it.resolveActivity(context.packageManager) != null }
        listOfNotNull(antenna?.let { InputEntry("TV", it) }) + manager.tvInputList
            .filter { it.isPassthroughInput && !(Build.VERSION.SDK_INT >= 24 && it.isHidden(context)) }
            .map {
                val custom = if (Build.VERSION.SDK_INT >= 24) it.loadCustomLabel(context)?.toString() else null
                val label = custom?.takeIf(String::isNotBlank) ?: it.loadLabel(context)?.toString() ?: it.id
                InputEntry(label, Intent(Intent.ACTION_VIEW, TvContract.buildChannelUriForPassthroughInput(it.id)))
            }
    }.getOrDefault(emptyList())

    /** Paquete que responde hoy al botón Inicio. */
    fun homePackage(context: Context): String? = context.packageManager.resolveActivity(
        Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY
    )?.activityInfo?.packageName
}
