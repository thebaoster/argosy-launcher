package com.nendo.argosy.data.local.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import java.time.Instant

/**
 * Something Argosy added to ES-DE for [gameId] besides its cover: an image file at [path]
 * ([kind] [KIND_FILE], Argosy's only while its length is still [sizeBytes]), or a gamelist node
 * ([kind] [KIND_GAMELIST], [path] = `<gamelist.xml path>#<entry path>`).
 */
@Entity(tableName = "esde_media", indices = [Index("gameId")])
data class EsdeMediaEntity(
    @PrimaryKey
    val path: String,
    val gameId: Long,
    val kind: String,
    val sizeBytes: Long?,
    val writtenAt: Instant
) {
    companion object {
        const val KIND_FILE = "file"
        const val KIND_GAMELIST = "gamelist"
        const val GAMELIST_SEPARATOR = "#"

        fun gamelistKey(gamelist: String, entryPath: String): String = "$gamelist$GAMELIST_SEPARATOR$entryPath"
    }
}
