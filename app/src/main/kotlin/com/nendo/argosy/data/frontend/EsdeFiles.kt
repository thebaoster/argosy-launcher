package com.nendo.argosy.data.frontend

import java.io.File
import java.io.IOException

/**
 * File steps shared by the ES-DE writers: images are staged next to their target and moved in
 * whole, so ES-DE never shows a half-written file.
 */
internal object EsdeFiles {
    private const val HEADER_BYTES = 12

    fun ensureDir(dir: File): Boolean = (dir.isDirectory || dir.mkdirs()) && dir.canWrite()

    fun readHeader(file: File): ByteArray =
        file.inputStream().use { input -> ByteArray(HEADER_BYTES).let { it.copyOf(input.read(it).coerceAtLeast(0)) } }

    fun stagedFor(target: File): File = File(target.parentFile, ".${target.name}.argosy")

    /**
     * Replaces [target] with [staged]. False when the move fails; [staged] is then still there.
     */
    fun moveInto(staged: File, target: File): Boolean {
        if (target.exists() && !target.delete()) return false
        if (staged.renameTo(target)) return true
        return try {
            staged.copyTo(target, overwrite = true)
            staged.delete()
            true
        } catch (e: IOException) {
            false
        }
    }
}
