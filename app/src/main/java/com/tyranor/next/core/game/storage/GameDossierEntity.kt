package com.tyranor.next.core.game.storage

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.game.model.ScanGame

/**
 * 游戏档案表：[dossierId] 随机生成、永不改变，与游戏路径和文件夹名无关。
 *
 * - [boundUri] 是当前关联的库条目，null 表示离线（游戏已移除或路径失效后被重扫移出）。
 * - [dataKey] 是时长、设置、书笺等数据当前使用的键。游戏离库时数据留在原键，换绑时才搬动；
 *   离线且曾被换下的档案使用 [dossierDataKey]，不会被同路径的其他游戏读到。
 * - 其余列是最近一次离线时的条目快照，关联中的档案以 `games` 行为准。
 * - [pendingMoves] 是尚未完成的数据搬动（见 DossierMove），进程中断后据此续做。
 */
@Entity(
    tableName = "game_dossiers",
    indices = [
        Index(value = ["bound_uri"], unique = true),
        Index(value = ["data_key"], unique = true),
    ],
)
internal data class GameDossierEntity(
    @PrimaryKey @ColumnInfo(name = "dossier_id") val dossierId: String,
    @ColumnInfo(name = "bound_uri") val boundUri: String?,
    @ColumnInfo(name = "data_key") val dataKey: String,
    @ColumnInfo(name = "last_uri") val lastUri: String,
    val title: String,
    val engine: String,
    @ColumnInfo(name = "launch_target") val launchTarget: String,
    @ColumnInfo(name = "launch_file") val launchFile: String?,
    @ColumnInfo(name = "cover_uri") val coverUri: String?,
    @ColumnInfo(name = "cover_source") val coverSource: String?,
    @ColumnInfo(name = "vndb_id") val vndbId: String?,
    @ColumnInfo(name = "bangumi_id") val bangumiId: String?,
    @ColumnInfo(name = "hikarinagi_id") val hikarinagiId: String?,
    @ColumnInfo(name = "nextmoe_id") val nextmoeId: String?,
    @ColumnInfo(name = "metadata_title") val metadataTitle: String?,
    @ColumnInfo(name = "external_module_alias") val externalModuleAlias: String?,
    @ColumnInfo(name = "detected_renpy_version") val detectedRenpyVersion: String?,
    @ColumnInfo(name = "runtime_module_package") val runtimeModulePackage: String?,
    @ColumnInfo(name = "last_opened_at") val lastOpenedAt: Long,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "detached_at") val detachedAt: Long?,
    /** 关联时被换下的旧数据所属的新档案 id；null 表示普通档案。 */
    @ColumnInfo(name = "replaced_by") val replacedBy: String?,
    @ColumnInfo(name = "pending_moves") val pendingMoves: String?,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
) {
    /** 离线快照还原成库条目形状，供封面、目录解析与数据读取复用；[uri] 默认取最后一次的路径。 */
    fun toModel(uri: String = lastUri): ScanGame = ScanGame(
        title = title,
        uri = uri,
        engine = runCatching { EngineType.valueOf(engine) }.getOrDefault(EngineType.UNKNOWN),
        launchTarget = launchTarget,
        coverUri = coverUri,
        coverSource = coverSource,
        vndbId = vndbId,
        bangumiId = bangumiId,
        hikarinagiId = hikarinagiId,
        nextmoeId = nextmoeId,
        metadataTitle = metadataTitle,
        externalModuleAlias = externalModuleAlias,
        detectedRenpyVersion = detectedRenpyVersion,
        runtimeModulePackage = runtimeModulePackage,
        launchFile = launchFile,
        openTime = lastOpenedAt,
    )

    fun withSnapshot(game: ScanGame, now: Long): GameDossierEntity = copy(
        lastUri = game.uri,
        title = game.title,
        engine = game.engine.name,
        launchTarget = game.launchTarget,
        launchFile = game.launchFile,
        coverUri = game.coverUri,
        coverSource = game.coverSource,
        vndbId = game.vndbId,
        bangumiId = game.bangumiId,
        hikarinagiId = game.hikarinagiId,
        nextmoeId = game.nextmoeId,
        metadataTitle = game.metadataTitle,
        externalModuleAlias = game.externalModuleAlias,
        detectedRenpyVersion = game.detectedRenpyVersion,
        runtimeModulePackage = game.runtimeModulePackage,
        lastOpenedAt = game.openTime,
        updatedAt = now,
    )

    companion object {
        fun create(
            id: String,
            game: ScanGame,
            now: Long,
            boundUri: String? = game.uri,
            dataKey: String = game.uri,
            detachedAt: Long? = null,
        ): GameDossierEntity = GameDossierEntity(
            dossierId = id,
            boundUri = boundUri,
            dataKey = dataKey,
            lastUri = game.uri,
            title = game.title,
            engine = game.engine.name,
            launchTarget = game.launchTarget,
            launchFile = null,
            coverUri = null,
            coverSource = null,
            vndbId = null,
            bangumiId = null,
            hikarinagiId = null,
            nextmoeId = null,
            metadataTitle = null,
            externalModuleAlias = null,
            detectedRenpyVersion = null,
            runtimeModulePackage = null,
            lastOpenedAt = 0L,
            createdAt = now,
            detachedAt = detachedAt,
            replacedBy = null,
            pendingMoves = null,
            updatedAt = now,
        ).withSnapshot(game, now)
    }
}

/** 数据被换下后使用的私有键；不是合法的游戏 URI，扫描结果不会与它相同。 */
internal fun dossierDataKey(dossierId: String): String = "dossier:$dossierId"

@Dao
internal interface GameDossierDao {
    @Query("SELECT * FROM game_dossiers")
    suspend fun all(): List<GameDossierEntity>

    @Query("SELECT * FROM game_dossiers WHERE dossier_id = :id")
    suspend fun find(id: String): GameDossierEntity?

    @Query("SELECT * FROM game_dossiers WHERE bound_uri = :uri")
    suspend fun findBound(uri: String): GameDossierEntity?

    @Query("SELECT * FROM game_dossiers WHERE bound_uri IS NULL")
    suspend fun detached(): List<GameDossierEntity>

    @Query("SELECT * FROM game_dossiers WHERE pending_moves IS NOT NULL")
    suspend fun pending(): List<GameDossierEntity>

    @Query("SELECT COUNT(*) FROM game_dossiers")
    suspend fun count(): Int

    @Query("SELECT DISTINCT cover_uri FROM game_dossiers WHERE bound_uri IS NULL AND cover_uri IS NOT NULL")
    suspend fun retainedCovers(): List<String>

    @Query("UPDATE game_dossiers SET pending_moves = :moves, updated_at = :now WHERE dossier_id = :id")
    suspend fun setPending(id: String, moves: String?, now: Long)

    @Upsert
    suspend fun upsert(rows: List<GameDossierEntity>)

    @Query("DELETE FROM game_dossiers WHERE dossier_id = :id AND bound_uri IS NULL")
    suspend fun deleteDetached(id: String): Int
}
