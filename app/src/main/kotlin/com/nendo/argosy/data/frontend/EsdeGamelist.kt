package com.nendo.argosy.data.frontend

import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.InputSource
import java.io.File
import java.io.StringReader
import java.io.StringWriter
import java.util.Locale
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.OutputKeys
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult

/**
 * The metadata ES-DE shows for a game, in the units its gamelist stores: [rating] from 0 to 1,
 * [releaseYear] as a year.
 */
data class EsdeGameInfo(
    val name: String,
    val description: String? = null,
    val rating: Float? = null,
    val releaseYear: Int? = null,
    val developer: String? = null,
    val publisher: String? = null,
    val genre: String? = null,
    val players: String? = null
)

enum class EsdeGamelistKind(val tag: String) {
    GAME("game"),
    FOLDER("folder")
}

/**
 * One `<game>` or `<folder>` node: [path] relative to the system's ROM folder (`./` form), and for
 * a folder the [folderLink] ES-DE launches when the folder is selected, relative to the folder.
 */
data class EsdeGamelistEntry(
    val kind: EsdeGamelistKind,
    val path: String,
    val info: EsdeGameInfo,
    val folderLink: String? = null
)

/**
 * Reads and edits ES-DE's `gamelists/<system>/gamelist.xml`. Only adds entries that are missing
 * and only removes the ones it is told to, leaving every other node and its formatting as found.
 *
 * ES-DE's file is not a single-rooted XML document: a system with a chosen alternative emulator
 * has an `<alternativeEmulator>` element beside `<gameList>`. The file is therefore parsed inside a
 * wrapper element that is stripped again on write, so those siblings survive untouched.
 */
object EsdeGamelistFile {
    private const val ROOT = "gameList"
    private const val WRAPPER = "argosy-esde-gamelist"
    private const val DECLARATION = "<?xml version=\"1.0\"?>"
    private const val CRLF_KEY = "argosy.crlf"
    private const val DECLARATION_KEY = "argosy.declaration"
    private const val PATH = "path"
    private const val ENTRY_INDENT = "\n\t"
    private const val FIELD_INDENT = "\n\t\t"

    fun gamelistFile(esdeHome: File, system: String): File =
        File(File(File(esdeHome, "gamelists"), system), "gamelist.xml")

    /**
     * Adds every entry in [entries] whose kind and path are not listed yet. Returns the paths it
     * added; an empty list means the file was left untouched.
     */
    fun addMissing(file: File, entries: List<EsdeGamelistEntry>): List<String> {
        val document = if (file.isFile) parse(file) else newDocument()
        val root = gameList(document)
        val listed = listedPaths(root)
        val missing = entries
            .filter { (it.kind to normalize(it.path)) !in listed }
            .distinctBy { it.kind to normalize(it.path) }
        if (missing.isEmpty()) return emptyList()

        val closing = trailingWhitespace(root)
        missing.forEach { entry ->
            root.insertBefore(document.createTextNode(ENTRY_INDENT), closing)
            root.insertBefore(entryElement(document, entry), closing)
        }
        if (closing == null) root.appendChild(document.createTextNode("\n"))
        write(document, file)
        return missing.map { it.path }
    }

    /**
     * Removes the `<game>` and `<folder>` nodes whose path is in [paths], with the line they sat
     * on. Returns how many it removed.
     */
    fun remove(file: File, paths: Collection<String>): Int {
        if (!file.isFile) return 0
        val targets = paths.map(::normalize).toSet()
        val document = parse(file)
        val root = gameList(document)
        val doomed = childElements(root).filter { element ->
            element.tagName in ENTRY_TAGS && normalize(childText(element, PATH)) in targets
        }
        doomed.forEach { element ->
            val before = element.previousSibling
            if (before != null && before.nodeType == Node.TEXT_NODE && before.nodeValue.isBlank()) {
                root.removeChild(before)
            }
            root.removeChild(element)
        }
        if (doomed.isNotEmpty()) write(document, file)
        return doomed.size
    }

    fun listedPaths(file: File): Set<Pair<EsdeGamelistKind, String>> =
        if (file.isFile) listedPaths(gameList(parse(file))) else emptySet()

    /**
     * ES-DE's form of a ROM-relative path: forward slashes, `./` prefix.
     */
    fun normalize(path: String?): String {
        val clean = path.orEmpty().trim().replace('\\', '/')
        return if (clean.startsWith("./") || clean.startsWith("/")) clean else "./$clean"
    }

    fun ratingText(rating: Float): String =
        String.format(Locale.ROOT, "%.2f", rating.coerceIn(0f, 1f))

    fun releaseDateText(year: Int): String = String.format(Locale.ROOT, "%04d0101T000000", year)

    private fun entryElement(document: Document, entry: EsdeGamelistEntry): Element {
        val element = document.createElement(entry.kind.tag)
        val info = entry.info
        val fields = listOf(
            PATH to normalize(entry.path),
            "name" to info.name,
            "desc" to info.description,
            "rating" to info.rating?.let(::ratingText),
            "releasedate" to info.releaseYear?.let(::releaseDateText),
            "developer" to info.developer,
            "publisher" to info.publisher,
            "genre" to info.genre,
            "players" to info.players,
            "folderlink" to entry.folderLink.takeIf { entry.kind == EsdeGamelistKind.FOLDER }
        )
        fields.forEach { (tag, value) ->
            if (value.isNullOrBlank()) return@forEach
            element.appendChild(document.createTextNode(FIELD_INDENT))
            element.appendChild(document.createElement(tag).apply { textContent = value })
        }
        element.appendChild(document.createTextNode(ENTRY_INDENT))
        return element
    }

    private fun listedPaths(root: Element): Set<Pair<EsdeGamelistKind, String>> =
        childElements(root).mapNotNull { element ->
            val kind = EsdeGamelistKind.entries.firstOrNull { it.tag == element.tagName } ?: return@mapNotNull null
            kind to normalize(childText(element, PATH))
        }.toSet()

    /**
     * The whitespace before `</gameList>`, so new entries go above the closing tag's line.
     */
    private fun trailingWhitespace(root: Element): Node? =
        root.lastChild?.takeIf { it.nodeType == Node.TEXT_NODE && it.nodeValue.isBlank() }

    private fun childElements(parent: Element): List<Element> {
        val nodes = parent.childNodes
        return (0 until nodes.length).mapNotNull { nodes.item(it) as? Element }
    }

    private fun childText(parent: Element, tag: String): String? =
        childElements(parent).firstOrNull { it.tagName == tag }?.textContent

    /**
     * The `<gameList>` element, added at the end of the file when it has none yet.
     */
    private fun gameList(document: Document): Element {
        val wrapper = document.documentElement
        childElements(wrapper).firstOrNull { it.tagName == ROOT }?.let { return it }
        val list = document.createElement(ROOT)
        wrapper.appendChild(list)
        wrapper.appendChild(document.createTextNode("\n"))
        return list
    }

    private fun parse(file: File): Document {
        val text = file.readText(Charsets.UTF_8).removePrefix("\uFEFF")
        val content = text.trimStart()
        val declaration = if (content.startsWith("<?xml")) content.substringBefore("?>") + "?>" else ""
        val body = content.removePrefix(declaration)
        val document = builderFactory().newDocumentBuilder()
            .parse(InputSource(StringReader("<$WRAPPER>$body</$WRAPPER>")))
        document.setUserData(CRLF_KEY, text.contains("\r\n"), null)
        document.setUserData(DECLARATION_KEY, declaration, null)
        return document
    }

    private fun newDocument(): Document = builderFactory().newDocumentBuilder().newDocument().apply {
        appendChild(createElement(WRAPPER).apply { appendChild(createTextNode("\n")) })
    }

    private fun builderFactory(): DocumentBuilderFactory = DocumentBuilderFactory.newInstance().apply {
        isExpandEntityReferences = false
        runCatching { setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true) }
        runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
    }

    /**
     * Writes through a sibling temp file and a rename, so ES-DE never reads a half-written list.
     */
    private fun write(document: Document, file: File) {
        val dir = file.absoluteFile.parentFile
        if (!dir.isDirectory && !dir.mkdirs()) throw java.io.IOException("Cannot create ${dir.path}")
        val staged = File(dir, ".${file.name}.argosy")
        val transformer = TransformerFactory.newInstance().newTransformer().apply {
            setOutputProperty(OutputKeys.ENCODING, "UTF-8")
            setOutputProperty(OutputKeys.INDENT, "no")
            setOutputProperty(OutputKeys.OMIT_XML_DECLARATION, "yes")
        }
        val wrapped = StringWriter().also { transformer.transform(DOMSource(document), StreamResult(it)) }.toString()
        // XML parsing turns every line break into \n and some serializers write the platform
        // separator back, so line breaks are rebuilt in the file's own style: \r\n when it had
        // them (a gamelist copied from a PC), else the \n ES-DE writes on Android.
        val body = wrapped.replace("\r\n", "\n").removePrefix("<$WRAPPER>").removeSuffix("</$WRAPPER>")
        // A file keeps its own XML declaration, or none if it had none; a new file gets ES-DE's.
        val text = ((document.getUserData(DECLARATION_KEY) as? String) ?: DECLARATION) + body
        val crlf = document.getUserData(CRLF_KEY) == true
        staged.writeText(if (crlf) text.replace("\n", "\r\n") else text, Charsets.UTF_8)
        if (file.exists() && !file.delete()) {
            staged.delete()
            throw java.io.IOException("Cannot replace ${file.path}")
        }
        if (!staged.renameTo(file)) {
            staged.copyTo(file, overwrite = true)
            staged.delete()
        }
    }

    private val ENTRY_TAGS = EsdeGamelistKind.entries.map { it.tag }.toSet()
}
