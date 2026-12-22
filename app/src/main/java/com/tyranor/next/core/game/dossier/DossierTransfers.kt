package com.tyranor.next.core.game.dossier

import android.content.Context
import android.util.Log
import com.tyranor.next.core.cover.persistentCoverDir
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.game.guide.LocalGuideStore
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.game.notes.GameNotesStore
import com.tyranor.next.core.game.playtime.GamePlaytimeRepository
import com.tyranor.next.core.game.save.GameSaveManager
import com.tyranor.next.core.game.save.RpgSavePendingStore
import com.tyranor.next.core.game.save.RpgSaveSyncState
import com.tyranor.next.core.game.save.sync.SaveContentHash
import com.tyranor.next.core.game.save.sync.SaveRetention
import com.tyranor.next.core.game.save.sync.SaveSyncLocks
import com.tyranor.next.core.game.storage.GameLibraryDatabase
import com.tyranor.next.core.game.storage.GameLibraryFacade
import com.tyranor.next.core.game.storage.GameLibraryRepository
import com.tyranor.next.core.game.storage.GameOverridesRepository
import java.io.File
import java.net.URI
import java.net.URISyntaxException
import kotlinx.coroutines.CancellationException

private const val DOSSIER_KEY_PREFIX = "dossier:"
private const val SAVE_LOCK_WAIT_MS = 5_000L

/** 档案保管的独立存档与应用私有存档目录之间的搬动，并核对目录是否与其他游戏共用。 */
internal class DossierSaves(context: Context) {
    private val app = context.applicationContext
    private val manager = GameSaveManager(app)
    // 应用进程看到的私有目录路径可能经过符号链接（数据隔离的挂载方式），存档安全校验会拒绝；
    // 与 GameSaveManager 的清理流程一致，统一使用规范路径。
    val vault = DossierSaveVault(listOfNotNull(app.filesDir, app.getExternalFilesDir(null)).map(::canonical))

    fun directory(game: ScanGame): File? = manager.appManagedSaveDirectory(game)?.let(::canonical)

    private fun canonical(file: File): File = try {
        file.canonicalFile
    } catch (_: java.io.IOException) {
        file.absoluteFile
    }

    /** 部分引擎按文件夹名存放独立存档，同名文件夹的另一款游戏会用到同一个目录。 */
    fun sharedWithOthers(directory: File, uri: String): Boolean =
        GameLibraryFacade.loadGames(app).any {
            it.uri != uri && it.engine !in URI_KEYED_ENGINES && directory(it) == directory
        }

    fun versionsDirectory(uri: String): File =
        File(app.noBackupFilesDir, "save_sync/versions/${SaveContentHash.text(uri)}")

    fun park(dossierId: String, engine: String, directory: File, siblings: List<File>, uri: String) {
        if (sharedWithOthers(directory, uri)) {
            vault.copyIn(dossierId, engine, directory)
        } else {
            vault.park(dossierId, engine, directory, siblings)
        }
    }

    /** 移除库条目时交给存档门禁使用：在同一把锁内把存档收进档案。 */
    fun retention(dossierId: String, game: ScanGame): SaveRetention = object : SaveRetention {
        override fun saves(directory: File, siblings: List<File>) =
            park(dossierId, game.engine.name, directory, siblings, game.uri)

        override fun versions(directory: File) = vault.parkVersions(dossierId, directory)
    }

    /** 独占存档操作：启动、同步和手动导入期间不搬动目录。 */
    suspend fun move(move: DossierMove) = SaveSyncLocks.mutation(SAVE_LOCK_WAIT_MS) {
        synchronized(RpgSaveSyncState.INTEROP_LOCK) {
            val engine = EngineType.valueOf(move.engine)
            if (move.to.startsWith(DOSSIER_KEY_PREFIX)) {
                val directory = directory(game(move.from, engine)) ?: return@synchronized
                park(
                    move.to.removePrefix(DOSSIER_KEY_PREFIX), move.engine, directory,
                    GameSaveManager.transactionSiblings(directory), move.from,
                )
                forgetInterop(move.from)
            } else {
                val directory = directory(game(move.to, engine)) ?: return@synchronized
                if (vault.restore(move.from.removePrefix(DOSSIER_KEY_PREFIX), move.engine, directory)) {
                    forgetInterop(move.to)
                }
            }
        }
    }

    /** 存档整体换过之后，互通清单不再描述当前目录；清掉它，下次按首次同步处理。 */
    private fun forgetInterop(uri: String) {
        RpgSaveSyncState.forContext(app).clear(uri)
        RpgSavePendingStore.remove(app, uri)
    }

    private fun game(uri: String, engine: EngineType) =
        ScanGame(title = "", uri = uri, engine = engine, launchTarget = "")

    private companion object {
        /** 存档目录按游戏 URI 区分，不可能与其他条目共用，不必逐个解析。 */
        val URI_KEYED_ENGINES = setOf(EngineType.KIRIKIRI, EngineType.CMVS)
    }
}

/** 逐步执行档案的数据搬动，每完成一步就更新日志，失败的步骤留待下次启动重试。 */
internal class DossierTransfers(context: Context) {
    private val app = context.applicationContext
    private val saves = DossierSaves(app)

    /** 返回 true 表示全部完成。同一项数据前一步失败时，后续步骤不再执行，避免越过尚未腾空的目标。 */
    suspend fun run(dossierId: String): Boolean {
        val dao = GameLibraryDatabase.get(app).gameDossierDao()
        var remaining = DossierMove.decode(dao.find(dossierId)?.pendingMoves)
        val blocked = HashSet<DossierStore>()
        for (move in remaining) {
            if (move.store in blocked) continue
            try {
                execute(move)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Log.w(TAG, "Dossier transfer failed: ${move.store}", failure)
                blocked += move.store
                continue
            }
            remaining = remaining - move
            val journal = DossierMove.encode(remaining)
            GameLibraryRepository.writeAwaited(app) { context, control ->
                control.beginCommit()
                GameLibraryDatabase.get(context).gameDossierDao()
                    .setPending(dossierId, journal, System.currentTimeMillis())
            }
        }
        return remaining.isEmpty()
    }

    private suspend fun execute(move: DossierMove) {
        if (move.from == move.to) return
        when (move.store) {
            DossierStore.PLAYTIME -> GamePlaytimeRepository.transfer(app, move.from, move.to, move.runtimePackage)
            DossierStore.SETTINGS -> GameOverridesRepository.transfer(app, move.from, move.to)
            DossierStore.NOTES -> GameNotesStore.transfer(app, move.from, move.to)
            DossierStore.GUIDE -> LocalGuideStore.transfer(app, move.from, move.to)
            DossierStore.SAVES -> saves.move(move)
            // 历史版本只进档案、不放回：云同步的状态按路径记录，混入另一路径的版本会影响新旧判断。
            DossierStore.SAVE_VERSIONS -> if (move.to.startsWith(DOSSIER_KEY_PREFIX)) {
                saves.vault.parkVersions(
                    move.to.removePrefix(DOSSIER_KEY_PREFIX), saves.versionsDirectory(move.from),
                )
            }
        }
    }

    private companion object {
        const val TAG = "GameDossiers"
    }
}

/** 应用保管的封面文件（自定义封面、在线封面）；游戏目录里的图片会随游戏移动，返回 null。 */
internal fun managedCoverFile(context: Context, coverUri: String?): File? {
    if (coverUri == null || !coverUri.startsWith("file:")) return null
    val path = try {
        URI(coverUri).path
    } catch (_: URISyntaxException) {
        null
    } ?: return null
    val file = File(path).canonicalFile
    return file.takeIf { it.parentFile == persistentCoverDir(context).canonicalFile && it.isFile }
}
