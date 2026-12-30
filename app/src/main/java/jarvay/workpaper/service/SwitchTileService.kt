package jarvay.workpaper.service

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import dagger.hilt.android.AndroidEntryPoint
import jarvay.workpaper.Workpaper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class SwitchTileService : TileService() {
    @Inject
    lateinit var workpaper: Workpaper

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onStartListening() {
        super.onStartListening()
        scope.launch {
            val running = workpaper.isRunning()
            qsTile.apply {
                state = if (running) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
                updateTile()
            }
        }
    }

    override fun onClick() {
        super.onClick()
        scope.launch {
            val running = workpaper.isRunning()
            qsTile.apply {
                state = if (!running) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
                updateTile()
            }

            if (!running) {
                workpaper.start()
            } else {
                workpaper.stop()
            }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}