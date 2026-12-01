package com.nendo.argosy.data.local.entity

import androidx.room.Entity
import androidx.room.PrimaryKey
import java.time.Instant

/**
 * A cover Argosy wrote into ES-DE's media folder for [gameId]. A file at [path] counts as
 * Argosy's only while its length is still [sizeBytes].
 */
@Entity(tableName = "esde_covers")
data class EsdeCoverEntity(
    @PrimaryKey
    val gameId: Long,
    val path: String,
    val sizeBytes: Long,
    val writtenAt: Instant
)
