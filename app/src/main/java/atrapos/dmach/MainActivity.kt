package atrapos.dmach

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import atrapos.dmach.machine.MachineScreen
import atrapos.dmach.machine.state.ViewState
import atrapos.dmach.patch.PatchScreen
import atrapos.dmach.playback.PlaybackController
import atrapos.dmach.theme.AppTheme
import atrapos.dmach.util.StartupDiagnostics
import atrapos.dmach.util.dumpBenchmark
import dagger.hilt.android.AndroidEntryPoint
import java.io.FileDescriptor
import java.io.PrintWriter
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    internal var benchmarkState: (() -> ViewState)? = null

    override fun dump(prefix: String, fd: FileDescriptor?, writer: PrintWriter, args: Array<out String>?) {
        val command = args?.singleOrNull()
        if (BuildConfig.DEBUG && args != null && args.firstOrNull() == "dmach-audio-timing") {
            // Some Android versions time out while formatting a whole multi-stream dump.
            if (args.size == 1) {
                writer.print(playbackController.audioTiming())
            } else {
                val phase = args.getOrNull(1)?.toIntOrNull() ?: return
                val page = args.getOrNull(2)?.toIntOrNull() ?: return
                if (phase >= 0 && page >= 0) writer.print(playbackController.audioTiming(phase, page))
            }
        } else if (BuildConfig.DEBUG && (command == "dmach-begin" || command == "dmach-end")) {
            dumpBenchmark(writer, command == "dmach-begin", benchmarkState?.invoke())
        } else {
            super.dump(prefix, fd, writer, args)
        }
    }

    @Inject
    lateinit var playbackController: PlaybackController

    override fun onCreate(savedInstanceState: Bundle?) {
        StartupDiagnostics.event("activity.onCreate.begin")
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }

        lifecycle.addObserver(playbackController)

        setContent {
            AppTheme {
                Surface {
                    Box(
                        modifier = Modifier.fillMaxSize()
                    ) {
                        val navController = rememberNavController()
                        NavHost(
                            navController = navController,
                            startDestination = Destination.Machine,
                            enterTransition = { fadeIn(animationSpec = tween(200)) },
                            exitTransition = { fadeOut(animationSpec = tween(200)) }
                        ) {
                            composable<Destination.Machine> {
                                MachineScreen(navigateToPatch = { navController.navigate(Destination.Patch(it)) })
                            }
                            composable<Destination.Patch> {
                                PatchScreen(navigateUp = navController::navigateUp)
                            }
                        }
                    }
                }
            }
        }
        StartupDiagnostics.event("activity.onCreate.end")
    }
}
