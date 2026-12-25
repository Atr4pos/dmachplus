package atrapos.dmach.machine.ui

import android.os.Looper
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.snapshots.Snapshot
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf

internal fun withComposeActivity(test: ComposeTestFrames.(ComponentActivity) -> Unit) = runBlocking {
    val clock = BroadcastFrameClock()
    val recomposer = Recomposer(coroutineContext + Dispatchers.Unconfined)
    val runner = launch(Dispatchers.Unconfined + clock) { recomposer.runRecomposeAndApplyChanges() }
    try {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { activity ->
            ComposeTestFrames(clock, recomposer).test(activity.get())
        }
    } finally {
        recomposer.cancel()
        runner.cancel()
    }
}

internal class ComposeTestFrames(
    private val clock: BroadcastFrameClock,
    val recomposer: Recomposer
) {
    // Drive the test composition independently of the window's cached Choreographer.
    fun advanceFrame() {
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS)
        clock.sendFrame(SystemClock.uptimeMillis() * 1_000_000L)
    }

    fun awaitComposeFrame(description: String, ready: () -> Boolean) {
        repeat(60) {
            advanceFrame()
            if (ready()) return
        }
        throw AssertionError("Compose did not publish $description within 960 ms of simulated time")
    }
}
