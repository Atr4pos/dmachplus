package atrapos.dmach.data

import kotlinx.collections.immutable.toPersistentList
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

/** Portable sound data. Parameter IDs retain the complete-patch meanings. */
@Serializable
data class InstrumentPreset(
    val title: String,
    val bank: String,
    val retro: List<Float>? = null,
    val bass: InstrumentBass? = null,
    val pitch: Float? = null,
    val gain: Float? = null,
    val pan: Float = .5f,
    val delaySend: Float = 0f,
    val reverbSend: Float = 0f,
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val secondaryReverbSend: Float = 0f,
    val lfos: List<InstrumentLfo> = emptyList(),
    val saturationSend: Float = 0f,
    val modalSend: Float = 0f
) {
    val plateauSend: Float get() = maxOf(reverbSend, secondaryReverbSend)

    fun withMergedReverbSend(): InstrumentPreset =
        if (secondaryReverbSend == 0f) this else copy(reverbSend = plateauSend, secondaryReverbSend = 0f)

    val channel: Int get() = if (bank == RETRO) 7 else 6

    @Transient
    internal val validatedControls: List<Float> = run {
        require(title.isNotBlank() && title.length <= 50)
        require(isInstrumentBank(bank))
        require(
            listOfNotNull(gain, pan, delaySend, reverbSend, secondaryReverbSend, saturationSend, modalSend).all {
                it.isFinite() && it in 0f..1f
            }
        )
        val controls = if (bank == RETRO) {
            require(retro != null && bass == null && pitch == null && gain == null)
            Synth(values = SynthControls.withFilterDefaults(retro)).values
        } else {
            require(bass != null && retro == null && pitch != null && gain != null)
            require(pitch.isFinite() && pitch in 0f..BassPitch.MAX_STORED_POSITION)
            bass.toBass().values
        }
        require(lfos.size <= SharedLfo.COUNT)
        lfos.forEach { it.toShared(channel) }
        controls
    }

    /** Validate capacity before constructing any replacement; callers publish atomically. */
    fun applyTo(patch: Patch): Patch {
        val remaining = patch.performance.lfos.map { lfo ->
            lfo.withValidRoutes { owns(it, channel) }
        }
        val available = remaining.indices.filter { remaining[it].routes.isEmpty() }.toMutableList()
        val incoming = lfos.map { it.sourceIndex to it.toShared(channel) }.filter { it.second.routes.isNotEmpty() }
        if (incoming.size > available.size) throw InstrumentLfoCapacityException(incoming.size, available.size)
        // A fast FREE generator needs one of slots 1–3. Reserve its original
        // slot first, then prefer unclaimed slots before displacing slower LFOs.
        val (fast, flexible) = incoming.partition { (index, lfo) ->
            index != null && !lfo.sync && lfo.freeHz(index) > 5.0
        }
        val replacements = mutableMapOf<Int, SharedLfo>()
        val preferred = incoming.mapNotNull { it.first }
        for (group in listOf(fast, flexible)) {
            val ordered = group.sortedByDescending { it.first?.let(available::contains) == true }
            for ((source, lfo) in ordered) {
                val target = source?.takeIf { it in available }
                    ?: available.firstOrNull { it != 3 && it !in preferred }
                    ?: available.first()
                available.remove(target)
                replacements[target] = when {
                    source == null || lfo.sync || (source == 3) == (target == 3) -> lfo
                    target == 3 -> lfo.copy(rate = ((lfo.freeHz(source) - .01) / 4.99).toFloat().coerceIn(0f, 1f))
                    // LFO 4 tops out at 5 Hz, within the linear segment of LFOs 1–3.
                    else -> lfo.copy(rate = ((lfo.freeHz(source) - .01) / 15.99 * .667).toFloat())
                }
            }
        }
        val recalledLfos = remaining.mapIndexed { index, old ->
            // Disable a generator only when this recall removed its last destination.
            replacements[index] ?: if (old.routes.isEmpty() && patch.performance.lfos[index].routes.isNotEmpty()) {
                old.copy(enabled = false)
            } else {
                old
            }
        }
        return patch.copy(
            channels = patch.channels.mapIndexed { index, old ->
                if (index != channel) {
                    old
                } else {
                    old.copy(
                        pan = Pan(pan),
                        delaySend = delaySend,
                        reverbSend = plateauSend,
                        secondaryReverbSend = 0f,
                        saturationSend = saturationSend,
                        modalSend = modalSend,
                        settings = if (bank == BASS) {
                            old.settings.map { setting ->
                                setting.copy(
                                    x = when (setting.hIndex) {
                                        0 -> checkNotNull(pitch)
                                        9 -> checkNotNull(gain)
                                        else -> setting.x
                                    },
                                    y = when (setting.vIndex) {
                                        0 -> checkNotNull(pitch)
                                        9 -> checkNotNull(gain)
                                        else -> setting.y
                                    }
                                )
                            }
                        } else {
                            old.settings
                        }
                    )
                }
            }.toPersistentList(),
            performance = patch.performance.copy(
                synth = if (retro != null) {
                    patch.performance.synth.copy(values = validatedControls)
                } else {
                    patch.performance.synth
                },
                bass = if (bass != null) {
                    BassSynth(validatedControls, bass.independentBands)
                } else {
                    patch.performance.bass
                },
                lfos = recalledLfos
            )
        )
    }

    companion object {
        const val RETRO = "Retro"
        const val BASS = "Bass"

        fun isInstrumentBank(bank: String): Boolean = bank == RETRO || bank == BASS

        private fun owns(route: ModulationRoute, channel: Int): Boolean =
            route.channel == channel && LfoDestinations.isVoiceParameter(route.parameter)

        fun capture(patch: Patch, title: String, bank: String): InstrumentPreset {
            require(isInstrumentBank(bank))
            val channel = if (bank == RETRO) 7 else 6
            val voice = patch.channels[channel]
            fun value(id: Int): Float = voice.settings.firstNotNullOf { setting ->
                when (id) {
                    setting.hIndex -> setting.x
                    setting.vIndex -> setting.y
                    else -> null
                }
            }
            return InstrumentPreset(
                title = title,
                bank = bank,
                retro = patch.performance.synth.values.takeIf { bank == RETRO },
                bass = if (bank == BASS) {
                    with(patch.performance.bass) { InstrumentBass(values, BassControls.REVISION, independentBands) }
                } else {
                    null
                },
                pitch = if (bank == BASS) value(0) else null,
                gain = if (bank == BASS) value(9) else null,
                pan = voice.pan.value,
                delaySend = voice.delaySend,
                reverbSend = voice.plateauSend,
                saturationSend = voice.saturationSend,
                modalSend = voice.modalSend,
                lfos = patch.performance.lfos.mapIndexedNotNull { index, lfo ->
                    val routes = lfo.routes.filter {
                        owns(it, channel) && LfoDestinations.supports(it.channel, it.parameter)
                    }
                    if (routes.isEmpty()) {
                        null
                    } else {
                        InstrumentLfo(
                            lfo.sync,
                            lfo.rate,
                            lfo.wave,
                            lfo.enabled,
                            routes.map { InstrumentRoute(it.parameter, it.depth, it.slot, it.enabled) },
                            sourceIndex = index,
                            seed = lfo.seed ?: (index + 1)
                        )
                    }
                }
            )
        }
    }
}

/** Always store all values, including Init, so later default changes cannot alter a saved sound. */
@Serializable
data class InstrumentBass(
    val values: List<Float>,
    val revision: Int,
    val independentBands: Boolean = false
) {
    fun toBass(): BassSynth {
        require(revision in 2..BassControls.REVISION)
        return BassSynth(BassControls.upgrade(values, revision), independentBands)
    }
}

@Serializable
data class InstrumentLfo(
    val sync: Boolean = true,
    val rate: Float = .5f,
    val wave: Int = 0,
    val enabled: Boolean = true,
    val routes: List<InstrumentRoute>,
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val sourceIndex: Int? = null,
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val seed: Int? = null
) {
    init {
        require(sourceIndex == null || sourceIndex in 0 until SharedLfo.COUNT)
    }

    fun toShared(channel: Int): SharedLfo {
        require(routes.isNotEmpty() && routes.all { LfoDestinations.isVoiceParameter(it.parameter) })
        return SharedLfo(
            sync,
            rate,
            wave,
            routes.map {
                ModulationRoute(channel, it.parameter, it.depth, it.slot, it.enabled)
            },
            enabled,
            seed = seed ?: sourceIndex?.plus(1)
        ).withValidRoutes()
    }
}

@Serializable
data class InstrumentRoute(
    val parameter: Int,
    val depth: Float = 0f,
    val slot: Int? = null,
    val enabled: Boolean = true
)

class InstrumentLfoCapacityException(
    val required: Int,
    val available: Int
) : IllegalStateException(
    "This sound needs $required free LFO slots; $available are available. Other assignments were preserved."
)
