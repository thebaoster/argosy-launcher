package com.nendo.argosy.data.local.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.nendo.argosy.data.local.entity.EsdeMediaEntity

@Dao
interface EsdeMediaDao {

    @Upsert
    suspend fun upsert(entity: EsdeMediaEntity)

    @Query("SELECT * FROM esde_media WHERE gameId = :gameId")
    suspend fun getForGame(gameId: Long): List<EsdeMediaEntity>

    @Query(
        "SELECT DISTINCT esde_media.gameId FROM esde_media LEFT JOIN games ON games.id = esde_media.gameId " +
            "WHERE games.id IS NULL OR games.localPath IS NULL"
    )
    suspend fun getUninstalledGameIds(): List<Long>

    @Query("DELETE FROM esde_media WHERE path = :path")
    suspend fun delete(path: String)

    @Query("DELETE FROM esde_media WHERE gameId = :gameId")
    suspend fun deleteForGame(gameId: Long)
}
