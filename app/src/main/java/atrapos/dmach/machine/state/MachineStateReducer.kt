package atrapos.dmach.machine.state

import atrapos.dmach.data.Channel
import atrapos.dmach.util.logError

object MachineStateReducer : (ViewState, Result) -> ViewState {
    override fun invoke(previousState: ViewState, result: Result): ViewState = when (result) {
        DisarmStepResult -> previousState.copy(armedTarget = null)
        is ArmStepResult -> previousState.copy(
            armedTarget = result.armedTarget ?: previousState.armedTarget,
            clipboardReady = previousState.clipboardReady || result.clipboardReady
        )
        is LfoResult -> if (result.source == previousState.lfoSource) {
            previousState.copy(performance = previousState.performance.copy(lfos = result.lfos))
        } else {
            previousState
        }
        is PerformanceResult -> previousState.copy(performance = result.performance)
        is EffectsResult -> previousState.copy(
            effects = result.effects,
            voiceSends = result.send?.let { send ->
                previousState.voiceSends.toMutableList().apply { set(result.channel, send) }
            } ?: previousState.voiceSends
        )
        is EffectBypassResult -> previousState.copy(bypassedEffects = result.mask)
        is LoadFailedResult -> {
            logError("MachineStateReducer", "Preset load failed", result.error)
            previousState.copy(loadFailed = true)
        }
        is ErrorResult -> {
            logError("MachineStateReducer", "ErrorResult", result.error)
            previousState
        }
        is DebugResult -> previousState.copy(
            debug = result.debug
        )
        is FocusResult -> invoke(previousState, result.selection).copy(showFocus = result.show)
        is ChannelTapResult -> invoke(previousState, result.selection).copy(mutedChannels = result.mutedChannels)
        is LoadResult -> {
            // A recall can reach the reducer first through the other result flow.
            // Retain its voice and route snapshot while filling in full-load metadata.
            val newerRecall = previousState.lfoSource > result.lfoSource
            previousState.copy(
                loadFailed = false,
                patchGeneration = if (newerRecall) previousState.patchGeneration else previousState.patchGeneration + 1,
                lfoSource = if (newerRecall) previousState.lfoSource else result.lfoSource,
                voiceSettings = if (newerRecall) previousState.voiceSettings else result.voiceSettings,
                voicePans = if (newerRecall) previousState.voicePans else result.voicePans,
                bypassedEffects = result.bypassedEffects,
                armedTarget = null,
                performance = if (newerRecall) previousState.performance else result.performance,
                effects = if (newerRecall) previousState.effects else result.effects,
                voiceSends = if (newerRecall) previousState.voiceSends else result.voiceSends,
                showFocus = previousState.showFocus && result.selectedChannel != Channel.NONE_ID,
                title = result.title,
                bank = result.bank,
                sequenceId = if (newerRecall) previousState.sequenceId else result.sequenceId,
                sequence = if (newerRecall) previousState.sequence else result.sequence,
                mutedChannels = result.mutedChannels,
                selectedChannel = result.selectedChannel,
                selectedSetting = result.selectedSetting,
                settingsSize = result.settingsSize,
                hText = result.hText,
                vText = result.vText,
                position = if (newerRecall) previousState.position else result.position,
                pan = if (newerRecall) previousState.pan else result.pan,
                tempo = result.tempo,
                swing = result.swing,
                steps = result.steps,
                bassGate = if (newerRecall) previousState.bassGate else result.bassGate
            )
        }
        is ResumeResult -> previousState.copy(
            position = result.position,
            pan = result.pan,
            bassGate = result.bassGate
        )
        is PlaybackResult -> previousState.copy(
            isPlaying = result.isPlaying,
            transportRequested = result.transportRequested,
            position = null,
            pan = null
        )
        is SettingsResult -> previousState.copy(
            settings = result.settings,
            settingsReady = true,
            position = null,
            pan = null
        )
        ChangeSettingsResult -> previousState.copy(
            position = null,
            pan = null
        )
        is ConfigResult -> previousState.copy(
            showConfig = true,
            configId = result.configId,
            position = null,
            pan = null
        )
        ExportResult -> previousState.copy(
            transportRequested = false,
            showExport = true,
            startExport = false,
            exportFailed = false,
            renderedWave = null,
            position = null,
            pan = null
        )
        ExportStartedResult -> previousState.copy(startExport = true, exportFailed = false)
        is ExportFileResult -> previousState.copy(
            showExport = true,
            startExport = false,
            exportFailed = result.renderedWave == null && !result.cancelled,
            exportRateUnsupported = result.unsupportedRate,
            exportGeneration = previousState.exportGeneration + 1,
            renderedWave = result.renderedWave,
            waveQuality = result.quality,
            waveRepetitions = result.repetitions,
            waveTails = result.tails,
            position = null,
            pan = null
        )
        DismissResult -> previousState.copy(
            showConfig = false,
            showExport = false,
            startExport = false,
            exportFailed = false,
            renderedWave = null,
            position = null,
            pan = null
        )
        is ChangeSequenceResult -> previousState.copy(
            sequenceId = result.sequenceId ?: (previousState.sequenceId + 1),
            sequence = result.sequence,
            position = null,
            pan = null
        )
        is SelectChannelResult -> previousState.copy(
            selectedChannel = result.selectedChannel,
            selectedSetting = result.selectedSetting,
            settingsSize = result.settingsSize,
            hText = result.hText,
            vText = result.vText,
            position = result.position,
            pan = result.pan,
            bassGate = result.bassGate
        )
        is SelectSettingResult -> previousState.copy(
            selectedSetting = result.selectedSetting,
            hText = result.hText,
            vText = result.vText,
            position = result.position,
            bassGate = result.bassGate
        )
        is VoiceSettingsResult -> previousState.copy(voiceSettings = result.settings, position = null, pan = null)
        ChangePositionResult -> previousState.copy(
            position = null,
            pan = null
        )
        is RandomizePanResult -> previousState.copy(
            voicePans = result.pans,
            pan = result.pans.getOrNull(previousState.selectedChannel)
        )
        is ChangePanResult -> previousState.copy(
            voicePans = previousState.voicePans.mapIndexed { index, pan ->
                if (index == result.channel) result.pan else pan
            },
            pan = if (result.channel == previousState.selectedChannel) result.pan else previousState.pan
        )
        is ChangeTempoResult -> previousState.copy(
            position = null,
            pan = null,
            tempo = result.tempo
        )
        is ChangeSwingResult -> previousState.copy(
            position = null,
            pan = null,
            swing = result.swing
        )
        is DeletePageResult -> previousState.copy(
            sequenceId = result.sequenceId,
            sequence = result.sequence,
            steps = result.steps,
            performance = result.performance,
            armedTarget = null,
            position = null,
            pan = null
        )
        is ChangeStepsResult -> previousState.copy(
            position = null,
            pan = null,
            sequenceId = result.sequenceId,
            steps = result.steps,
            performance = result.performance ?: previousState.performance
        )
        is ChangePatchResult -> if (result.lfoSource != null && result.lfoSource < previousState.lfoSource) {
            previousState
        } else {
            previousState.copy(
                lfoSource = result.lfoSource ?: previousState.lfoSource,
                patchGeneration = previousState.patchGeneration + 1,
                steps = result.steps ?: previousState.steps,
                tempo = result.tempo ?: previousState.tempo,
                swing = result.swing ?: previousState.swing,
                voiceSettings = result.voiceSettings,
                voicePans = result.voicePans,
                effects = result.effects,
                voiceSends = result.voiceSends,
                performance = result.performance,
                sequenceId = result.sequenceId,
                sequence = result.sequence,
                pan = result.pan,
                position = result.position,
                bassGate = result.bassGate
            )
        }
    }
}
