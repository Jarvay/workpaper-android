package jarvay.workpaper.glance

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class ClickHelper(
    private val interval: Int = 200,
    private val onDouble: () -> Unit,
    private val onSingle: () -> Unit
) {
    private var lastTime: Long = 0
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    fun click() {
        if (System.currentTimeMillis() - lastTime <= interval) {
            lastTime = 0
            onDouble()
        } else {
            lastTime = System.currentTimeMillis()
            scope.launch {
                delay(interval.toLong())
                if (lastTime != 0L) {
                    onSingle()
                    lastTime = 0
                }
            }
        }
    }

    fun cancel() {
        scope.cancel()
    }
}