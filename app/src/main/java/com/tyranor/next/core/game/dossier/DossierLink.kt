package com.tyranor.next.core.game.dossier

import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.game.model.GameSortKeys
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.game.storage.GameDossierEntity
import com.tyranor.next.core.game.storage.dossierDataKey

/** 关联时逐项处理的数据。游玩时长总是合并，不在此列。 */
enum class DossierField { PROFILE, SETTINGS, NOTES, GUIDE, SAVES }

/** 同一项数据两边都有且不同时，保留哪一边。 */
enum class DossierSide { DOSSIER, GAME }

/** 关联前给用户确认的对比结果。 */
data class DossierLinkPreview(
    val dossierId: String,
    /** 当前游戏自己的档案；确认时若已换成另一份，需要重新核对。 */
    val replacedId: String,
    val dossierTitle: String,
    val dossierEngine: EngineType,
    val game: ScanGame,
    val dossierPlaytimeMillis: Long,
    val gamePlaytimeMillis: Long,
    /** 只有档案里有，关联后直接恢复。 */
    val restores: Set<DossierField>,
    /** 两边都有且内容不同，必须由用户决定。 */
    val conflicts: Set<DossierField>,
    /** 引擎不同或存档目录与其他游戏共用，独立存档只留在档案里供导出。 */
    val savesHeld: Boolean,
    /** 档案还挂在路径失效的旧条目上，关联后旧条目移出游戏库。 */
    val removesOldEntry: Boolean = false,
) {
    val engineDiffers: Boolean get() = dossierEngine != EngineType.UNKNOWN && dossierEngine != game.engine
}

/** 候选档案与当前游戏的相似线索，只用于排序和提示，不会据此自动关联。 */
enum class DossierMatch { SAME_WORK, SAME_NAME, NONE }

internal enum class DossierPresence { NEITHER, DOSSIER_ONLY, GAME_ONLY, SAME, CONFLICT }

internal fun <T : Any> compareDossierData(dossier: T?, game: T?, same: (T, T) -> Boolean): DossierPresence = when {
    dossier == null && game == null -> DossierPresence.NEITHER
    game == null -> DossierPresence.DOSSIER_ONLY
    dossier == null -> DossierPresence.GAME_ONLY
    same(dossier, game) -> DossierPresence.SAME
    else -> DossierPresence.CONFLICT
}

/** 用户对冲突的选择。未涉及的项返回 null，由 [DossierPresence] 决定。 */
internal class DossierLinkPlan(
    private val presence: Map<DossierField, DossierPresence>,
    private val choices: Map<DossierField, DossierSide>,
) {
    /** 每个冲突都必须有明确的选择；缺少时拒绝执行，绝不替用户默认覆盖。 */
    val complete: Boolean
        get() = presence.filterValues { it == DossierPresence.CONFLICT }.keys.all { it in choices }

    fun takesDossier(field: DossierField): Boolean = when (presence[field]) {
        DossierPresence.DOSSIER_ONLY -> true
        DossierPresence.CONFLICT -> choices[field] == DossierSide.DOSSIER
        else -> false
    }

    /**
     * 搬动顺序保证目标先腾空再写入。落选的一方移到被换下的档案 [replacedId] 名下，不会丢弃。
     * [dossierKey] 是档案数据当前所在的键，[uri] 是要关联的游戏。
     */
    fun moves(
        dossierId: String,
        dossierKey: String,
        replacedId: String,
        uri: String,
        dossierGame: ScanGame,
        game: ScanGame,
        sameSaveDirectory: Boolean = false,
    ): List<DossierMove> = buildList {
        val vault = dossierDataKey(dossierId)
        val replaced = dossierDataKey(replacedId)
        fun move(store: DossierStore, from: String, to: String, source: ScanGame) =
            add(DossierMove.of(store, from, to, source))

        move(DossierStore.PLAYTIME, dossierKey, uri, dossierGame)
        for ((field, store) in TEXT_STORES) {
            when (presence[field]) {
                DossierPresence.DOSSIER_ONLY, DossierPresence.SAME -> move(store, dossierKey, uri, dossierGame)
                DossierPresence.CONFLICT -> if (takesDossier(field)) {
                    move(store, uri, replaced, game)
                    move(store, dossierKey, uri, dossierGame)
                } else {
                    move(store, dossierKey, replaced, dossierGame)
                }
                else -> Unit
            }
        }
        // 离线时仍留在旧位置的存档先收进档案自己的保管处，再决定是否放回。
        if (dossierKey != vault) {
            if (!sameSaveDirectory) move(DossierStore.SAVES, dossierKey, vault, dossierGame)
            move(DossierStore.SAVE_VERSIONS, dossierKey, vault, dossierGame)
        }
        if (takesDossier(DossierField.SAVES)) {
            if (presence[DossierField.SAVES] == DossierPresence.CONFLICT) move(DossierStore.SAVES, uri, replaced, game)
            move(DossierStore.SAVES, vault, uri, game)
        }
    }

    /** 关联后库条目的资料。设置和启动文件属于同一项，跟随设置的选择。 */
    fun mergedProfile(dossier: GameDossierEntity, game: ScanGame, coverUsable: (String) -> Boolean): ScanGame {
        val saved = DossierLedger.restoreProfile(game, dossier, coverUsable)
        // 绑定和封面相同时仍恢复档案里的游戏名。
        val restores = takesDossier(DossierField.PROFILE) || presence[DossierField.PROFILE] == DossierPresence.SAME
        val profile = if (restores) saved else game
        return profile.copy(
            launchFile = if (takesDossier(DossierField.SETTINGS)) dossier.launchFile else game.launchFile,
            openTime = saved.openTime,
        )
    }

    /** 落选的资料，存进被换下的档案。 */
    fun replacedProfile(dossier: GameDossierEntity, game: ScanGame): ScanGame {
        val saved = dossier.toModel(uri = game.uri)
        val profile = if (presence[DossierField.PROFILE] == DossierPresence.CONFLICT && !takesDossier(DossierField.PROFILE)) {
            saved.copy(engine = game.engine, launchTarget = game.launchTarget)
        } else {
            game
        }
        val launchFile = if (presence[DossierField.SETTINGS] == DossierPresence.CONFLICT && !takesDossier(DossierField.SETTINGS)) {
            saved.launchFile
        } else {
            game.launchFile
        }
        return profile.copy(uri = game.uri, launchFile = launchFile)
    }

    /** 有冲突就说明有落选内容，即使搬动后没有剩余文件也保留被换下的档案。 */
    val keepsReplacedProfile: Boolean
        get() = presence[DossierField.PROFILE] == DossierPresence.CONFLICT ||
            presence[DossierField.SETTINGS] == DossierPresence.CONFLICT

    private companion object {
        val TEXT_STORES = listOf(
            DossierField.SETTINGS to DossierStore.SETTINGS,
            DossierField.NOTES to DossierStore.NOTES,
            DossierField.GUIDE to DossierStore.GUIDE,
        )
    }
}

/** 会随关联变化的资料：条目绑定、应用保管的封面，以及与另一边不同的自定义名称。 */
private data class DossierProfile(
    val bindings: List<String?>,
    val metadataTitle: String?,
    val cover: String?,
    val customTitle: String?,
)

/**
 * 对比两边的资料。名称不是文件夹名就视为用户或扫描给出的有效名称，与另一边不同时不能直接覆盖。
 * 两边都只有默认名称时恢复档案的名称；引擎未知的历史档案只有文件夹名，没有可恢复的资料。
 */
internal fun compareProfiles(
    dossier: ScanGame,
    game: ScanGame,
    managedCover: (String) -> Boolean,
    folderOf: (String) -> String,
): DossierPresence {
    fun profile(target: ScanGame): DossierProfile? {
        val bindings = listOf(target.vndbId, target.bangumiId, target.hikarinagiId, target.nextmoeId)
        val cover = target.coverUri?.takeIf(managedCover)
        val title = target.title.takeIf { it.isNotBlank() && dossier.title != game.title && it != folderOf(target.uri) }
        if (cover == null && title == null && bindings.all { it.isNullOrBlank() }) return null
        return DossierProfile(bindings, target.metadataTitle, cover, title)
    }
    val saved = profile(dossier)
    val live = profile(game)
    return when {
        saved == null && live == null ->
            if (dossier.engine == EngineType.UNKNOWN) DossierPresence.NEITHER else DossierPresence.DOSSIER_ONLY
        // 当前只有默认名称时，名称不同不算冲突，随档案一起恢复。
        else -> compareDossierData(saved, live) { a, b -> b.customTitle == null && a.copy(customTitle = null) == b }
    }
}

/** 关联会改写的条目资料是否一致。 */
internal fun sameDossierProfile(first: ScanGame, second: ScanGame): Boolean {
    fun fields(game: ScanGame) = listOf(
        game.title, game.coverUri, game.coverSource, game.vndbId, game.bangumiId, game.hikarinagiId, game.nextmoeId,
        game.metadataTitle, game.launchFile,
    ).map { it.orEmpty() }
    return fields(first) == fields(second)
}

internal fun matchDossier(game: ScanGame, dossier: ScanGame, folderOf: (String) -> String): DossierMatch {
    fun same(first: String?, second: String?) = !first.isNullOrBlank() && first == second
    if (same(game.vndbId, dossier.vndbId) || same(game.bangumiId, dossier.bangumiId) ||
        same(game.hikarinagiId, dossier.hikarinagiId) || same(game.nextmoeId, dossier.nextmoeId)
    ) return DossierMatch.SAME_WORK
    fun names(target: ScanGame) = listOfNotNull(target.title, target.metadataTitle, folderOf(target.uri))
        .map(GameSortKeys::titleKey).filter { it.isNotBlank() }.toSet()
    return if (names(game).any { it in names(dossier) }) DossierMatch.SAME_NAME else DossierMatch.NONE
}
