package com.nendo.argosy.data.local.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.nendo.argosy.data.local.entity.EsdeCoverEntity

@Dao
interface EsdeCoverDao {

    @Upsert
    suspend fun upsert(entity: EsdeCoverEntity)

    @Query("SELECT * FROM esde_covers WHERE gameId = :gameId")
    suspend fun getForGame(gameId: Long): EsdeCoverEntity?

    @Query(
        "SELECT esde_covers.* FROM esde_covers LEFT JOIN games ON games.id = esde_covers.gameId " +
            "WHERE games.id IS NULL OR games.localPath IS NULL"
    )
    suspend fun getForUninstalledGames(): List<EsdeCoverEntity>

    @Query("DELETE FROM esde_covers WHERE gameId = :gameId")
    suspend fun deleteForGame(gameId: Long)
}
