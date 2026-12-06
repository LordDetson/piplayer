package io.github.lorddetson.piplayer

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import io.github.lorddetson.piplayer.ui.Places

internal object LauncherShortcuts {

    const val EXTRA_IDENTIFY_FILE = "io.github.lorddetson.piplayer.extra.IDENTIFY_FILE"

    /** Publishes the shortcuts after the first launch and updates their labels after an app language change. */
    fun publish(context: Context) {
        val manager = context.getSystemService(ShortcutManager::class.java) ?: return
        val existing = manager.dynamicShortcuts.associateBy { it.id }
        val shortcuts = listOf(
            shortcut(
                context, Places.NOW_PLAYING, R.string.player_now_playing, R.drawable.ic_player_play,
                target(context, Intent.ACTION_MAIN)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    .putExtra(Places.EXTRA_PLACE, Places.NOW_PLAYING),
            ),
            shortcut(
                context, "identify_file", R.string.shortcut_identify_file, R.drawable.ic_identify,
                Intent.makeMainActivity(ComponentName(context, MainActivity::class.java))
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    .putExtra(EXTRA_IDENTIFY_FILE, true),
            ),
        ).filter { shortcut ->
            val previous = existing[shortcut.id]
            previous?.shortLabel?.toString() != shortcut.shortLabel.toString() ||
                previous?.intent?.filterEquals(shortcut.intent) != true ||
                previous?.intent?.flags != shortcut.intent?.flags
        }
        if (shortcuts.isNotEmpty()) manager.addDynamicShortcuts(shortcuts)
    }

    private fun target(context: Context, action: String): Intent =
        Intent(context, MainActivity::class.java).setAction(action)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)

    private fun shortcut(context: Context, id: String, label: Int, icon: Int, intent: Intent): ShortcutInfo =
        ShortcutInfo.Builder(context, id)
            .setShortLabel(context.getString(label))
            .setIcon(Icon.createWithResource(context, icon))
            .setIntent(intent)
            .build()
}
