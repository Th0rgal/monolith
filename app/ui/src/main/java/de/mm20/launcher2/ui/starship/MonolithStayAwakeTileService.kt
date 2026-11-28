package de.mm20.launcher2.ui.starship

import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/**
 * Quick Settings Tile ("Stay Awake" / Theine equivalent for Razr).
 * Tap to toggle keeping the screen awake indefinitely without locking.
 */
class MonolithStayAwakeTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        syncTileUi()
    }

    override fun onClick() {
        super.onClick()
        toggle(applicationContext)
        syncTileUi()
    }

    private fun syncTileUi() {
        val tile = qsTile ?: return
        val active = isAwake
        tile.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = "Stay Awake"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = if (active) "Screen on" else "Off"
        }
        tile.updateTile()
    }

    companion object {
        @Volatile
        private var wakeLock: PowerManager.WakeLock? = null

        val isAwake: Boolean
            get() = wakeLock?.isHeld == true

        @Suppress("DEPRECATION")
        fun toggle(context: Context): Boolean {
            return if (isAwake) {
                release()
                false
            } else {
                acquire(context)
                true
            }
        }

        @Suppress("DEPRECATION")
        fun acquire(context: Context) {
            if (wakeLock?.isHeld == true) return
            val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            val wl = pm.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ON_AFTER_RELEASE,
                "monolith:stay_awake_tile",
            )
            wl.setReferenceCounted(false)
            wl.acquire()
            wakeLock = wl
        }

        fun release() {
            try {
                if (wakeLock?.isHeld == true) wakeLock?.release()
            } catch (_: Throwable) {
            }
            wakeLock = null
        }
    }
}
