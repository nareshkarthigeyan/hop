package social.hop.jam

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import social.hop.AppContainer
import social.hop.ui.jam.JamPlayer

/**
 * The Jam's player on the computer: made when I join a Jam, gone when I leave. It plays on
 * while Hop runs (the window closed to the tray included), like a music app; it holds back
 * only when the player itself stops (the sound taken), until Play.
 */
actual object JamPlayback {
    private val main = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var container: AppContainer? = null

    private val _player = MutableStateFlow<JamPlayer?>(null)
    actual val player: StateFlow<JamPlayer?> = _player.asStateFlow()

    private val _held = MutableStateFlow(false)
    actual val held: StateFlow<Boolean> = _held.asStateFlow()
    actual val heldHere: Boolean get() = _held.value

    fun start(container: AppContainer) {
        if (this.container != null) return
        this.container = container
        val jam = container.jam
        main.launch {
            jam.jam.map { it?.room }.distinctUntilChanged().collect { room -> if (room == null) end() else if (_player.value == null) create() }
        }
        main.launch { jam.jam.collect { sync() } }
        main.launch {
            while (true) {
                delay(500)
                sync()
            }
        }
    }

    actual fun playHere() {
        _player.value?.playHere()
        _held.value = false
        sync()
    }

    actual fun sync() {
        val p = _player.value ?: return
        val c = container ?: return
        p.sync(c.jam.jam.value, System.currentTimeMillis(), c.jam::command) { c.toast(it) }
    }

    private fun create() {
        val p = JamPlayer()
        p.state.onReport = { before ->
            p.observe(before, container?.jam?.jam?.value?.playing == true)
            _held.value = p.heldByPlayer
        }
        _player.value = p
        p.start()
    }

    private fun end() {
        _player.value?.destroy()
        _player.value = null
        _held.value = false
    }
}

actual val jamPipActive: StateFlow<Boolean> = MutableStateFlow(false)
