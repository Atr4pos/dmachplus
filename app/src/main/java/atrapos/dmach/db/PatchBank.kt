package atrapos.dmach.db

object PatchBank {
    const val FACTORY = "Factory"
    const val USER = "User"

    // Load and delete still use exact stored keys, including legacy whitespace.
    internal fun isReservedSaveTitle(title: String, bank: String): Boolean =
        bank == USER && title.trim().let { it == "init" || it == "Untitled" }

    internal fun saveTitle(title: String, bank: String): String {
        if (bank != USER) return title
        val name = title.trim()
        require(name.isNotEmpty() && !isReservedSaveTitle(name, bank))
        return name
    }
}
