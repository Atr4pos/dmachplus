package atrapos.dmach.data

import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentSetOf

fun defaultPatch(): Patch {
    val bd = Channel(
        name = "bd",
        settings = listOf(
            Setting(hText = "Pitch A", vText = "Gain", hIndex = 0, vIndex = 7, x = .3875197f, y = .59905267f),
            Setting(hText = "Low-pass", vText = "Square", hIndex = 5, vIndex = 3, x = .7f, y = 0f),
            Setting(hText = "Sweep", vText = "Curve Time", hIndex = 1, vIndex = 2, x = .46156102f, y = .7932816f),
            Setting(hText = "Decay", vText = "Noise Level", hIndex = 6, vIndex = 4, x = .49f, y = .7f),
            defaultKickAttackPhase()
        ),
        selectedSetting = 0,
        pan = Pan(.5f)
    )
    val sd = Channel(
        name = "sd",
        settings = listOf(
            Setting(hText = "Pitch", vText = "Gain", hIndex = 0, vIndex = 9, x = .49f, y = .45f),
            Setting(hText = "Low-pass", vText = "Texture", hIndex = 7, vIndex = 1, x = .6f, y = .8f),
            Setting(hText = "Balance", vText = "Attack", hIndex = 8, vIndex = 6, x = .35f, y = .55f),
            Setting(hText = "Decay", vText = "Body Decay", hIndex = 4, vIndex = 5, x = .55f, y = .42f),
            Setting(hText = "Band-pass", vText = "Band-pass Q", hIndex = 2, vIndex = 3, x = .7f, y = .6f),
            defaultSnareBody()
        ),
        selectedSetting = 0,
        pan = Pan(.5f)
    )
    val clp = Channel(
        name = "cp",
        settings = listOf(
            Setting(hText = "Pitch", vText = "Gain", hIndex = 0, vIndex = 7, x = .55f, y = .3f),
            Setting(hText = "Hit 1", vText = "Hit 2", hIndex = 4, vIndex = 5, x = .3f, y = .3f),
            Setting(hText = "Decay", vText = "Filter Q", hIndex = 6, vIndex = 1, x = .59f, y = .2f),
            Setting(hText = "Filter Start", vText = "Filter End", hIndex = 2, vIndex = 3, x = .9f, y = .15f),
            defaultClapShape()
        ),
        selectedSetting = 0,
        pan = Pan(.5f)
    )
    val tom = Channel(
        name = "tt",
        settings = listOf(
            Setting(hText = "Pitch", vText = "Gain", hIndex = 0, vIndex = 1, x = .49f, y = .49f),
            defaultTomEnvelope(),
            defaultTomBlend()
        ),
        selectedSetting = 0,
        pan = Pan(.5f)
    )
    val cow = Channel(
        name = "cb",
        settings = listOf(
            Setting(hText = "Pitch", vText = "Gain", hIndex = 0, vIndex = 5, x = .3f, y = .49f),
            Setting(hText = "Decay 1", vText = "Decay 2", hIndex = 1, vIndex = 2, x = .1f, y = .75f),
            Setting(hText = "Band-pass", vText = "Filter Q", hIndex = 3, vIndex = 4, x = .3f, y = 0f),
            defaultCowbellOscillators()
        ),
        selectedSetting = 0,
        pan = Pan(.5f)
    )
    val hh = Channel(
        name = "hh",
        settings = listOf(
            Setting(hText = "Pitch", vText = "Gain", hIndex = 0, vIndex = 11, x = .45f, y = .4f),
            Setting(hText = "Low-pass", vText = "Snap", hIndex = 10, vIndex = 5, x = .8f, y = .1f),
            Setting(hText = "Texture", vText = "Noise", hIndex = 4, vIndex = 3, x = .55f, y = .6f),
            Setting(hText = "Ratio B", vText = "Ratio A", hIndex = 2, vIndex = 1, x = .9f, y = 1f),
            Setting(hText = "Release", vText = "Attack", hIndex = 7, vIndex = 6, x = .55f, y = .4f),
            Setting(hText = "Filter", vText = "Filter Q", hIndex = 8, vIndex = 9, x = .7f, y = .6f)
        ),
        selectedSetting = 0,
        pan = Pan(.5f)
    )
    return Patch(
        title = "untitled",
        sequence = Patch.EMPTY_SEQUENCE,
        mutedChannels = persistentSetOf(),
        channels = persistentListOf(bd, sd, clp, tom, cow, hh, initialBassChannel(), defaultSynthChannel()),
        selectedChannel = 7,
        tempo = Tempo(120),
        swing = Swing(0),
        steps = Steps(16),
        // User/new init captured from the test phone on 2026-11-22.
        performance = Performance(
            bass = BassSynth().withValue(1, 1f),
            expression = StepExpression.initial(),
            synth = Synth(
                values = listOf(
                    0.63916093f, 0.5f, 0.5f, 1.0f, 0.49881235f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f,
                    0.0f, 0.9961568f, 0.5f, 0.5f, 0.0f, 0.5f, 0.0f, 0.0f, 0.0f, 0.0f,
                    0.0f, 0.0f, 1.0f, 0.5f, 0.5f, 0.0f, 0.5f, 0.0f, 0.0f, 0.0f,
                    0.0f, 0.0f, 0.0f, 1.0f, 0.0f, 0.5f, 1.0f, 0.0f, 0.5f, 0.0f,
                    0.82684284f, 0.59954673f, 0.39486372f, 0.22f, 0.5f, 0.7f, 0.45f, 0.8f, 0.75f, 0.0f,
                    0.3f, 0.0f, 0.0f, // FLT2: LP24, Drive, Key tracking.
                    1.0f, // Filter routing: PAR.
                    1f / 3f // FLT1 saturation threshold: 3.
                ),
                octave = 0, // RETRO keyboard defaults: upper G3-G4, lower G2-G3.
                lastNote = 65
            )
        )
    )
}

private fun initialBassChannel(): Channel = defaultBassChannel().copy(
    settings = listOf(
        Setting("Pitch", "Gain", 0, 9, .3125f, .79670024f),
        Setting("Decay", "Attack", 12, 13, .4170246f, .43067655f),
        Setting("Low-pass", "Filter Q", 4, 5, .65f, .3f),
        Setting("Shape", "Saw Mix", 3, 8, .5f, .5f),
        Setting("Filter Env", "Env Time", 14, 15, .5f, .48204684f),
        Setting("Pitch Sweep", "Sweep Time", 16, 17, .5f, .6294883f)
    )
)

internal fun Channel.withCurrentControlLayout(tempo: Int): Channel =
    withUpdatedBassPadLayout(tempo).withTomEnvelope().withoutRemovedKickControls()
        .withSnareBody().withClapShape().withCowbellOscillators().withBassAdEnvelope(tempo)

fun Channel.withoutRemovedKickControls(): Channel {
    if (name != "bd") return this
    if (selectedSetting in settings.indices &&
        settings.none { it.hIndex in 8..9 || it.vIndex in 8..9 } &&
        settings.any { it.hIndex == 10 && it.vIndex == 11 }
    ) {
        return this
    }
    val retained = settings.filter { it.hIndex !in 8..9 && it.vIndex !in 8..9 }
    val updated = if (retained.any { it.hIndex == 10 && it.vIndex == 11 }) {
        retained
    } else {
        retained + defaultKickAttackPhase()
    }
    return copy(
        settings = updated,
        selectedSetting = selectedSetting.coerceIn(0, updated.lastIndex)
    )
}

fun defaultKickAttackPhase(): Setting =
    Setting(hText = "Body Attack", vText = "Start Phase", hIndex = 10, vIndex = 11, x = .5f, y = .25f)

fun defaultSnareBody(): Setting =
    Setting(hText = "Body Mix", vText = "Body Ratio", hIndex = 10, vIndex = 11, x = .5f, y = .5f)

fun defaultCowbellOscillators(): Setting =
    Setting(hText = "Oscillator Mix", vText = "Frequency Ratio", hIndex = 6, vIndex = 7, x = .5f, y = .5f)

fun Channel.withCowbellOscillators(): Channel {
    if (name != "cb" || settings.any { it.hIndex == 6 && it.vIndex == 7 }) return this
    return copy(settings = settings + defaultCowbellOscillators())
}

fun defaultClapShape(): Setting =
    Setting(hText = "Burst / Tail", vText = "Sweep Time", hIndex = 8, vIndex = 9, x = .5f, y = .59f)

fun Channel.withClapShape(): Channel {
    if (name != "cp" || settings.any { it.hIndex == 8 && it.vIndex == 9 }) return this
    return copy(settings = settings + defaultClapShape())
}

fun Channel.withSnareBody(): Channel {
    if (name != "sd" || settings.any { it.hIndex == 10 && it.vIndex == 11 }) return this
    return copy(settings = settings + defaultSnareBody())
}

fun defaultTomEnvelope(): Setting =
    Setting(hText = "Decay", vText = "Attack", hIndex = 2, vIndex = 3, x = .5f, y = .1f)

fun defaultTomBlend(): Setting =
    Setting(hText = "Low / High", vText = "Body / Metal", hIndex = 4, vIndex = 5, x = .5f, y = .5f)

fun Channel.withTomEnvelope(): Channel {
    if (name != "tt") return this
    val envelope = if (settings.any { it.hIndex == 2 || it.vIndex == 2 }) emptyList() else listOf(defaultTomEnvelope())
    val blend = if (settings.any { it.hIndex == 4 || it.vIndex == 4 }) emptyList() else listOf(defaultTomBlend())
    if (envelope.isEmpty() && blend.isEmpty()) return this
    return copy(settings = settings + envelope + blend)
}

private fun legacyBassChannel(): Channel = Channel(
    name = "bas",
    settings = listOf(
        Setting(hText = "Pitch", vText = "Gain", hIndex = 0, vIndex = 9, x = 8f / 48f, y = .45f),
        Setting(hText = "Decay", vText = "Attack", hIndex = 2, vIndex = 1, x = .55f, y = .5f),
        Setting(hText = "Low-pass", vText = "Filter Q", hIndex = 4, vIndex = 5, x = .65f, y = .3f),
        Setting(
            hText = "Release",
            vText = "Gate Length",
            hIndex = 6,
            vIndex = 7,
            x = .32f,
            y = .4f
        ),
        Setting(hText = "Square Morph", vText = "Saw Morph", hIndex = 3, vIndex = 8, x = .5f, y = .5f),
        defaultBassGlideSustain()
    ),
    selectedSetting = 0,
    pan = Pan(.5f)
)

fun defaultBassGlideSustain(): Setting =
    Setting(hText = "Glide", vText = "Sustain", hIndex = 10, vIndex = 11, x = .5f, y = .5f)

fun Channel.withUpdatedBassPadLayout(tempoBpm: Int = 120): Channel {
    if (name != "bas" || settings.any { it.hIndex == 12 }) return this
    if (settings.any { it.hIndex == 3 && it.vIndex == 8 }) {
        return copy(
            settings = settings.map {
                if (it.hIndex == 1 && it.vIndex == 2) {
                    it.copy(
                        hText = "Decay",
                        vText = "Attack",
                        hIndex = 2,
                        vIndex = 1,
                        x = BassEnvelope.fromPreviousDecay(it.y),
                        y = BassEnvelope.fromPreviousAttack(
                            it.x,
                            BassEnvelope.gateMs(tempoBpm, bassGate()),
                            BassEnvelope.previousGateMs(tempoBpm, bassGate())
                        )
                    )
                } else {
                    it
                }
            }
        )
    }

    val isBassSynth = settings.any { it.hIndex == 8 || it.vIndex == 8 || it.vIndex == 9 }
    val hadSquareMorph = settings.any { it.hIndex == 3 && it.hText == "Square Morph" }
    val hadRelease = settings.any { it.hText == "Release" || it.vText == "Release" }

    fun previousValue(index: Int, fallback: Float): Float =
        settings.firstNotNullOfOrNull { setting ->
            when {
                setting.hIndex == index -> setting.x
                setting.vIndex == index -> setting.y
                else -> null
            }
        } ?: fallback

    val defaults = legacyBassChannel().settings
    val decay = previousValue(if (isBassSynth) 2 else 6, .32f)
    val attack = if (isBassSynth) previousValue(1, .12f) else .12f
    val gate = if (isBassSynth) previousValue(7, defaults[3].y) else defaults[3].y
    // Fold the retired sine portion into square; retain the existing saw weight.
    val saw = if (isBassSynth) previousValue(8, .5f) else .5f
    val square = if (hadSquareMorph) previousValue(3, 0f) else 0f
    val blend = (saw * (1f - square)).coerceIn(0f, 1f)
    return copy(
        settings = listOf(
            defaults[0].copy(
                x = previousValue(0, defaults[0].x),
                y = previousValue(if (isBassSynth) 9 else 7, defaults[0].y)
            ),
            defaults[1].copy(
                x = BassEnvelope.fromPreviousDecay(decay),
                y = BassEnvelope.fromPreviousAttack(
                    attack,
                    BassEnvelope.gateMs(tempoBpm, gate),
                    BassEnvelope.previousGateMs(tempoBpm, gate)
                )
            ),
            defaults[2].copy(
                x = previousValue(if (isBassSynth) 4 else 5, defaults[2].x),
                y = if (isBassSynth) previousValue(5, defaults[2].y) else defaults[2].y
            ),
            defaults[3].copy(
                x = if (hadRelease) previousValue(3, decay) else decay,
                y = gate
            ),
            defaults[4].copy(x = if (hadSquareMorph) square else defaults[4].x, y = blend)
        ),
        selectedSetting = selectedSetting.coerceIn(0, defaults.lastIndex)
    )
}

// New IDs distinguish AD/sweep presets from all previous BAS layouts.
fun defaultBassChannel(): Channel {
    val legacy = legacyBassChannel()
    return legacy.copy(
        settings = listOf(
            legacy.settings[0].copy(y = .8f),
            Setting("Decay", "Attack", 12, 13, BassEnvelope.adDecayPosition(100.0), BassEnvelope.adAttackPosition(8.0)),
            legacy.settings[2],
            Setting("Shape", "Saw Mix", 3, 8, .5f, .5f),
            Setting("Filter Env", "Env Time", 14, 15, .5f, BassEnvelope.filterTimePosition(100.0)),
            Setting("Pitch Sweep", "Sweep Time", 16, 17, .5f, BassEnvelope.pitchTimePosition(50.0))
        )
    )
}

fun Channel.withBassAdEnvelope(tempoBpm: Int): Channel {
    if (name != "bas" || settings.any { it.hIndex == 12 && it.vIndex == 13 }) return this
    val defaults = defaultBassChannel().settings
    fun value(index: Int, fallback: Float): Float = settings.firstNotNullOfOrNull {
        when (index) {
            it.hIndex -> it.x
            it.vIndex -> it.y
            else -> null
        }
    } ?: fallback
    val attack = BassEnvelope.attackMs(value(1, .5f), BassEnvelope.gateMs(tempoBpm, value(7, .4f)))
    // Approximate the old audible duration: gate window plus its release tail.
    val tail = BassEnvelope.gateMs(tempoBpm, value(7, .4f)) + 10.0 + 1990.0 * value(6, .32f) * value(6, .32f)
    val selected = settings.getOrNull(selectedSetting)
    val page = when (selected?.hIndex) {
        0 -> 0
        4 -> 2
        3 -> 3
        else -> 1
    }
    return copy(
        settings = listOf(
            defaults[0].copy(x = value(0, defaults[0].x), y = value(9, defaults[0].y)),
            defaults[1].copy(x = BassEnvelope.adDecayPosition(tail), y = BassEnvelope.adAttackPosition(attack)),
            defaults[2].copy(x = value(4, defaults[2].x), y = value(5, defaults[2].y)),
            defaults[3].copy(x = value(3, .5f), y = value(8, .5f)),
            defaults[4],
            defaults[5]
        ),
        selectedSetting = page
    )
}
