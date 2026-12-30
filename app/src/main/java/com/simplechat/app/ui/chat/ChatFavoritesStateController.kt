package com.simplechat.app.ui.chat

import com.simplechat.app.data.ChatRepository
import com.simplechat.app.db.FavoriteEntity
import com.simplechat.app.db.FavoriteFolderEntity
import com.simplechat.app.db.FavoriteMembershipEntity
import com.simplechat.core.chatFavoritesDispatch
import com.simplechat.core.chatFavoritesRestore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.Closeable

@Serializable
private data class FavoriteItemDto(val id: String, val messageId: String? = null)

@Serializable
private data class FavoriteFolderDto(
    val id: String,
    val name: String,
    val sortOrder: Int = 0,
    val createdAt: Long,
    val updatedAt: Long,
)

@Serializable
private data class FavoriteMembershipDto(
    val favoriteId: String,
    val folderId: String,
    val addedAt: Long,
)

@Serializable
private data class ChatFavoritesSnapshotDto(
    val favorites: List<FavoriteItemDto> = emptyList(),
    val folders: List<FavoriteFolderDto> = emptyList(),
    val memberships: List<FavoriteMembershipDto> = emptyList(),
    val messageIds: List<String> = emptyList(),
    val idByMessage: Map<String, String> = emptyMap(),
)

@Serializable
private data class SetFavoritesEvent(val type: String = "setFavorites", val favorites: List<FavoriteItemDto>)

@Serializable
private data class SetFavoriteFoldersEvent(val type: String = "setFolders", val folders: List<FavoriteFolderDto>)

@Serializable
private data class SetFavoriteMembershipsEvent(
    val type: String = "setMemberships",
    val memberships: List<FavoriteMembershipDto>,
)

internal val ChatFavoritesJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

/**
 * Rust-owned favorites observation state (`chat_runtime::p13_states::chat_favorites_state`).
 *
 * Room is still the source of truth and emits rows through the repository.
 * The controller forwards each list to Rust; Rust stores favorites/folders/
 * memberships and derives `messageIds` / `idByMessage`. The four StateFlows
 * here are the Compose observation mirrors of Rust snapshots (the old
 * `.map{...}.stateIn(...)` derivations in ChatViewModel are gone). The
 * controller holds the last canonical snapshot string; restore/dispatch go
 * through the generated UniFFI bindings (`chatFavoritesRestore` /
 * `chatFavoritesDispatch`); the snapshot is held locally with no legacy native
 * gate. Folder and membership timestamps still come from the Room rows in the
 * event payloads.
 */
class ChatFavoritesStateController(
    scope: CoroutineScope,
    repository: ChatRepository,
) : Closeable {
    private val lock = Any()
    private var snapshotJson: String? = null
    private val jobs = ArrayList<Job>()

    private val _messageIds = MutableStateFlow<Set<String>>(emptySet())
    private val _idByMessage = MutableStateFlow<Map<String, String>>(emptyMap())
    private val _folders = MutableStateFlow<List<FavoriteFolderEntity>>(emptyList())
    private val _memberships = MutableStateFlow<List<FavoriteMembershipEntity>>(emptyList())

    val messageIds: StateFlow<Set<String>> = _messageIds.asStateFlow()
    val idByMessage: StateFlow<Map<String, String>> = _idByMessage.asStateFlow()
    val folders: StateFlow<List<FavoriteFolderEntity>> = _folders.asStateFlow()
    val memberships: StateFlow<List<FavoriteMembershipEntity>> = _memberships.asStateFlow()

    init {
        val restored = chatFavoritesRestore(null)
        applySnapshot(restored)
        snapshotJson = restored
        jobs += scope.launch {
            repository.observeFavorites().collect { rows ->
                dispatchJson(
                    ChatFavoritesJson.encodeToString(
                        SetFavoritesEvent(favorites = rows.map { FavoriteItemDto(it.id, it.messageId) }),
                    ),
                )
            }
        }
        jobs += scope.launch {
            repository.observeFavoriteFolders().collect { rows ->
                dispatchJson(
                    ChatFavoritesJson.encodeToString(
                        SetFavoriteFoldersEvent(
                            folders = rows.map { FavoriteFolderDto(it.id, it.name, it.sortOrder, it.createdAt, it.updatedAt) },
                        ),
                    ),
                )
            }
        }
        jobs += scope.launch {
            repository.observeFavoriteMemberships().collect { rows ->
                dispatchJson(
                    ChatFavoritesJson.encodeToString(
                        SetFavoriteMembershipsEvent(
                            memberships = rows.map { FavoriteMembershipDto(it.favoriteId, it.folderId, it.addedAt) },
                        ),
                    ),
                )
            }
        }
    }

    private fun dispatchJson(eventJson: String) {
        synchronized(lock) {
            val current = snapshotJson ?: return
            val next = chatFavoritesDispatch(current, eventJson) ?: return
            applySnapshot(next)
            snapshotJson = next
        }
    }

    private fun applySnapshot(snapshot: String) {
        val dto = ChatFavoritesJson.decodeFromString(ChatFavoritesSnapshotDto.serializer(), snapshot)
        _messageIds.value = dto.messageIds.toSet()
        _idByMessage.value = dto.idByMessage
        _folders.value = dto.folders.map { FavoriteFolderEntity(it.id, it.name, it.sortOrder, it.createdAt, it.updatedAt) }
        _memberships.value = dto.memberships.map { FavoriteMembershipEntity(it.favoriteId, it.folderId, it.addedAt) }
    }

    override fun close() {
        jobs.forEach { it.cancel() }
        jobs.clear()
        synchronized(lock) { snapshotJson = null }
    }
}
