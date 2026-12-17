package atrapos.dmach.data

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

enum class FocusEffect(
    val panel: String,
    val bypassBit: Int
) {
    PLATEAU("REV", 2),
    DELAY("DLY", 1),
    SAT("SAT", 8),
    MODAL("MODAL", 4)
}

@Serializable
data class Effects(
    val delay: List<Float> = listOf(1f, .55f, .45f, .5f, 0f, 0f, .5f),
    // Older presets use these values to initialize Plateau.
    val reverb: List<Float> = listOf(.5f, .5f, .8f, .45f, .1f, .5f, .5f, .5f),
    val plateauReverb: List<Float>? = null,
    val plateauControls: PlateauControls = PlateauControls(),
    val saturation: SaturationControls = SaturationControls(),
    val modal: ModalControls = ModalControls()
) {
    init {
        require(delay.size == 7 && reverb.size == 8)
        require((delay + reverb).all { it.isFinite() && it in 0f..1f })
        require(plateauReverb == null || plateauReverb.size == 8)
        require(plateauReverb.orEmpty().all { it.isFinite() && it in 0f..1f })
    }

    // Cache translated controls. Old early/late becomes a conservative modulation
    // depth; the other normalized control positions and return are retained.
    @Transient
    private val activeReverb = plateauReverb ?: reverb.mapIndexed { index, value ->
        if (index == 6) value * .2f else value
    }

    fun reverbParameters(): List<Float> = activeReverb

    fun reverbDecaySeconds(): Float = reverbParameters()[3].let { .3f + 29.7f * it * it }

    fun withParameter(effect: String, index: Int, value: Float): Effects =
        if (effect == "MODAL") {
            copy(modal = modal.withParameter(index, value))
        } else if (effect == "SAT") {
            copy(saturation = saturation.withParameter(index, value))
        } else if (effect == "REV" && index >= 8) {
            copy(plateauControls = plateauControls.withParameter(index - 8, value))
        } else if (effect == "REV") {
            copy(plateauReverb = reverbParameters().mapIndexed { i, v -> if (i == index) value else v })
        } else if (effect == "DLY") {
            copy(delay = delay.mapIndexed { i, v -> if (i == index) value else v })
        } else {
            this
        }

    fun divisionIndex(): Int = (delay[1] * (divisions.size - 1)).roundToInt()

    fun requestedDelayMs(tempo: Int): Float = if (delay[0] >= .5f) {
        60000f / tempo * divisions[divisionIndex()].second
    } else {
        80f + delay[1] * 1720f
    }

    // Use a conservative common range for 44.1/48 kHz. Native code also bounds
    // time against the actual processing rate before converting to tape speed.
    fun delayMs(tempo: Int): Float = requestedDelayMs(tempo).coerceIn(80f, 1800f)

    fun hasSameEngineInputs(other: Effects): Boolean =
        this === other ||
            (
                delay == other.delay &&
                    activeReverb == other.activeReverb &&
                    plateauControls == other.plateauControls &&
                    saturation == other.saturation
                )

    fun engineParameters(tempo: Int): List<Float> = buildList {
        add(delayMs(tempo))
        for (i in 2 until delay.size) add(delay[i])
        addAll(reverbParameters())
        addAll(plateauControls.parameters())
        addAll(saturation.parameters())
    }

    companion object {
        val divisions = listOf(
            "1/32" to .125f, "1/16" to .25f, "1/16 D" to .375f,
            "1/8" to .5f, "1/4 T" to (2f / 3f), "1/8 D" to .75f,
            "1/4" to 1f, "1/4 D" to 1.5f, "1/2" to 2f, "1/1" to 4f
        )
    }
}

// Echo steps repeat the same six divisions in each beat.
private val echoTwelfths = intArrayOf(3, 4, 6, 8, 9, 12)

@Serializable
data class ModalControls(
    val model: Int = 0,
    val tune: Int = 127,
    val body: Int = 128,
    val decay: Float = .8f,
    val returnLevel: Float = .5f,
    val rememberedPitch: Int = 127
) {
    init {
        require(model in 0..1 && tune in 0..255 && body in 0..255)
        require(rememberedPitch in 24..255)
        require(decay in 0f..1f && returnLevel in 0f..1f)
    }

    // Keep the original encoded Tune for patch compatibility and existing LFO routes.
    val echo: Int get() = (24 - tune).coerceAtLeast(0)
    val pitch: Int get() = if (echo == 0) tune else rememberedPitch

    fun canEditPitch(lfos: List<SharedLfo>): Boolean {
        if (echo == 0) return true
        // Each generator's voice routes share one phase. Sum those depths before
        // combining generators, matching the engine's rounded Echo step.
        var minimum = echo.toFloat()
        for (lfo in lfos) {
            if (!lfo.enabled) continue
            var depth = 0f
            for (route in lfo.routes) {
                if (route.enabled && route.parameter == SharedLfo.MODAL_ECHO) depth += route.depth
            }
            minimum -= 24f * abs(depth)
        }
        return minimum < .5f
    }

    fun requestedEchoSeconds(bpm: Int, step: Int = echo): Double {
        if (step == 0) return 0.0
        val index = step - 1
        val twelfths = 12 * (index / 6) + echoTwelfths[index % 6]
        return twelfths * 5.0 / bpm
    }

    fun withParameter(index: Int, value: Float): ModalControls = when (index) {
        0 -> copy(model = value.roundToInt())
        1 -> {
            val nextPitch = 24 + (231f * value).roundToInt()
            if (echo == 0) copy(tune = nextPitch) else copy(rememberedPitch = nextPitch)
        }
        2 -> copy(body = (255f * value).roundToInt())
        3 -> copy(decay = value)
        4 -> copy(returnLevel = value)
        5 -> {
            val position = (24f * value).roundToInt()
            if (position == 0) copy(tune = pitch) else copy(tune = 24 - position, rememberedPitch = pitch)
        }
        else -> error("Unknown MODAL control: $index")
    }
}

@Serializable
data class SaturationControls(
    val drive: Float = 0f,
    val mix: Float = 1f,
    val bypassed: Boolean = true,
    val outputTrim: Float = 1f
) {
    init {
        require(drive in 0f..1f && mix in 0f..1f && outputTrim in 0f..1f)
    }

    val outputTrimDb: Float get() = (outputTrim - 1f) * 24f
    val driveDb: Float get() = drive * 24f

    fun parameters(): List<Float> = listOf(drive, mix, if (bypassed) 1f else 0f, outputTrim)

    fun withParameter(index: Int, value: Float): SaturationControls = when (index) {
        0 -> copy(drive = value)
        1 -> copy(mix = value)
        2 -> copy(bypassed = value >= .5f)
        3 -> copy(outputTrim = value)
        else -> error("Unknown saturation control: $index")
    }
}

/** Defaults reproduce the fixed controls used before these settings were exposed. */
@Serializable
data class PlateauControls(
    val modulationSpeed: Float = .5f,
    val modulationShape: Float = .5f,
    val inputLowCut: Float = 0f,
    val tailLowCut: Float = 0f,
    val inputDiffusion: Boolean = true
) {
    init {
        require(
            listOf(modulationSpeed, modulationShape, inputLowCut, tailLowCut).all {
                it.isFinite() && it in 0f..1f
            }
        )
    }

    fun parameters(): List<Float> = listOf(
        modulationSpeed,
        modulationShape,
        inputLowCut,
        tailLowCut,
        if (inputDiffusion) 1f else 0f
    )

    fun withParameter(index: Int, value: Float): PlateauControls = when (index) {
        0 -> copy(modulationSpeed = value)
        1 -> copy(modulationShape = value)
        2 -> copy(inputLowCut = value)
        3 -> copy(tailLowCut = value)
        4 -> copy(inputDiffusion = value >= .5f)
        else -> error("Unknown Plateau control: $index")
    }
}
