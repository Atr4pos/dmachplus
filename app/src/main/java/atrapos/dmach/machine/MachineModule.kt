package atrapos.dmach.machine

import atrapos.dmach.db.PatchRepository
import atrapos.dmach.machine.state.MachineProcessor
import atrapos.dmach.playback.AudioFocus
import atrapos.dmach.playback.PlaybackController
import atrapos.dmach.playback.PureData
import atrapos.dmach.playback.WaveExporter
import atrapos.dmach.settings.SettingsRepository
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.components.ViewModelComponent
import dagger.hilt.android.scopes.ViewModelScoped

@Module
@InstallIn(ViewModelComponent::class)
object MachineModule {
    @Provides
    @ViewModelScoped
    fun provideMachineProcesssor(
        playbackController: PlaybackController,
        pureData: PureData,
        waveExporter: WaveExporter,
        audioFocus: AudioFocus,
        patchRepository: PatchRepository,
        settingsRepository: SettingsRepository
    ): MachineProcessor = MachineProcessor(
        playbackController,
        pureData,
        waveExporter,
        audioFocus,
        patchRepository,
        settingsRepository
    )
}
