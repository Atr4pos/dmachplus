package atrapos.dmach.machine.ui

import androidx.compose.ui.graphics.Color
import atrapos.dmach.settings.ThemeChoice

// Keep the stored choice when a light-only palette displays its dark counterpart.
internal fun ThemeChoice.palette(lightMode: Boolean): SequencerPalette = if (lightMode) {
    when (this) {
        ThemeChoice.FLINT -> FlintLight
        ThemeChoice.CALDERA -> CalderaLight
        ThemeChoice.REGATTA -> RegattaLight
        ThemeChoice.ORACLE -> OracleLight
        ThemeChoice.HILLTOP -> HilltopLight
        ThemeChoice.SHORE -> ShoreLight
        ThemeChoice.AFTERGLOW -> AfterglowLight
        ThemeChoice.METEOR -> MeteorLight
        ThemeChoice.STARLIGHT -> StarlightLight
        ThemeChoice.HIGH_NOON -> HighNoonLight
        ThemeChoice.COPPER_COVE -> CopperCoveLight
    }
} else {
    when (this) {
        ThemeChoice.FLINT -> Flint
        ThemeChoice.HIGH_NOON, ThemeChoice.CALDERA -> HighNoon
        ThemeChoice.ORACLE -> Oracle
        ThemeChoice.HILLTOP -> Hilltop
        ThemeChoice.SHORE -> Shore
        ThemeChoice.AFTERGLOW -> Afterglow
        ThemeChoice.METEOR -> Meteor
        ThemeChoice.STARLIGHT -> Starlight
        ThemeChoice.COPPER_COVE, ThemeChoice.REGATTA -> CopperCove
    }
}

// Resolved sRGB values from the approved Theme Studio mockups.
private val Flint by lazy {
    SequencerPalette(
        body = Color(0xFF171612),
        panel = Color(0xFF29261F),
        voice = Color(0xFF34312A),
        voiceSelected = Color(0xFF424629),
        voiceOutline = Color(0xFF736C57),
        voiceLabel = Color(0xFFD6CBB6),
        label = Color(0xFFECE8D9),
        accent = Color(0xFFF5BA93),
        selection = Color(0xFFC2D989),
        unlit = Color(0xFF100E0B),
        edge = Color(0xFF736C57),
        face = Color(0xFF403D32),
        depressed = Color(0xFF636C48),
        pianoKey = Color(0xFFD6CBB6),
        velocity = VelocityRamp(Color(0xFFCD8566), Color(0xFFCC9849), Color(0xFFA5B646)),
        stepFlash = Color(0xFFE4FF90)
    )
}

private val HighNoon by lazy {
    SequencerPalette(
        body = Color(0xFF520C1C),
        panel = Color(0xFF731326),
        voice = Color(0xFF8B2030),
        voiceSelected = Color(0xFF391018),
        voiceOutline = Color(0xFFD66967),
        voiceLabel = Color(0xFFFFDCCD),
        label = Color(0xFFFFF6DA),
        accent = Color(0xFFFFC17D),
        selection = Color(0xFFFFF0B9),
        unlit = Color(0xFF510C17),
        edge = Color(0xFFD66967),
        face = Color(0xFF9C2334),
        depressed = Color(0xFFA8725E),
        pianoKey = Color(0xFFFFDCCD),
        velocity = VelocityRamp(Color(0xFFF87D77), Color(0xFFED943E), Color(0xFFDDA91E)),
        stepFlash = Color(0xFFFFFF96)
    )
}

private val Oracle by lazy {
    SequencerPalette(
        body = Color(0xFF120C28),
        panel = Color(0xFF25114B),
        voice = Color(0xFF341962),
        voiceSelected = Color(0xFF512172),
        voiceOutline = Color(0xFF8065AB),
        voiceLabel = Color(0xFFE2CDF3),
        label = Color(0xFFFFF3D9),
        accent = Color(0xFFFFD56C),
        selection = Color(0xFFFF92DC),
        unlit = Color(0xFF100721),
        edge = Color(0xFF8065AB),
        face = Color(0xFF402366),
        depressed = Color(0xFF7E4584),
        pianoKey = Color(0xFFE2CDF3),
        velocity = VelocityRamp(Color(0xFF9188FF), Color(0xFFEE76BA), Color(0xFFD0A429)),
        stepFlash = Color(0xFFFFF486)
    )
}

internal val Hilltop by lazy {
    SequencerPalette(
        body = Color(0xFF131922),
        panel = Color(0xFF212C39),
        voice = Color(0xFF2B3849),
        voiceSelected = Color(0xFF463B26),
        voiceOutline = Color(0xFF48586B),
        voiceLabel = Color(0xFFB4C0D2),
        label = Color(0xFFC4C8D4),
        accent = Color(0xFF88A8D1),
        selection = Color(0xFFEAB531),
        unlit = Color(0xFF090F18),
        edge = Color(0xFF50617A),
        face = Color(0xFF354255),
        depressed = Color(0xFF536681),
        pianoKey = Color(0xFFB9C6D9),
        velocity = VelocityRamp(Color(0xFFD77963), Color(0xFFDA942A), Color(0xFFD6A52F)),
        stepFlash = Color(0xFFFFF686)
    )
}

internal val Shore by lazy {
    SequencerPalette(
        body = Color(0xFF151515),
        panel = Color(0xFF28292C),
        voice = Color(0xFF343331),
        voiceSelected = Color(0xFF263B50),
        voiceOutline = Color(0xFF57524E),
        voiceLabel = Color(0xFFCBC1BC),
        label = Color(0xFFE1D4CB),
        accent = Color(0xFFFFBE96),
        selection = Color(0xFF89B8E6),
        unlit = Color(0xFF0D0E10),
        edge = Color(0xFF747B81),
        face = Color(0xFF424245),
        depressed = Color(0xFF475B70),
        pianoKey = Color(0xFFCFC5BD),
        velocity = VelocityRamp(Color(0xFF9783DF), Color(0xFF50A6E5), Color(0xFF38B7AB)),
        stepFlash = Color(0xFF88FFF1)
    )
}

internal val Afterglow by lazy {
    SequencerPalette(
        body = Color(0xFF101417),
        panel = Color(0xFF181D21),
        voice = Color(0xFF282D31),
        voiceSelected = Color(0xFF4E3C2B),
        voiceOutline = Color(0xFF576577),
        voiceLabel = Color(0xFFC5C7C3),
        label = Color(0xFFDCD6CC),
        accent = Color(0xFF9EC6E9),
        selection = Color(0xFFF7C473),
        unlit = Color(0xFF080C10),
        edge = Color(0xFF576577),
        face = Color(0xFF373E46),
        depressed = Color(0xFF776243),
        pianoKey = Color(0xFFC5C7C3),
        velocity = VelocityRamp(Color(0xFFD2718F), Color(0xFFEB8950), Color(0xFFD7A42E)),
        stepFlash = Color(0xFFFFF592)
    )
}

private val Meteor by lazy {
    SequencerPalette(
        body = Color(0xFF080E0D),
        panel = Color(0xFF101A19),
        voice = Color(0xFF192624),
        voiceSelected = Color(0xFF203C42),
        voiceOutline = Color(0xFF415B59),
        voiceLabel = Color(0xFFACC8C3),
        label = Color(0xFFE0EDF0),
        accent = Color(0xFFABECB3),
        selection = Color(0xFFA3D8FF),
        unlit = Color(0xFF030707),
        edge = Color(0xFF415B59),
        face = Color(0xFF253734),
        depressed = Color(0xFF4D687A),
        pianoKey = Color(0xFFACC8C3),
        velocity = VelocityRamp(Color(0xFF568ECF), Color(0xFF58AAC2), Color(0xFF74AFCF)),
        stepFlash = Color(0xFFA2FCFF)
    )
}

internal val Starlight by lazy {
    SequencerPalette(
        body = Color(0xFF091009),
        panel = Color(0xFF161F1A),
        voice = Color(0xFF202D26),
        voiceSelected = Color(0xFF2C3C2C),
        voiceOutline = Color(0xFF3D4E44),
        voiceLabel = Color(0xFFABC0BC),
        label = Color(0xFFD7ECB1),
        accent = Color(0xFF88DAD0),
        selection = Color(0xFFC6EAAD),
        unlit = Color(0xFF070D0C),
        edge = Color(0xFF506057),
        face = Color(0xFF303C36),
        depressed = Color(0xFF475D47),
        pianoKey = Color(0xFFA8B5A4),
        velocity = VelocityRamp(Color(0xFF39AAA3), Color(0xFF76B15F), Color(0xFFA1B447)),
        stepFlash = Color(0xFFDFFF75)
    )
}

private val CopperCove by lazy {
    SequencerPalette(
        body = Color(0xFF0D1624),
        panel = Color(0xFF15273A),
        voice = Color(0xFF1E3249),
        voiceSelected = Color(0xFF523626),
        voiceOutline = Color(0xFF506884),
        voiceLabel = Color(0xFFB8CDE0),
        label = Color(0xFFEDF4FE),
        accent = Color(0xFF88C9FF),
        selection = Color(0xFFFFAC73),
        unlit = Color(0xFF07111C),
        edge = Color(0xFF506884),
        face = Color(0xFF2D4159),
        depressed = Color(0xFF795953),
        pianoKey = Color(0xFFB8CDE0),
        velocity = VelocityRamp(Color(0xFF658EEA), Color(0xFFC693A5), Color(0xFFE39A40)),
        stepFlash = Color(0xFFFFF1B0)
    )
}

private val FlintLight by lazy {
    SequencerPalette(
        body = Color(0xFFC4BFB0),
        panel = Color(0xFFE1DFD0),
        voice = Color(0xFFE2E3CF),
        voiceSelected = Color(0xFFCACDB8),
        voiceOutline = Color(0xFF8D8D72),
        voiceLabel = Color(0xFF544D39),
        label = Color(0xFF312E20),
        accent = Color(0xFF934732),
        selection = Color(0xFF3C591F),
        unlit = Color(0xFF9EA977),
        edge = Color(0xFF8D8D72),
        face = Color(0xFFC2CB94),
        depressed = Color(0xFFD0D2BE),
        pianoKey = Color(0xFFE2E3CF),
        velocity = VelocityRamp(Color(0xFF826134), Color(0xFF43582B), Color(0xFF102F27)),
        stepFlash = Color(0xFFE4FF90),
        controls = LightControls(
            steps = FourColors(Color(0xFFC2CB94), Color(0xFFE9BB92), Color(0xFFB1C6AF), Color(0xFFDEC997)),
            buttons = FourColors(Color(0xFFAEB883), Color(0xFFD8A883), Color(0xFF9FB39B), Color(0xFFCFB487)),
            selected = Color(0xFF3C591F),
            dial = Color(0xFFAEB883)
        )
    )
}

private val CalderaLight by lazy {
    SequencerPalette(
        body = Color(0xFFD78963),
        panel = Color(0xFFECAD77),
        voice = Color(0xFFF5CCA3),
        voiceSelected = Color(0xFFDFB591),
        voiceOutline = Color(0xFFA96E4A),
        voiceLabel = Color(0xFF512215),
        label = Color(0xFF321817),
        accent = Color(0xFF7C2330),
        selection = Color(0xFF792328),
        unlit = Color(0xFF280D1B),
        edge = Color(0xFFA96E4A),
        face = Color(0xFFECAD77),
        depressed = Color(0xFFE5BB96),
        pianoKey = Color(0xFFF5CCA3),
        velocity = VelocityRamp(Color(0xFFF97C5C), Color(0xFFF09832), Color(0xFFE0A91B)),
        stepFlash = Color(0xFFFFFE91),
        pageOutline = Color(0xFFFFFEB4),
        controls = LightControls(
            steps = FourColors(Color(0xFF491C28), Color(0xFF631E29), Color(0xFF48202A), Color(0xFF643121)),
            buttons = FourColors(Color(0xFFE88652), Color(0xFFF2C558), Color(0xFF9DCFC0), Color(0xFFFB9968)),
            selected = Color(0xFF832623),
            dial = Color(0xFFF2C558)
        )
    )
}

private val RegattaLight by lazy {
    SequencerPalette(
        body = Color(0xFF78B9D2),
        panel = Color(0xFF98D7E8),
        voice = Color(0xFFBFEBEA),
        voiceSelected = Color(0xFFA9D2D8),
        voiceOutline = Color(0xFF5A86AC),
        voiceLabel = Color(0xFF142E4B),
        label = Color(0xFF102849),
        accent = Color(0xFF992C08),
        selection = Color(0xFF083B89),
        unlit = Color(0xFF071738),
        edge = Color(0xFF5A86AC),
        face = Color(0xFF98D7E8),
        depressed = Color(0xFFAFD8DD),
        pianoKey = Color(0xFFBFEBEA),
        velocity = VelocityRamp(Color(0xFF42A4D9), Color(0xFFCD9961), Color(0xFFDDAA28)),
        stepFlash = Color(0xFFFFFEAD),
        pageOutline = Color(0xFFFFFCD3),
        controls = LightControls(
            steps = FourColors(Color(0xFF14478B), Color(0xFF0C3272), Color(0xFF154880), Color(0xFF102E62)),
            buttons = FourColors(Color(0xFFF7984E), Color(0xFFF2CB45), Color(0xFF55CFBD), Color(0xFFFF945C)),
            selected = Color(0xFF003E89),
            dial = Color(0xFFF2CB45)
        )
    )
}

private val OracleLight by lazy {
    SequencerPalette(
        body = Color(0xFFBBC1DB),
        panel = Color(0xFFDDE4F9),
        voice = Color(0xFFDDDCF9),
        voiceSelected = Color(0xFFC7C4EC),
        voiceOutline = Color(0xFF898EB6),
        voiceLabel = Color(0xFF423C65),
        label = Color(0xFF2A2347),
        accent = Color(0xFF9D421E),
        selection = Color(0xFF5735BB),
        unlit = Color(0xFF9889DA),
        edge = Color(0xFF898EB6),
        face = Color(0xFFB4A8EC),
        depressed = Color(0xFFCDCAEF),
        pianoKey = Color(0xFFDDDCF9),
        velocity = VelocityRamp(Color(0xFF6E4AA6), Color(0xFF5C2B91), Color(0xFF21144E)),
        stepFlash = Color(0xFFFFF486),
        controls = LightControls(
            steps = FourColors(Color(0xFFB4A8EC), Color(0xFFEBA4CC), Color(0xFFAABEE8), Color(0xFFF2CB87)),
            buttons = FourColors(Color(0xFFA496E2), Color(0xFFDC94B5), Color(0xFF9BAADE), Color(0xFFE1B678)),
            selected = Color(0xFF5735BB),
            dial = Color(0xFFA496E2)
        )
    )
}

private val HilltopLight by lazy {
    SequencerPalette(
        body = Color(0xFFB2C4DB),
        panel = Color(0xFFD9E4F6),
        voice = Color(0xFFD7E4F7),
        voiceSelected = Color(0xFFC7CCDB),
        voiceOutline = Color(0xFF8298B8),
        voiceLabel = Color(0xFF3D4E6A),
        label = Color(0xFF1A2940),
        accent = Color(0xFF275298),
        selection = Color(0xFF804605),
        unlit = Color(0xFF090F18),
        edge = Color(0xFF8298B8),
        face = Color(0xFFD9E4F6),
        depressed = Color(0xFFCBD2E2),
        pianoKey = Color(0xFFD7E4F7),
        velocity = Hilltop.velocity,
        stepFlash = Hilltop.stepFlash,
        pageOutline = Color(0xFFFFE380),
        controls = LightControls(
            steps = FourColors(Color(0xFF354255), Color(0xFF323F51), Color(0xFF354255), Color(0xFF323F51)),
            buttons = FourColors(Color(0xFF2B3849), Color(0xFF354255), Color(0xFF212C39), Color(0xFF463B26)),
            selected = Color(0xFFEAB531),
            dial = Color(0xFF2B3849)
        )
    )
}

private val ShoreLight by lazy {
    SequencerPalette(
        body = Color(0xFFCEBFAE),
        panel = Color(0xFFEDE2D6),
        voice = Color(0xFFE0E6E5),
        voiceSelected = Color(0xFFC7CFD5),
        voiceOutline = Color(0xFF9F8E7F),
        voiceLabel = Color(0xFF574839),
        label = Color(0xFF282E33),
        accent = Color(0xFF994424),
        selection = Color(0xFF135990),
        unlit = Color(0xFF0D0E10),
        edge = Color(0xFF9F8E7F),
        face = Color(0xFFEDE2D6),
        depressed = Color(0xFFCDD5D9),
        pianoKey = Color(0xFFE0E6E5),
        velocity = Shore.velocity,
        stepFlash = Shore.stepFlash,
        pageOutline = Color(0xFF74EDD9),
        controls = LightControls(
            steps = FourColors(Color(0xFF424245), Color(0xFF3E3F42), Color(0xFF424245), Color(0xFF3E3F42)),
            buttons = FourColors(Color(0xFF343331), Color(0xFF424245), Color(0xFF28292C), Color(0xFF263B50)),
            selected = Color(0xFF89B8E6),
            dial = Color(0xFF343331)
        )
    )
}

private val AfterglowLight by lazy {
    SequencerPalette(
        body = Color(0xFFCABEBF),
        panel = Color(0xFFE6DEDE),
        voice = Color(0xFFF6DCCF),
        voiceSelected = Color(0xFFE3C5B8),
        voiceOutline = Color(0xFFA49191),
        voiceLabel = Color(0xFF594955),
        label = Color(0xFF372331),
        accent = Color(0xFF544B88),
        selection = Color(0xFF933E20),
        unlit = Color(0xFF080C10),
        edge = Color(0xFFA49191),
        face = Color(0xFFE6DEDE),
        depressed = Color(0xFFE8CBBE),
        pianoKey = Color(0xFFF6DCCF),
        velocity = Afterglow.velocity,
        stepFlash = Afterglow.stepFlash,
        pageOutline = Color(0xFFFFE98D),
        controls = LightControls(
            steps = FourColors(Color(0xFF373E46), Color(0xFF333A41), Color(0xFF373E46), Color(0xFF333A41)),
            buttons = FourColors(Color(0xFF282D31), Color(0xFF373E46), Color(0xFF181D21), Color(0xFF4E3C2B)),
            selected = Color(0xFFF7C473),
            dial = Color(0xFF282D31)
        )
    )
}

private val MeteorLight by lazy {
    SequencerPalette(
        body = Color(0xFFA4B7C7),
        panel = Color(0xFFD2E2EB),
        voice = Color(0xFFD2E7F2),
        voiceSelected = Color(0xFFBACFE0),
        voiceOutline = Color(0xFF7890A2),
        voiceLabel = Color(0xFF384856),
        label = Color(0xFF1D2838),
        accent = Color(0xFF156243),
        selection = Color(0xFF174590),
        unlit = Color(0xFF82A5C9),
        edge = Color(0xFF7890A2),
        face = Color(0xFFA3C9E6),
        depressed = Color(0xFFC0D5E4),
        pianoKey = Color(0xFFD2E7F2),
        velocity = VelocityRamp(Color(0xFF006C69), Color(0xFF173E74), Color(0xFF0E1749)),
        stepFlash = Color(0xFFA2FCFF),
        controls = LightControls(
            steps = FourColors(Color(0xFFA3C9E6), Color(0xFFA3C9E6), Color(0xFFA3C9E6), Color(0xFFA3C9E6)),
            buttons = FourColors(Color(0xFF98BCDC), Color(0xFF8DB1D2), Color(0xFF9DC2E1), Color(0xFF91B5D6)),
            selected = Color(0xFF174590),
            dial = Color(0xFF98BCDC)
        )
    )
}

private val StarlightLight by lazy {
    SequencerPalette(
        body = Color(0xFFB7CCB8),
        panel = Color(0xFFDDECE0),
        voice = Color(0xFFD9E9D7),
        voiceSelected = Color(0xFFC1D2BF),
        voiceOutline = Color(0xFF799984),
        voiceLabel = Color(0xFF39513D),
        label = Color(0xFF203326),
        accent = Color(0xFF176261),
        selection = Color(0xFF315A1E),
        unlit = Color(0xFF80A985),
        edge = Color(0xFF799984),
        face = Color(0xFF9ECAA6),
        depressed = Color(0xFFC8D8C5),
        pianoKey = Color(0xFFD9E9D7),
        velocity = VelocityRamp(Color(0xFF12745C), Color(0xFF215929), Color(0xFF0C3221)),
        stepFlash = Color(0xFFDFFF75),
        controls = LightControls(
            steps = FourColors(Color(0xFF9ECAA6), Color(0xFF8DD3C3), Color(0xFFCDD789), Color(0xFFA6C9A1)),
            buttons = FourColors(Color(0xFF8DB793), Color(0xFF7DC0B2), Color(0xFFB7C27A), Color(0xFF93B795)),
            selected = Color(0xFF315A1E),
            dial = Color(0xFF8DB793)
        )
    )
}

private val HighNoonLight by lazy {
    SequencerPalette(
        body = Color(0xFFD3C3B4),
        panel = Color(0xFFE9DCD1),
        voice = Color(0xFFF4DCC6),
        voiceSelected = Color(0xFFE1C3B0),
        voiceOutline = Color(0xFF978377),
        voiceLabel = Color(0xFF554238),
        label = Color(0xFF30232A),
        accent = Color(0xFF81402D),
        selection = Color(0xFF911432),
        unlit = Color(0xFF510C17),
        edge = Color(0xFF978377),
        face = Color(0xFFE9DCD1),
        depressed = Color(0xFFE6CAB6),
        pianoKey = Color(0xFFF4DCC6),
        velocity = HighNoon.velocity,
        stepFlash = HighNoon.stepFlash,
        pageOutline = Color(0xFFFFFDA8),
        controls = LightControls(
            steps = FourColors(Color(0xFF9C2334), Color(0xFF962132), Color(0xFF9C2334), Color(0xFF962132)),
            buttons = FourColors(Color(0xFF8B2030), Color(0xFF9C2334), Color(0xFF731326), Color(0xFF391018)),
            selected = Color(0xFFFFF0B9),
            dial = Color(0xFF8B2030)
        )
    )
}

private val CopperCoveLight by lazy {
    SequencerPalette(
        body = Color(0xFFB4C7D6),
        panel = Color(0xFFD8E6EF),
        voice = Color(0xFFD4E3F4),
        voiceSelected = Color(0xFFC8CBD8),
        voiceOutline = Color(0xFF7692AB),
        voiceLabel = Color(0xFF354A5E),
        label = Color(0xFF142742),
        accent = Color(0xFF155390),
        selection = Color(0xFF993D11),
        unlit = Color(0xFF07111C),
        edge = Color(0xFF7692AB),
        face = Color(0xFFD8E6EF),
        depressed = Color(0xFFCBD1E0),
        pianoKey = Color(0xFFD4E3F4),
        velocity = CopperCove.velocity,
        stepFlash = CopperCove.stepFlash,
        pageOutline = Color(0xFFFFCD83),
        controls = LightControls(
            steps = FourColors(Color(0xFF2D4159), Color(0xFF2A3D55), Color(0xFF2D4159), Color(0xFF2A3D55)),
            buttons = FourColors(Color(0xFF1E3249), Color(0xFF2D4159), Color(0xFF15273A), Color(0xFF523626)),
            selected = Color(0xFFFFAC73),
            dial = Color(0xFF1E3249)
        )
    )
}
