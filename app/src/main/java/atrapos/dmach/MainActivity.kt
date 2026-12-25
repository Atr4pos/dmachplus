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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.window.DialogProperties
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import atrapos.dmach.core.CoreDialog
import atrapos.dmach.db.PresetRecovery
import atrapos.dmach.machine.MachineScreen
import atrapos.dmach.machine.state.ViewState
import atrapos.dmach.machine.ui.LocalSequencerPalette
import atrapos.dmach.machine.ui.palette
import atrapos.dmach.patch.PatchScreen
import atrapos.dmach.playback.PlaybackController
import atrapos.dmach.settings.ThemeChoice
import atrapos.dmach.theme.AppTheme
import atrapos.dmach.util.FollowTrace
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
        if (BuildConfig.DEBUG && (command == "dmach-follow-begin" || command == "dmach-follow-work")) {
            FollowTrace.begin(window, writer, measureWork = command == "dmach-follow-work")
        } else if (BuildConfig.DEBUG && command == "dmach-follow-end") {
            FollowTrace.stop(window, writer)
        } else if (StartupDiagnostics.enabled && command == "dmach-play-profile-arm") {
            if (StartupDiagnostics.playMarks >= 2) {
                writer.println("Both Play windows used. Restart the Debug process.")
            } else {
                writer.print(playbackController.audioTiming(-2))
            }
        } else if (StartupDiagnostics.enabled && command == "dmach-play-profile") {
            writer.print(playbackController.audioTiming(-3))
        } else if (BuildConfig.DEBUG && args != null && args.firstOrNull() == "dmach-audio-timing") {
            // Some Android versions time out while formatting a whole multi-stream dump.
            if (args.size == 1) {
                writer.print(playbackController.audioTiming())
            } else {
                val phase = args.getOrNull(1)?.toIntOrNull() ?: return
                val page = args.getOrNull(2)?.toIntOrNull() ?: return
                if (phase >= 0 && page >= 0) writer.print(playbackController.audioTiming(phase, page))
            }
        } else if (BuildConfig.DEBUG && (command == "dmach-begin" || command == "dmach-end")) {
            dumpBenchmark(
                writer,
                command == "dmach-begin",
                benchmarkState?.invoke(),
                playbackController::callbackBenchmark
            )
        } else {
            super.dump(prefix, fd, writer, args)
        }
    }

    override fun onDestroy() {
        if (BuildConfig.DEBUG) FollowTrace.stop(window)
        super.onDestroy()
    }

    @Inject
    lateinit var playbackController: PlaybackController

    @Inject
    lateinit var presetRecovery: PresetRecovery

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
                                MachineScreen(navigateToPatch = { bank, theme, lightMode ->
                                    navController.navigate(Destination.Patch(bank, theme.name, lightMode))
                                })
                            }
                            composable<Destination.Patch> { entry ->
                                val route = entry.toRoute<Destination.Patch>()
                                val palette = ThemeChoice.fromName(route.theme, route.lightMode)
                                    .palette(route.lightMode)
                                CompositionLocalProvider(LocalSequencerPalette provides palette) {
                                    MaterialTheme(colorScheme = palette.focusColors) {
                                        Surface(Modifier.fillMaxSize()) {
                                            PatchScreen(navigateUp = navController::navigateUp)
                                        }
                                    }
                                }
                            }
                        }
                        StartupPresetChooser(presetRecovery)
                    }
                }
            }
        }
        StartupDiagnostics.event("activity.onCreate.end")
    }
}

@Composable
private fun StartupPresetChooser(recovery: PresetRecovery) {
    val pending by recovery.request.collectAsStateWithLifecycle()
    val request = pending ?: return
    CoreDialog(
        onDismiss = {},
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false)
    ) {
        LazyColumn {
            item {
                Text(stringResource(R.string.choose_startup_preset), style = MaterialTheme.typography.titleMedium)
            }
            items(request.presets) { preset ->
                TextButton(
                    onClick = { request.selection.complete(preset) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("${preset.bank} / ${preset.title}")
                }
            }
        }
    }
}
