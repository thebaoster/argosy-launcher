package com.nendo.argosy.data.frontend

import java.io.File

/**
 * One game as ES-DE lists it: the [system] folder it sits under in the ROM directory, the
 * [subfolders] between that folder and the entry, and the [mediaName] ES-DE gives its media files.
 */
data class EsdeEntry(
    val system: String,
    val subfolders: List<String>,
    val mediaName: String
)

/**
 * The `downloaded_media/<system>/<folder>` ES-DE reads each kind of image from.
 */
enum class EsdeMediaType(val folder: String) {
    COVERS("covers"),
    SCREENSHOTS("screenshots")
}

enum class EsdeCoverFormat(val extension: String) {
    PNG("png"),
    JPEG("jpg"),
    WEBP("webp")
}

/**
 * ES-DE's media naming, as `FileData::getMediafilePath` and `Utils::FileSystem::getStem` resolve it:
 * `<media>/<system>/covers/<subfolders>/<name>.<png|jpg|webp>`, where a file's name loses its last
 * extension and a directory keeps its full name. A directory whose name carries an extension is
 * listed by ES-DE as a single game ("directories interpreted as files"), and a launch file inside a
 * `<title>.m3u` folder takes the folder's name.
 */
object EsdeMediaLayout {
    val COVERS_FOLDER = EsdeMediaType.COVERS.folder
    private const val ESDE_FOLDER = "ES-DE"
    private const val MEDIA_FOLDER = "downloaded_media"
    private const val GAMELISTS_FOLDER = "gamelists"
    private const val PLAYLIST_EXTENSION = ".m3u"

    private val emulatedVolume = Regex("^(/storage/emulated/\\d+)(/.*)?$")
    private val namedVolume = Regex("^(/storage/[^/]+)(/.*)?$")
    private val nonVolumeNames = setOf("emulated", "self")

    val imageExtensions: List<String> = EsdeCoverFormat.entries.map { it.extension }

    fun entryFor(systemRoot: File, launchPath: File): EsdeEntry? {
        val (root, segments) = entrySegments(systemRoot, launchPath) ?: return null
        val entry = File(root, segments.joinToString("/"))
        val mediaName = if (entry.isDirectory) entry.name else entry.name.substringBeforeLast('.')
        if (mediaName.isEmpty()) return null
        return EsdeEntry(root.name, segments.dropLast(1), mediaName)
    }

    /**
     * The path of the file or directory ES-DE lists for [launchPath], relative to [systemRoot]
     * in the `./` form ES-DE's gamelist uses, or null when [launchPath] is not under it.
     */
    fun gamelistPathFor(systemRoot: File, launchPath: File): String? =
        entrySegments(systemRoot, launchPath)?.second?.joinToString("/", prefix = "./")

    fun mediaDir(mediaDir: File, entry: EsdeEntry, type: EsdeMediaType): File =
        entry.subfolders.fold(File(File(mediaDir, entry.system), type.folder)) { dir, name -> File(dir, name) }

    fun mediaFile(mediaDir: File, entry: EsdeEntry, type: EsdeMediaType, format: EsdeCoverFormat): File =
        File(mediaDir(mediaDir, entry, type), "${entry.mediaName}.${format.extension}")

    /**
     * Every image ES-DE could pick as [entry]'s [type] image, whatever its letter case.
     */
    fun existingMedia(mediaDir: File, entry: EsdeEntry, type: EsdeMediaType): List<File> {
        val names = imageExtensions.map { "${entry.mediaName}.$it" }
        return mediaDir(mediaDir, entry, type)
            .listFiles { file -> file.isFile && names.any { file.name.equals(it, ignoreCase = true) } }
            ?.toList()
            .orEmpty()
    }

    fun coverDir(mediaDir: File, entry: EsdeEntry): File = mediaDir(mediaDir, entry, EsdeMediaType.COVERS)

    fun coverFile(mediaDir: File, entry: EsdeEntry, format: EsdeCoverFormat): File =
        mediaFile(mediaDir, entry, EsdeMediaType.COVERS, format)

    /**
     * Every image ES-DE could pick as [entry]'s cover, whatever its letter case.
     */
    fun existingCovers(mediaDir: File, entry: EsdeEntry): List<File> =
        existingMedia(mediaDir, entry, EsdeMediaType.COVERS)

    /**
     * `<volume>/ES-DE`, the folder holding ES-DE's `gamelists`, when [mediaDir] is its default
     * `downloaded_media` and that folder exists; null for a media folder moved elsewhere.
     */
    fun esdeHomeFor(mediaDir: File): File? {
        val home = mediaDir.absoluteFile.parentFile ?: return null
        return home.takeIf { mediaDir.name == MEDIA_FOLDER && File(it, GAMELISTS_FOLDER).isDirectory }
    }

    /**
     * The root and the path segments, from the system folder down, of the entry ES-DE lists for
     * [launchPath]: the launch file itself, or the directory that ES-DE reads as one game.
     */
    private fun entrySegments(systemRoot: File, launchPath: File): Pair<File, List<String>>? {
        val root = systemRoot.absoluteFile.normalize()
        val target = launchPath.absoluteFile.normalize()
        if (target == root || !target.startsWith(root)) return null
        val segments = target.relativeTo(root).invariantSeparatorsPath.split('/').filter { it.isNotEmpty() }
        if (segments.isEmpty()) return null
        val entryDepth = (1 until segments.size)
            .firstOrNull { depth -> isDirectoryAsFile(File(root, segments.take(depth).joinToString("/"))) }
            ?: segments.size
        return root to segments.take(entryDepth)
    }

    /**
     * `<volume>/ES-DE/downloaded_media` for the storage volume holding [romRoot], or null when
     * [romRoot] is not under `/storage`.
     */
    fun defaultMediaDir(romRoot: String?): String? {
        val path = romRoot?.trimEnd('/')?.takeIf { it.isNotEmpty() } ?: return null
        val volume = emulatedVolume.find(path)?.groupValues?.get(1)
            ?: namedVolume.find(path)?.groupValues?.get(1)
                ?.takeUnless { it.substringAfterLast('/') in nonVolumeNames }
            ?: return null
        return "$volume/$ESDE_FOLDER/$MEDIA_FOLDER"
    }

    fun formatOf(header: ByteArray): EsdeCoverFormat? = when {
        header.startsWith(0x89, 0x50, 0x4E, 0x47) -> EsdeCoverFormat.PNG
        header.startsWith(0xFF, 0xD8, 0xFF) -> EsdeCoverFormat.JPEG
        header.size >= 12 && header.startsWith(0x52, 0x49, 0x46, 0x46) &&
            header.copyOfRange(8, 12).contentEquals("WEBP".toByteArray()) -> EsdeCoverFormat.WEBP
        else -> null
    }

    private fun isDirectoryAsFile(dir: File): Boolean =
        dir.isDirectory && dir.name.contains('.') &&
            (dir.name.endsWith(PLAYLIST_EXTENSION, ignoreCase = true) || File(dir, dir.name).isFile)

    private fun ByteArray.startsWith(vararg bytes: Int): Boolean =
        size >= bytes.size && bytes.indices.all { this[it] == bytes[it].toByte() }
}
