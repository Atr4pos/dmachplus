package atrapos.dmach.playback

import android.content.Context
import android.media.AudioManager
import androidx.core.content.getSystemService
import atrapos.dmach.db.PatchRepository
import atrapos.dmach.settings.SettingsRepository
import atrapos.dmach.util.StartupDiagnostics
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton
import kotlinx.coroutines.flow.first
import net.simno.kortholt.Kortholt

@Module
@InstallIn(SingletonComponent::class)
object PlaybackModule {

    @Provides
    fun provideAudioManager(
        @ApplicationContext context: Context
    ): AudioManager = context.getSystemService()!!

    @Provides
    @Singleton
    fun provideAudioFocus(
        audioManager: AudioManager,
        settingsRepository: SettingsRepository
    ): AudioFocus = AudioFocus(audioManager, settingsRepository)

    @Provides
    @Singleton
    fun provideKortholtPlayer(
        @ApplicationContext context: Context
    ): Kortholt.Player {
        StartupDiagnostics.event("player.build.begin")
        val player = Kortholt.Player.Builder(context).build()
        Kortholt.setPlayer(player)
        StartupDiagnostics.event("player.build.end")
        return player
    }

    @Provides
    @Singleton
    fun provideWaveExporter(
        @ApplicationContext context: Context,
        kortholt: Kortholt.Player,
        pureData: PureData,
        patches: PatchRepository,
        settings: SettingsRepository,
        controller: dagger.Lazy<PlaybackController>
    ): WaveExporter = WaveExporter(context, kortholt, pureData::modalEchoWindowSeconds, snapshot = {
        val fourNotes = settings.settings.first().fourNoteSynth
        val (patch, revision) = patches.currentDraft()
        RenderSnapshot(patch, fourNotes, controller.get().bypassedEffects, revision)
    }) {
        pureData.modalReturnModulated() && NativeSequencer.modalEchoPending()
    }

    @Provides
    @Singleton
    fun providePureData(
        kortholt: Kortholt.Player
    ): PureData = PureData(kortholt)

    @Provides
    @Singleton
    fun providePlaybackController(
        @ApplicationContext context: Context,
        kortholt: Kortholt.Player,
        pureData: PureData,
        waveExporter: WaveExporter,
        audioFocus: AudioFocus
    ): PlaybackController = PlaybackController(context, kortholt, pureData, waveExporter, audioFocus)
}
