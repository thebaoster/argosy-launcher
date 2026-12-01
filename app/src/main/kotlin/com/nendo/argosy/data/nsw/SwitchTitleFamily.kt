package com.nendo.argosy.data.nsw

/**
 * One RomM file that may belong to a Switch game's family.
 */
data class SwitchAddonCandidate(
    val romId: Long,
    val fileId: Long,
    val fileName: String,
    val filePath: String,
    val sizeBytes: Long
)

/**
 * The add-ons chosen for one base game: its newest update, if any, and every DLC file.
 */
data class SwitchFamily(
    val update: SwitchAddonCandidate?,
    val dlc: List<SwitchAddonCandidate>
) {
    val files: List<SwitchAddonCandidate> get() = listOfNotNull(update) + dlc
}

/**
 * A library entry as the family rules see it: its game id, the platform it is listed under and
 * the server file name that carries its title id.
 */
data class SwitchLibraryEntry(
    val gameId: Long,
    val platformId: Long,
    val fileName: String
)

/**
 * Switch title id arithmetic on dump file names such as `Game [0100A3D008C5C000][v0].nsp`.
 * A base id ends in `000`, its update is the base plus `0x800`, and its DLC share the base's
 * first twelve hex digits with the thirteenth one higher (the base plus `0x1000`, plus a DLC
 * index in the last three digits).
 */
object SwitchTitleFamily {

    const val SEARCH_PREFIX_LENGTH = 12

    private val TITLE_ID = Regex("\\[([0-9A-Fa-f]{16})]")
    private val VERSION = Regex("\\[v(\\d+)]", RegexOption.IGNORE_CASE)
    private val CONTENT_EXTENSIONS = setOf("nsp", "nsz", "xci", "xcz")
    private const val PREFERRED_EXTENSION = "nsz"

    private const val INDEX_MASK = 0xFFFUL
    private const val UPDATE_OFFSET = 0x800UL
    private const val DLC_OFFSET = 0x1000UL

    fun titleIdOf(fileName: String): ULong? =
        TITLE_ID.find(fileName)?.groupValues?.get(1)?.toULongOrNull(16)

    fun versionOf(fileName: String): Long =
        VERSION.find(fileName)?.groupValues?.get(1)?.toLongOrNull() ?: 0L

    fun isBaseId(titleId: ULong): Boolean = (titleId and INDEX_MASK) == 0UL

    fun isUpdateOf(baseId: ULong, titleId: ULong): Boolean = titleId == baseId + UPDATE_OFFSET

    fun isDlcOf(baseId: ULong, titleId: ULong): Boolean =
        (titleId and INDEX_MASK.inv()) == baseId + DLC_OFFSET

    fun isContentFile(fileName: String): Boolean =
        fileName.substringAfterLast('.', "").lowercase() in CONTENT_EXTENSIONS

    /**
     * The base title id named by [fileName], or null when it names no title id or an update or DLC.
     */
    fun baseIdOf(fileName: String?): ULong? =
        fileName?.let(::titleIdOf)?.takeIf(::isBaseId)

    fun format(titleId: ULong): String = titleId.toString(16).padStart(16, '0').uppercase()

    /**
     * The leading hex digits every member of [baseId]'s family shares, for a server-side search.
     */
    fun searchPrefix(baseId: ULong): String = format(baseId).take(SEARCH_PREFIX_LENGTH)

    /**
     * [baseId]'s newest update and all of its DLC among [candidates]. Of several updates with the
     * same version one is kept: `.nsz` first, then the shortest name. DLC files are all kept, even
     * several under one title id; only a file listed twice with the same name and size is dropped.
     */
    fun select(baseId: ULong, candidates: List<SwitchAddonCandidate>): SwitchFamily {
        val members = candidates
            .distinctBy { it.fileId }
            .filter { isContentFile(it.fileName) }
            .mapNotNull { candidate -> titleIdOf(candidate.fileName)?.let { candidate to it } }

        val update = members
            .filter { (_, id) -> isUpdateOf(baseId, id) }
            .map { it.first }
            .minWithOrNull(
                compareByDescending<SwitchAddonCandidate> { versionOf(it.fileName) }
                    .thenBy { extensionRank(it.fileName) }
                    .thenBy { it.fileName.length }
                    .thenBy { it.fileName }
                    .thenBy { it.fileId }
            )

        val dlc = members
            .filter { (_, id) -> isDlcOf(baseId, id) }
            .map { it.first }
            .distinctBy { it.fileName.lowercase() to it.sizeBytes }
            .sortedWith(
                compareBy<SwitchAddonCandidate, String>(String.CASE_INSENSITIVE_ORDER) { it.fileName }
                    .thenBy { it.fileId }
            )

        return SwitchFamily(update, dlc)
    }

    /**
     * Game ids of [entries] that are an update or DLC of a base listed on the same platform. An
     * entry whose own id is a base id is never one of them.
     */
    fun addonGameIds(entries: List<SwitchLibraryEntry>): Set<Long> {
        val result = HashSet<Long>()
        entries.groupBy { it.platformId }.values.forEach { platformEntries ->
            val withIds = platformEntries.mapNotNull { entry -> titleIdOf(entry.fileName)?.let { entry to it } }
            val bases = withIds.mapNotNullTo(HashSet()) { (_, id) -> id.takeIf(::isBaseId) }
            withIds.forEach { (entry, id) ->
                if (!isBaseId(id) && basesFor(id).any { it in bases }) result += entry.gameId
            }
        }
        return result
    }

    private fun basesFor(titleId: ULong): List<ULong> {
        val withoutIndex = titleId and INDEX_MASK.inv()
        return listOfNotNull(
            withoutIndex.takeIf { (titleId and INDEX_MASK) == UPDATE_OFFSET },
            withoutIndex.takeIf { it >= DLC_OFFSET }?.minus(DLC_OFFSET)
        )
    }

    private fun extensionRank(fileName: String): Int =
        if (fileName.substringAfterLast('.', "").equals(PREFERRED_EXTENSION, ignoreCase = true)) 0 else 1
}
