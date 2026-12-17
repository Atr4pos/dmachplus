package atrapos.dmach.data

data class PresetInfo(
    val title: String,
    val tempo: Tempo,
    val swing: Swing,
    val bank: String = atrapos.dmach.db.PatchBank.USER
)
