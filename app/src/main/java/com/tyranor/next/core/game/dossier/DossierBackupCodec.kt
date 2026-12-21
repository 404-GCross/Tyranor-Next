package com.tyranor.next.core.game.dossier

import com.tyranor.next.core.game.guide.objects
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.game.scan.GameRecordCodec
import com.tyranor.next.core.game.storage.GameDossierEntity
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** 档案表在 prefs 中的镜像。只在档案表为空时读回，用于恢复备份和版本回滚后保住原有 id。 */
internal object DossierBackupCodec {
    fun encode(rows: List<GameDossierEntity>): String {
        val array = JSONArray()
        for (row in rows) {
            array.put(
                JSONObject()
                    .put("id", row.dossierId)
                    .put("bound", row.boundUri)
                    .put("key", row.dataKey)
                    .put("game", GameRecordCodec.serializeGame(row.toModel()))
                    .put("created", row.createdAt)
                    .put("detached", row.detachedAt)
                    .put("replacedBy", row.replacedBy)
                    .put("moves", row.pendingMoves)
                    .put("updated", row.updatedAt),
            )
        }
        return array.toString()
    }

    fun decode(text: String?): List<GameDossierEntity> {
        if (text.isNullOrBlank()) return emptyList()
        val rows = try {
            JSONArray(text).objects()
        } catch (_: JSONException) {
            return emptyList()
        }
        // 单条损坏只丢弃该条；重复的 id 或数据键保留先出现的一条，避免违反唯一约束。
        val ids = HashSet<String>()
        val keys = HashSet<String>()
        return rows.mapNotNull { row ->
            val id = row.optString("id")
            val key = row.optString("key")
            val game = GameRecordCodec.parseGame(row.optString("game"))
            if (id.isBlank() || key.isBlank() || game == null || !ids.add(id) || !keys.add(key)) return@mapNotNull null
            GameDossierEntity.create(
                id = id,
                game = game,
                now = row.optLong("created"),
                boundUri = row.text("bound"),
                dataKey = key,
                detachedAt = if (row.isNull("detached")) null else row.optLong("detached"),
            ).copy(
                replacedBy = row.text("replacedBy"),
                pendingMoves = row.text("moves"),
                updatedAt = row.optLong("updated"),
            )
        }.distinctBy { it.boundUri ?: it.dossierId }
    }

    /**
     * 镜像与当前库对齐：条目还在库里才保持关联，不在库里转为离线。
     * 离线档案原路径上又有同引擎条目时，由随后的登记流程接回。
     */
    fun reconcile(row: GameDossierEntity, games: List<ScanGame>): GameDossierEntity {
        val bound = row.boundUri ?: return row
        if (games.any { it.uri == bound }) return row
        return row.copy(boundUri = null, detachedAt = row.updatedAt)
    }

    private fun JSONObject.text(key: String): String? =
        if (isNull(key)) null else optString(key).takeIf { it.isNotBlank() }
}
