package atrapos.dmach.patch

import androidx.lifecycle.SavedStateHandle
import atrapos.dmach.db.InstrumentRepository
import atrapos.dmach.db.PatchRepository
import atrapos.dmach.patch.state.PatchProcessor
import atrapos.dmach.settings.SettingsRepository
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.components.ViewModelComponent
import dagger.hilt.android.scopes.ViewModelScoped

@Module
@InstallIn(ViewModelComponent::class)
object PatchModule {
    @Provides
    @ViewModelScoped
    fun providePatchProcesssor(
        patchRepository: PatchRepository,
        settingsRepository: SettingsRepository,
        instruments: InstrumentRepository,
        savedState: SavedStateHandle
    ): PatchProcessor = PatchProcessor(patchRepository, settingsRepository, instruments, savedState["initialBank"])
}
