package com.tyranor.next.core.game.dossier

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.game.guide.LocalGuideStore
import com.tyranor.next.core.game.model.GamePathUtils
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.game.notes.GameNotes
import com.tyranor.next.core.game.notes.GameNotesStore
import com.tyranor.next.core.game.playtime.GamePlaytimeRepository
import com.tyranor.next.core.game.storage.GameDossierEntity
import com.tyranor.next.core.game.storage.GameOverridesRepository
import com.tyranor.next.core.game.storage.dossierDataKey
import com.tyranor.next.core.settings.PerGameSettingsStore
import java.io.File
import org.json.JSONObject

/** 按数据键读取一份档案的应用管理数据，供对比、详情与导出共用。只读，不修改任何数据。 */
internal class DossierData(context: Context) {
    private val app = context.applicationContext
    val saves = DossierSaves(app)

    private data class LaunchSettings(val overrides: JSONObject, val launchFile: String?)

    /** 单游戏覆盖；只剩内部迁移标记时视为没有设置。 */
    fun settings(key: String): JSONObject? {
        val settings = PerGameSettingsStore.load(app, key)
        settings.remove(PerGameSettingsStore.F_LEGACY_MIGRATED)
        return settings.takeIf { it.length() > 0 }
    }

    suspend fun notes(key: String): GameNotes? = GameNotesStore.current(app, key).takeIf { !it.isEmpty() }

    /** 应用保管的存档，按来源目录分组：档案保管处的各份，以及仍在原位置的一份。 */
    fun saveFiles(row: GameDossierEntity): List<Pair<File, List<File>>> {
        val inPlace = if (row.isParked) null else saves.directory(row.toModel(uri = row.dataKey))
        return (saves.vault.saves(row.dossierId).map { it.slot } + listOfNotNull(inPlace))
            .map { it to DossierSaveVault.files(it) }
            .filter { it.second.isNotEmpty() }
    }

    fun versionFiles(row: GameDossierEntity): List<File> {
        val local = saves.versionsDirectory(row.dataKey)
            .listFiles { file -> file.isFile && file.extension == "zip" }.orEmpty()
        return (saves.vault.versions(row.dossierId) + local).distinctBy(File::getName)
    }

    suspend fun isEmpty(row: GameDossierEntity): Boolean =
        settings(row.dataKey) == null && notes(row.dataKey) == null &&
            LocalGuideStore.current(app, row.dataKey) == null && saveFiles(row).isEmpty() &&
            versionFiles(row).isEmpty() && GamePlaytimeRepository.snapshots(app, row.dataKey).isEmpty()

    class Comparison(
        val presence: Map<DossierField, DossierPresence>,
        val savesHeld: Boolean,
        /** 新旧文件夹同名，独立存档本来就是同一个目录，不需要搬动。 */
        val sameSaveDirectory: Boolean,
    )

    /** 逐项对比档案 [dossier] 与库条目 [game] 的现有数据。 */
    suspend fun compare(dossier: GameDossierEntity, game: ScanGame): Comparison {
        val key = dossier.dataKey
        val directory = saves.directory(game)
        val inPlace = if (dossier.isParked) null else saves.directory(dossier.toModel(uri = key))
        val engineMatches = dossier.engine == game.engine.name
        // 引擎相同时只看能放回的那种存档；引擎不同时任何一份都要提示用户仍留在档案里。
        val held = saves.vault.saves(dossier.dossierId).any { !engineMatches || it.engine == dossier.engine } ||
            (inPlace != null && inPlace != directory && DossierSaveVault.holdsFiles(inPlace))
        val shared = directory != null && saves.sharedWithOthers(directory, game.uri)
        val savesHeld = held && (!engineMatches || directory == null || shared)
        val presence = mapOf(
            DossierField.PROFILE to profilePresence(dossier, game),
            DossierField.SETTINGS to compareDossierData(
                launchSettings(key, dossier.launchFile), launchSettings(game.uri, game.launchFile),
            ) { saved, live ->
                saved.launchFile.orEmpty() == live.launchFile.orEmpty() &&
                    GameOverridesRepository.sameContent(saved.overrides, live.overrides)
            },
            DossierField.NOTES to compareDossierData(notes(key), notes(game.uri)) { saved, live -> saved == live },
            DossierField.GUIDE to compareDossierData(
                LocalGuideStore.current(app, key), LocalGuideStore.current(app, game.uri),
            ) { saved, live -> saved.fileName == live.fileName && saved.importedAt == live.importedAt && saved.page == live.page },
            DossierField.SAVES to when {
                !held || savesHeld -> DossierPresence.NEITHER
                directory != null && DossierSaveVault.holdsFiles(directory) -> DossierPresence.CONFLICT
                else -> DossierPresence.DOSSIER_ONLY
            },
        )
        return Comparison(presence, savesHeld, sameSaveDirectory = inPlace != null && inPlace == directory)
    }

    /** 除绑定和封面外还有游戏名，所以有名称的档案总有资料可以恢复；当前游戏只在有绑定或封面时才算有资料。 */
    private fun profilePresence(dossier: GameDossierEntity, game: ScanGame): DossierPresence {
        val saved = DossierProfile.of(dossier.toModel(), ::isManagedCover)
        val live = DossierProfile.of(game, ::isManagedCover)
        return when {
            saved != null -> compareDossierData(saved, live) { a, b -> a == b }
            live != null -> DossierPresence.GAME_ONLY
            dossier.engine == EngineType.UNKNOWN.name -> DossierPresence.NEITHER
            else -> DossierPresence.DOSSIER_ONLY
        }
    }

    private fun launchSettings(key: String, launchFile: String?): LaunchSettings? {
        val overrides = settings(key)
        if (overrides == null && launchFile.isNullOrBlank()) return null
        return LaunchSettings(overrides ?: JSONObject(), launchFile)
    }

    fun isManagedCover(coverUri: String): Boolean = managedCoverFile(app, coverUri) != null

    /** 游戏目录是否已经不在。手动添加的条目没有目录，始终视为存在。 */
    fun isPathMissing(game: ScanGame): Boolean {
        if (game.engine.isManual) return false
        return try {
            val path = GamePathUtils.resolveLocalPath(app, game.uri)
            if (path != null && File(path).exists()) return false
            val uri = Uri.parse(game.uri)
            if (uri.scheme != "content") return true
            // 没有所有文件访问权限时真实路径读不到，再问一次文档提供方。部分条目是单个文件而不是目录。
            val document = if (DocumentsContract.isTreeUri(uri)) DocumentFile.fromTreeUri(app, uri)
            else DocumentFile.fromSingleUri(app, uri)
            document?.exists() != true
        } catch (_: IllegalArgumentException) {
            true
        } catch (_: SecurityException) {
            true
        }
    }
}

/** 数据已收进档案自己的键下，不再占用任何游戏路径。 */
internal val GameDossierEntity.isParked: Boolean get() = dataKey == dossierDataKey(dossierId)

/** 路径最后一段，作为历史档案的名称和同名线索。 */
internal fun dossierFolderName(uri: String): String {
    val path = GamePathUtils.safUriToPath(uri)
        ?: Uri.parse(uri).let { it.lastPathSegment ?: it.schemeSpecificPart }
    return path.orEmpty().trimEnd('/').substringAfterLast('/').substringAfterLast(':')
}
