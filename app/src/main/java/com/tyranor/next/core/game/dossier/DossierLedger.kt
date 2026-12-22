package com.tyranor.next.core.game.dossier

import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.game.guide.objects
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.game.storage.GameDossierDao
import com.tyranor.next.core.game.storage.GameDossierEntity
import com.tyranor.next.core.game.storage.dossierDataKey
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/** 换绑时需要跟着档案搬动的应用管理数据。游戏目录内的文件不在其中。 */
internal enum class DossierStore { PLAYTIME, SETTINGS, NOTES, GUIDE, SAVES, SAVE_VERSIONS }

/**
 * 一步数据搬动。目标已有数据时执行方拒绝覆盖（时长除外，按记录 id 合并），
 * 源没有数据时视为已完成，因此中断后可以从头续做。[engine] 仅存档目录解析使用。
 */
internal data class DossierMove(
    val store: DossierStore,
    val from: String,
    val to: String,
    val engine: String = "",
    val runtimePackage: String = "",
) {
    companion object {
        fun encode(moves: List<DossierMove>): String? {
            if (moves.isEmpty()) return null
            val array = JSONArray()
            for (move in moves) {
                array.put(
                    JSONObject().put("store", move.store.name).put("from", move.from).put("to", move.to)
                        .put("engine", move.engine).put("package", move.runtimePackage),
                )
            }
            return array.toString()
        }

        fun decode(text: String?): List<DossierMove> {
            if (text.isNullOrBlank()) return emptyList()
            return JSONArray(text).objects().map { move ->
                DossierMove(
                    store = DossierStore.valueOf(move.getString("store")),
                    from = move.getString("from"),
                    to = move.getString("to"),
                    engine = move.optString("engine"),
                    runtimePackage = move.optString("package"),
                )
            }
        }

        /** 从最新日志 [journal] 里划掉刚完成的一步；执行期间追加的步骤保留。 */
        fun complete(journal: String?, done: DossierMove): String? = encode(decode(journal) - done)

        /** [pending] 里是否还有步骤要读写 [dossier] 的数据；步骤可能记在关联的另一份档案上。 */
        fun touches(dossier: GameDossierEntity, pending: List<GameDossierEntity>): Boolean {
            val keys = setOf(dossier.dataKey, dossierDataKey(dossier.dossierId))
            return pending.any { row ->
                val moves = decode(row.pendingMoves)
                moves.isNotEmpty() && (row.dossierId == dossier.dossierId || moves.any { it.from in keys || it.to in keys })
            }
        }

        fun all(from: String, to: String, game: ScanGame): List<DossierMove> =
            DossierStore.entries.map { of(it, from, to, game) }

        fun of(store: DossierStore, from: String, to: String, game: ScanGame) =
            DossierMove(store, from, to, game.engine.name, game.runtimeModulePackage.orEmpty())
    }
}

/**
 * 游戏库增删行时同步维护档案，与 `games` 的写入处于同一事务。
 *
 * 自动恢复只认「离线档案的数据仍在原路径下，且引擎一致」：同一位置的条目重新出现（重新导入、
 * 存储卡重新挂载）。路径或文件夹名变了的游戏不自动匹配，由用户手动关联，避免把两款游戏混到一起。
 */
internal object DossierLedger {
    fun newId(): String = UUID.randomUUID().toString()

    /** 曾在此路径的离线档案能否直接接回 [game]。引擎未知的历史档案按路径接回。 */
    fun canReattach(dossier: GameDossierEntity, game: ScanGame): Boolean =
        dossier.boundUri == null && dossier.dataKey == game.uri &&
            (dossier.engine == game.engine.name || dossier.engine == EngineType.UNKNOWN.name ||
                game.engine == EngineType.UNKNOWN)

    fun detach(dossier: GameDossierEntity, game: ScanGame, now: Long): GameDossierEntity =
        dossier.withSnapshot(game, now).copy(boundUri = null, detachedAt = now)

    /**
     * 登记新进库的条目。返回需要按顺序写入的行：先让出数据键的旧档案，再是占用该键的档案，
     * 否则会违反数据键的唯一约束。
     */
    fun register(
        games: List<ScanGame>,
        existing: List<GameDossierEntity>,
        now: Long,
        newId: () -> String = ::newId,
    ): List<GameDossierEntity> {
        val bound = existing.mapNotNullTo(HashSet()) { it.boundUri }
        val byKey = existing.associateBy { it.dataKey }
        val released = ArrayList<GameDossierEntity>()
        val claimed = ArrayList<GameDossierEntity>()
        for (game in games.distinctBy(ScanGame::uri)) {
            if (game.uri in bound) continue
            val previous = byKey[game.uri]
            when {
                previous == null -> claimed += GameDossierEntity.create(newId(), game, now)
                canReattach(previous, game) -> claimed += previous.withSnapshot(game, now).copy(
                    boundUri = game.uri,
                    detachedAt = null,
                    pendingMoves = DossierMove.encode(
                        DossierMove.decode(previous.pendingMoves) +
                            DossierMove.of(DossierStore.SAVES, dossierDataKey(previous.dossierId), game.uri, game),
                    ),
                )
                else -> {
                    val parked = dossierDataKey(previous.dossierId)
                    released += previous.copy(
                        dataKey = parked,
                        pendingMoves = DossierMove.encode(
                            DossierMove.decode(previous.pendingMoves) +
                                DossierMove.all(game.uri, parked, previous.toModel()),
                        ),
                        updatedAt = now,
                    )
                    claimed += GameDossierEntity.create(newId(), game, now)
                }
            }
        }
        return released + claimed
    }

    /** 把离线快照里的资料补回重新进库的条目。扫描得到的引擎、启动目标和模块绑定以当前结果为准。 */
    fun restoreProfile(
        game: ScanGame,
        dossier: GameDossierEntity,
        coverUsable: (String) -> Boolean,
    ): ScanGame {
        val saved = dossier.toModel()
        val cover = saved.coverUri?.takeIf(coverUsable)
        return game.copy(
            // 补建的历史档案只有文件夹名，扫描得到的标题更准确。
            title = saved.title.takeIf { it.isNotBlank() && saved.engine != EngineType.UNKNOWN } ?: game.title,
            coverUri = cover ?: game.coverUri,
            coverSource = if (cover != null) saved.coverSource else game.coverSource,
            vndbId = saved.vndbId ?: game.vndbId,
            bangumiId = saved.bangumiId ?: game.bangumiId,
            hikarinagiId = saved.hikarinagiId ?: game.hikarinagiId,
            nextmoeId = saved.nextmoeId ?: game.nextmoeId,
            metadataTitle = saved.metadataTitle ?: game.metadataTitle,
            launchFile = saved.launchFile ?: game.launchFile,
            openTime = maxOf(saved.openTime, game.openTime),
        )
    }

    /** `games` 行即将删除：在同一事务里转为离线并保存快照。缺档案的行先补建，保证数据仍可找回。 */
    suspend fun onRemoved(dao: GameDossierDao, games: List<ScanGame>, now: Long) {
        if (games.isEmpty()) return
        val bound = dao.all().filter { it.boundUri != null }.associateBy { it.boundUri }
        dao.upsert(
            games.map { game ->
                detach(bound[game.uri] ?: GameDossierEntity.create(newId(), game, now), game, now)
            },
        )
    }

    suspend fun onAdded(dao: GameDossierDao, games: List<ScanGame>, now: Long) {
        if (games.isEmpty()) return
        // 单行顺序写入，先释放数据键再占用。
        for (row in register(games, dao.all(), now)) dao.upsert(listOf(row))
    }
}

/**
 * 旧版本升级前就已移出库的游戏：时长、设置和书笺仍按旧路径留在应用里。
 * 为这些没有档案的键补建离线档案，标题取文件夹名，引擎未知。待办还要搬走的键已有归属，不算无主。
 */
internal fun orphanDossiers(
    keys: Collection<String>,
    existing: List<GameDossierEntity>,
    now: Long,
    titleOf: (String) -> String,
    newId: () -> String = DossierLedger::newId,
): List<GameDossierEntity> {
    val known = existing.flatMapTo(HashSet()) { row ->
        listOfNotNull(row.dataKey, row.boundUri) + DossierMove.decode(row.pendingMoves).map { it.from }
    }
    return keys.distinct().filter { it.isNotBlank() && it !in known && !it.startsWith("dossier:") }.map { uri ->
        GameDossierEntity.create(
            id = newId(),
            game = ScanGame(titleOf(uri), uri, EngineType.UNKNOWN, launchTarget = ""),
            now = now,
            boundUri = null,
            detachedAt = now,
        )
    }
}
