//! Favorites-page pure derivation: the visible favorites set, its sort order
//! and the conversation / folder display groups.
//!
//! `FavoritesScreen` used to compute all of this inline in two Compose
//! `remember` blocks (`visible` and `groups`), on top of the Kotlin
//! `sortFavorites` helper and the `FavoriteGroup` data class:
//!
//! ```text
//! visible = sortFavorites((vm.results ?: favorites).filter {
//!     filter == null || membershipsByFavorite[favorite.id].orEmpty().any { it.folderId == filter }
//! }, sortMode)
//!
//! groups  = CONVERSATION: visible.groupBy { it.conversationId }.map { (conversationId, items) ->
//!               FavoriteGroup(conversationId,
//!                             items.first().conversationTitle.takeIf { it.isNotBlank() } ?: "",
//!                             items) }
//!           FOLDER: folders.filter { filter == null || it.id == filter }.map { folder ->
//!                     FavoriteGroup(folder.id, folder.name,
//!                                   visible.filter { f -> f has a membership in folder.id },
//!                                   folderId = folder.id) }
//!                   + (only when filter == null and non-empty)
//!                     FavoriteGroup("__unfiled__", unfiledTitle,
//!                                   visible.filter { f -> f has no membership in any folder.id })
//! ```
//!
//! None of this is state: it is a pure function of the favorites rows, the
//! search-results payload, the folder rows, the memberships and the
//! favorites-page state (`folderFilter`, `groupMode`, `sortMode`, the unfiled
//! title). It now lives here and is reached through the **stateless** JNI
//! function `NativeCore.favoritesView(requestJson)`: no handle, no registry, no
//! retained state, safe from any thread and safe to call concurrently. The
//! count of stateful JNI registries therefore stays at nine. Kotlin keeps the
//! Room data payload and only maps the returned ids back to `FavoriteEntity`
//! for rendering.
//!
//! ## Wire format (camelCase, fixed and covered by tests)
//!
//! Request ([`FavoritesViewRequest`]):
//! - `favorites`: full favorites rows (`vm.favorites`), in flow order.
//!   `favoriteId` is the favorite's own id; `conversationId`,
//!   `conversationTitle`, `createdAt` (favorited time) and `messageCreatedAt`
//!   (original message time) are the only fields the derivation needs.
//! - `searchResultIds`: `null` / omitted = no active search (`vm.results ==
//!   null`, use all `favorites`). An array — including `[]` — is the ids of
//!   `vm.results` in result order. Ids that do not exist in `favorites` are
//!   ignored; `[]` therefore yields an empty view.
//! - `folders`: folder rows in display order (`id`, `name`).
//! - `memberships`: all favorite↔folder memberships (`favoriteId`, `folderId`).
//!   Duplicate rows are harmless: membership tests use "any"/"none", exactly
//!   like the old `any { ... }` / `none { ... }` filters.
//! - `folderFilter`: `null` = "all favorites"; a string is compared verbatim
//!   against `folderId` (no trimming or blank normalization here; the
//!   `FavoritesUiState` already normalizes a blank filter to `None` before it
//!   reaches this request).
//! - `groupModeId`: `CONVERSATION` or `FOLDER`. Any other value — wrong case,
//!   padding, blank, unknown — falls back to `CONVERSATION`, mirroring
//!   `FavoriteGroupMode.fromId`.
//! - `sortModeId`: `NEWEST`, `OLDEST`, `MESSAGE_NEWEST` or `MESSAGE_OLDEST`.
//!   Any other value falls back to `NEWEST`, mirroring `FavoriteSort.fromId`.
//! - `unfiledTitle`: title for the trailing `__unfiled__` group, verbatim
//!   (never trimmed; may be empty).
//!
//! Unknown request fields are ignored (forward compatibility). A missing
//! required field, a wrong field type or malformed JSON is a deserialization
//! error; the JNI entry point answers Java `null` for those and never panics.
//! The two `Option` fields may be omitted or explicitly `null`.
//!
//! Response ([`FavoritesViewResponse`]):
//! - `groups`: display order. Each group is `{key, title, folderId, itemIds}`
//!   and `itemIds` are sorted-visible ids in display order.
//! - `visibleIds`: the sorted visible favorites (`visible` in the old code), in
//!   order. `FavoritesScreen` uses it only for the old `visible.isEmpty()`
//!   empty-state check: in `FOLDER` mode a filter naming a folder that no
//!   longer exists produces `groups: []` (no folder matches and the unfiled
//!   fallback is suppressed while a filter is active) while `visibleIds` can
//!   still be non-empty — the old page rendered a blank list in that case, not
//!   the empty-state placeholder.
//!
//! ## Equivalence with the old Kotlin code
//!
//! - **Visible set.** `searchResultIds == None` starts from `favorites` in
//!   input order; `Some(ids)` starts from `ids` in result order, keeping each
//!   id that exists in `favorites` (missing ids are dropped; duplicate ids in
//!   `searchResultIds` keep the duplicate, and repeated ids in `favorites`
//!   resolve to the first matching row). The folder filter then keeps a
//!   favorite iff `folderFilter == None` or at least one of its memberships
//!   has `folderId == folderFilter` (favorites without memberships are dropped
//!   when a filter is active; memberships pointing at nonexistent folders
//!   still match their literal id). The result is sorted before grouping, so
//!   group order and item order both follow the sort.
//! - **Sort.** `created_at` is `FavoriteEntity.createdAt`, `message_created_at`
//!   is `FavoriteEntity.messageCreatedAt` (both Kotlin `Long` = Rust `i64`,
//!   compared as signed integers). The three-key ordering is:
//!
//!   | `sortModeId` | primary | secondary | tie-break |
//!   | --- | --- | --- | --- |
//!   | `NEWEST` | `createdAt` desc | `messageCreatedAt` desc | `favoriteId` desc |
//!   | `OLDEST` | `createdAt` asc | `messageCreatedAt` asc | `favoriteId` asc |
//!   | `MESSAGE_NEWEST` | `messageCreatedAt` desc | `createdAt` desc | `favoriteId` desc |
//!   | `MESSAGE_OLDEST` | `messageCreatedAt` asc | `createdAt` asc | `favoriteId` asc |
//!
//!   `favoriteId` comparisons use UTF-16 code-unit order, which is exactly
//!   Kotlin/JVM `String.compareTo`; for the ASCII UUID ids the app creates this
//!   is identical to byte order. The sort is stable, so rows whose three keys
//!   are all equal (only possible with duplicate favourite ids) keep their
//!   input order, like Kotlin's `sortedWith`.
//! - **`CONVERSATION` groups.** Groups appear in the order their conversation
//!   first occurs in the sorted visible list; items keep the sorted visible
//!   order. `key = conversationId`, `folderId = null`, and `title` is the
//!   first item's `conversationTitle` verbatim unless it is blank (Kotlin
//!   `isNotBlank`), in which case `title = ""`. A later item with a different
//!   title never affects the group title.
//! - **`FOLDER` groups.** One group per entry of `folders`, in `folders`
//!   order, including folders with no matching favorites (empty `itemIds`
//!   are kept — the old `.map` never dropped them; duplicate folder entries
//!   likewise produce one group each). When `folderFilter` is set, only the
//!   folders whose id equals it appear. `key = folder.id`, `title =
//!   folder.name` verbatim (no blank fallback here), `folderId =
//!   Some(folder.id)`. A group's items are the sorted visible favorites with
//!   at least one membership in that folder (a favorite in several folders
//!   appears in each; repeated memberships never duplicate an item).
//! - **Unfiled fallback.** Only when `folderFilter == None`: after the folder
//!   groups, if non-empty, append one group with `key = "__unfiled__"`,
//!   `title = unfiledTitle`, `folderId = null`, whose items are the sorted
//!   visible favorites with **no** membership in any id listed in `folders`.
//!   That includes favorites with no memberships at all and favorites whose
//!   memberships only point at folders that no longer exist. It is never
//!   appended under a filter (even when some visible favorites are unfiled),
//!   and never appended when empty.
//! - **Empty folder filter.** A filter naming an existing folder that has no
//!   matching favorites yields that folder's empty group (`groups` non-empty)
//!   but `visibleIds: []`; the page shows its folder-empty state because
//!   `visible` is empty — the old code behaved the same.
//! - **Missing folder filter.** A filter naming a folder id that is not in
//!   `folders` drops every folder group and suppresses unfiled, so `groups:
//!   []` even when memberships with that literal id keep `visibleIds`
//!   non-empty. In `CONVERSATION` mode the same request still groups those
//!   visible favorites normally.
//! - **Empty inputs.** No favorites, `searchResultIds = Some([])`, or no
//!   visible favorites after filtering all produce `groups: []` and
//!   `visibleIds: []` (in `FOLDER` mode with no filter and no folders, every
//!   visible favorite is unfiled, so the unfiled group still appears when
//!   there is something to show).

use serde::{Deserialize, Serialize};
use std::cmp::Ordering;
use std::collections::{HashMap, HashSet};

/// Group key of the trailing "unfiled" group in `FOLDER` mode, identical to
/// the old Kotlin literal (`"__unfiled__"`).
pub const UNFILED_GROUP_KEY: &str = "__unfiled__";

/// One favorites row reduced to the fields the view derivation reads.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct FavoriteLite {
    /// `FavoriteEntity.id` — primary key, unique for real Room rows.
    pub favorite_id: String,
    /// `FavoriteEntity.conversationId`.
    pub conversation_id: String,
    /// `FavoriteEntity.conversationTitle`.
    pub conversation_title: String,
    /// `FavoriteEntity.createdAt` (favorited time, milliseconds).
    pub created_at: i64,
    /// `FavoriteEntity.messageCreatedAt` (original message time, milliseconds).
    pub message_created_at: i64,
}

/// One favorites folder reduced to id and display name.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct FolderLite {
    /// `FavoriteFolderEntity.id`.
    pub id: String,
    /// `FavoriteFolderEntity.name`; used verbatim as the folder group title.
    pub name: String,
}

/// One favorite↔folder membership row.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct MembershipLite {
    /// `FavoriteMembershipEntity.favoriteId`.
    pub favorite_id: String,
    /// `FavoriteMembershipEntity.folderId`; may reference a folder that no
    /// longer exists in `folders` (imported/edited database) — it then simply
    /// files nothing and the favorite falls into the unfiled group.
    pub folder_id: String,
}

/// The complete input of the favorites-view derivation (one JNI round trip).
///
/// `search_result_ids` and `folder_filter` are the only optional fields and
/// may be omitted or `null`; every other field is required. See the module
/// docs for the exact semantics and fallbacks.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct FavoritesViewRequest {
    pub favorites: Vec<FavoriteLite>,
    #[serde(default)]
    pub search_result_ids: Option<Vec<String>>,
    pub folders: Vec<FolderLite>,
    pub memberships: Vec<MembershipLite>,
    #[serde(default)]
    pub folder_filter: Option<String>,
    pub group_mode_id: String,
    pub sort_mode_id: String,
    pub unfiled_title: String,
}

/// One display group in the favorites list.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct FavoriteViewGroup {
    /// Group identity: `conversationId`, `folder.id` or [`UNFILED_GROUP_KEY`].
    /// This is the old `FavoriteGroup.key`; the page's collapse key is
    /// `"${groupModeId}:${key}"`.
    pub key: String,
    /// Display title: conversation title (blank → `""`), folder name verbatim,
    /// or the request's `unfiledTitle`.
    pub title: String,
    /// `Some(folder.id)` for folder groups, `None` for conversation and
    /// unfiled groups.
    pub folder_id: Option<String>,
    /// Sorted visible favorites in this group, in display order (ids).
    pub item_ids: Vec<String>,
}

/// The derived favorites view: display groups plus the sorted visible ids.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct FavoritesViewResponse {
    /// Groups in display order; may contain empty folder groups.
    pub groups: Vec<FavoriteViewGroup>,
    /// Every visible favorite id in sorted order (the old `visible` list).
    /// Used for the page's empty-state decision; see the module docs.
    pub visible_ids: Vec<String>,
}

/// Which grouping the page asks for. Unknown ids fall back to
/// [`GroupMode::Conversation`] like `FavoriteGroupMode.fromId` in Kotlin.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum GroupMode {
    Conversation,
    Folder,
}

impl GroupMode {
    fn from_id(id: &str) -> Self {
        match id {
            "FOLDER" => Self::Folder,
            _ => Self::Conversation,
        }
    }
}

/// Which sort order the page asks for. Unknown ids fall back to
/// [`SortOrder::Newest`] like `FavoriteSort.fromId` in Kotlin.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum SortOrder {
    Newest,
    Oldest,
    MessageNewest,
    MessageOldest,
}

impl SortOrder {
    fn from_id(id: &str) -> Self {
        match id {
            "OLDEST" => Self::Oldest,
            "MESSAGE_NEWEST" => Self::MessageNewest,
            "MESSAGE_OLDEST" => Self::MessageOldest,
            _ => Self::Newest,
        }
    }
}

/// Compares two ids the way Kotlin/JVM `String.compareTo` does: by UTF-16 code
/// units (not by UTF-8 bytes). Identical for ASCII ids; this keeps the
/// `thenBy { it.id }` tie-breaker exact for non-BMP ids too.
fn compare_utf16(a: &str, b: &str) -> Ordering {
    a.encode_utf16().cmp(b.encode_utf16())
}

/// The three-key comparator of the old `sortFavorites` (see module docs for
/// the key table).
fn compare_favorites(a: &FavoriteLite, b: &FavoriteLite, sort: SortOrder) -> Ordering {
    match sort {
        SortOrder::Newest => b
            .created_at
            .cmp(&a.created_at)
            .then_with(|| b.message_created_at.cmp(&a.message_created_at))
            .then_with(|| compare_utf16(&b.favorite_id, &a.favorite_id)),
        SortOrder::Oldest => a
            .created_at
            .cmp(&b.created_at)
            .then_with(|| a.message_created_at.cmp(&b.message_created_at))
            .then_with(|| compare_utf16(&a.favorite_id, &b.favorite_id)),
        SortOrder::MessageNewest => b
            .message_created_at
            .cmp(&a.message_created_at)
            .then_with(|| b.created_at.cmp(&a.created_at))
            .then_with(|| compare_utf16(&b.favorite_id, &a.favorite_id)),
        SortOrder::MessageOldest => a
            .message_created_at
            .cmp(&b.message_created_at)
            .then_with(|| a.created_at.cmp(&b.created_at))
            .then_with(|| compare_utf16(&a.favorite_id, &b.favorite_id)),
    }
}

/// Groups memberships by favorite id. Duplicate `(favoriteId, folderId)` rows
/// are kept as duplicates in the list; every caller only asks "any" / "none"
/// / "all", so duplicates cannot change the result.
fn memberships_by_favorite(memberships: &[MembershipLite]) -> HashMap<&str, Vec<&str>> {
    let mut grouped: HashMap<&str, Vec<&str>> = HashMap::new();
    for membership in memberships {
        grouped
            .entry(membership.favorite_id.as_str())
            .or_default()
            .push(membership.folder_id.as_str());
    }
    grouped
}

/// `membershipsByFavorite[favoriteId].orEmpty().any { it.folderId == folderId }`.
fn has_membership_in<'a>(
    memberships: &HashMap<&'a str, Vec<&'a str>>,
    favorite_id: &str,
    folder_id: &str,
) -> bool {
    memberships
        .get(favorite_id)
        .is_some_and(|folders| folders.contains(&folder_id))
}

/// Kotlin `CharSequence.isBlank()`: every character satisfies Kotlin's
/// `Char.isWhitespace()`, which on the JVM is
/// `Character.isWhitespace(ch) || Character.isSpaceChar(ch)`. That set is the
/// Unicode `White_Space` set (what Rust's `char::is_whitespace` uses) plus the
/// four separators U+001C..U+001F and **minus** U+0085 (NEXT LINE), which Java
/// does not treat as whitespace. Matching this exactly keeps the
/// `conversationTitle.takeIf { it.isNotBlank() }` fallback identical for odd
/// control characters as well as for ordinary spaces/tabs/newlines.
fn kotlin_is_blank(value: &str) -> bool {
    value
        .chars()
        .all(|ch| matches!(ch, '\u{001C}'..='\u{001F}') || (ch != '\u{0085}' && ch.is_whitespace()))
}

/// `CONVERSATION` groups: first-appearance order in the sorted visible list,
/// items in sorted order, title from the first item with Kotlin's blank
/// fallback.
fn conversation_groups<'a>(visible: &[&'a FavoriteLite]) -> Vec<FavoriteViewGroup> {
    let mut groups: Vec<FavoriteViewGroup> = Vec::new();
    let mut index_by_conversation: HashMap<&'a str, usize> = HashMap::new();
    for favorite in visible {
        let index = match index_by_conversation.get(favorite.conversation_id.as_str()) {
            Some(index) => *index,
            None => {
                let index = groups.len();
                // `conversationTitle.takeIf { it.isNotBlank() } ?: ""`:
                // keep a non-blank title verbatim (not trimmed), map blank to "".
                let title = if kotlin_is_blank(&favorite.conversation_title) {
                    String::new()
                } else {
                    favorite.conversation_title.clone()
                };
                groups.push(FavoriteViewGroup {
                    key: favorite.conversation_id.clone(),
                    title,
                    folder_id: None,
                    item_ids: Vec::new(),
                });
                index_by_conversation.insert(favorite.conversation_id.as_str(), index);
                index
            }
        };
        groups[index].item_ids.push(favorite.favorite_id.clone());
    }
    groups
}

/// `FOLDER` groups plus the conditional trailing unfiled group.
fn folder_groups<'a>(
    visible: &[&'a FavoriteLite],
    request: &'a FavoritesViewRequest,
    memberships: &HashMap<&'a str, Vec<&'a str>>,
) -> Vec<FavoriteViewGroup> {
    let filter = request.folder_filter.as_deref();
    let folder_ids: HashSet<&str> = request
        .folders
        .iter()
        .map(|folder| folder.id.as_str())
        .collect();

    // Old: `folders.filter { folderFilter == null || folder.id == folderFilter }`.
    // Iterating `request.folders` (not the set) preserves `folders` order,
    // keeps empty groups and reproduces one group per folder entry.
    let mut groups: Vec<FavoriteViewGroup> = request
        .folders
        .iter()
        .filter(|folder| filter.is_none() || filter == Some(folder.id.as_str()))
        .map(|folder| FavoriteViewGroup {
            key: folder.id.clone(),
            title: folder.name.clone(),
            folder_id: Some(folder.id.clone()),
            item_ids: visible
                .iter()
                .filter(|favorite| {
                    has_membership_in(memberships, &favorite.favorite_id, &folder.id)
                })
                .map(|favorite| favorite.favorite_id.clone())
                .collect(),
        })
        .collect();

    // Old: the unfiled fallback only exists while no folder filter is active,
    // and only when it has at least one item.
    if filter.is_none() {
        // `membershipsByFavorite[favorite.id].orEmpty().none { it.folderId in folderIds }`:
        // no memberships at all, or only memberships pointing at folders that
        // are not in `folders` (dangling imports / hand-edited databases).
        let unfiled: Vec<String> = visible
            .iter()
            .filter(|favorite| {
                memberships
                    .get(favorite.favorite_id.as_str())
                    .is_none_or(|folders| folders.iter().all(|id| !folder_ids.contains(*id)))
            })
            .map(|favorite| favorite.favorite_id.clone())
            .collect();
        if !unfiled.is_empty() {
            groups.push(FavoriteViewGroup {
                key: UNFILED_GROUP_KEY.to_owned(),
                title: request.unfiled_title.clone(),
                folder_id: None,
                item_ids: unfiled,
            });
        }
    }
    groups
}

/// Derives the favorites-page view from `request` without any side effect or
/// retained state. Total over every request value: unknown mode / sort ids
/// fall back to the Kotlin `fromId` defaults rather than failing.
pub fn favorites_view(request: &FavoritesViewRequest) -> FavoritesViewResponse {
    let memberships = memberships_by_favorite(&request.memberships);

    // 1. `(vm.results ?: favorites)` before the local folder filter.
    let mut visible: Vec<&FavoriteLite> = match &request.search_result_ids {
        None => request.favorites.iter().collect(),
        Some(ids) => {
            // "按 results 顺序取存在的": existing favorites in result order;
            // missing result ids are ignored. Real favorites ids are unique, so
            // the first row for an id is the row.
            let mut by_id: HashMap<&str, &FavoriteLite> =
                HashMap::with_capacity(request.favorites.len());
            for favorite in &request.favorites {
                by_id
                    .entry(favorite.favorite_id.as_str())
                    .or_insert(favorite);
            }
            ids.iter()
                .filter_map(|id| by_id.get(id.as_str()).copied())
                .collect()
        }
    };

    // 2. `filter == null || memberships[favorite.id].orEmpty().any { it.folderId == filter }`.
    if let Some(folder_id) = request.folder_filter.as_deref() {
        visible.retain(|favorite| {
            has_membership_in(&memberships, favorite.favorite_id.as_str(), folder_id)
        });
    }

    // 3. Sort the visible set before grouping (stable, three keys).
    let sort = SortOrder::from_id(&request.sort_mode_id);
    visible.sort_by(|a, b| compare_favorites(a, b, sort));
    let visible_ids: Vec<String> = visible
        .iter()
        .map(|favorite| favorite.favorite_id.clone())
        .collect();

    // 4. Group the sorted visible set.
    let groups = match GroupMode::from_id(&request.group_mode_id) {
        GroupMode::Conversation => conversation_groups(&visible),
        GroupMode::Folder => folder_groups(&visible, request, &memberships),
    };

    FavoritesViewResponse {
        groups,
        visible_ids,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn fav(
        id: &str,
        conversation: &str,
        title: &str,
        created_at: i64,
        message_at: i64,
    ) -> FavoriteLite {
        FavoriteLite {
            favorite_id: id.to_owned(),
            conversation_id: conversation.to_owned(),
            conversation_title: title.to_owned(),
            created_at,
            message_created_at: message_at,
        }
    }

    fn folder(id: &str, name: &str) -> FolderLite {
        FolderLite {
            id: id.to_owned(),
            name: name.to_owned(),
        }
    }

    fn member(favorite_id: &str, folder_id: &str) -> MembershipLite {
        MembershipLite {
            favorite_id: favorite_id.to_owned(),
            folder_id: folder_id.to_owned(),
        }
    }

    /// Builds a request; `None` for the two optional fields is sent as an
    /// explicit JSON `null`-equivalent (`None`).
    #[allow(clippy::too_many_arguments)]
    fn request(
        favorites: Vec<FavoriteLite>,
        search_result_ids: Option<Vec<&str>>,
        folders: Vec<FolderLite>,
        memberships: Vec<MembershipLite>,
        folder_filter: Option<&str>,
        group_mode_id: &str,
        sort_mode_id: &str,
        unfiled_title: &str,
    ) -> FavoritesViewRequest {
        FavoritesViewRequest {
            favorites,
            search_result_ids: search_result_ids
                .map(|ids| ids.into_iter().map(str::to_owned).collect()),
            folders,
            memberships,
            folder_filter: folder_filter.map(str::to_owned),
            group_mode_id: group_mode_id.to_owned(),
            sort_mode_id: sort_mode_id.to_owned(),
            unfiled_title: unfiled_title.to_owned(),
        }
    }

    /// A conversation-mode request with no folders, memberships or filter.
    fn conversation(
        favorites: Vec<FavoriteLite>,
        sort_mode_id: &str,
        search_result_ids: Option<Vec<&str>>,
    ) -> FavoritesViewRequest {
        request(
            favorites,
            search_result_ids,
            Vec::new(),
            Vec::new(),
            None,
            "CONVERSATION",
            sort_mode_id,
            "未分类",
        )
    }

    /// A folder-mode request with the given folders, memberships and filter.
    fn folder_request(
        favorites: Vec<FavoriteLite>,
        folders: Vec<FolderLite>,
        memberships: Vec<MembershipLite>,
        folder_filter: Option<&str>,
        sort_mode_id: &str,
    ) -> FavoritesViewRequest {
        request(
            favorites,
            None,
            folders,
            memberships,
            folder_filter,
            "FOLDER",
            sort_mode_id,
            "未分类",
        )
    }

    fn visible(response: &FavoritesViewResponse) -> Vec<&str> {
        response.visible_ids.iter().map(String::as_str).collect()
    }

    fn keys(response: &FavoritesViewResponse) -> Vec<&str> {
        response
            .groups
            .iter()
            .map(|group| group.key.as_str())
            .collect()
    }

    fn items<'a>(response: &'a FavoritesViewResponse, key: &str) -> Vec<&'a str> {
        group(response, key)
            .item_ids
            .iter()
            .map(String::as_str)
            .collect()
    }

    fn group<'a>(response: &'a FavoritesViewResponse, key: &str) -> &'a FavoriteViewGroup {
        response
            .groups
            .iter()
            .find(|group| group.key == key)
            .unwrap_or_else(|| panic!("missing group {key:?} in {:?}", keys(response)))
    }

    /// Four favorites whose four sort orders are all distinct:
    ///
    /// | id | createdAt | messageCreatedAt |
    /// | --- | --- | --- |
    /// | a | 100 | 3000 |
    /// | b | 200 | 1000 |
    /// | c | 200 | 2000 |
    ///
    /// NEWEST = [c, b, a], OLDEST = [a, b, c], MESSAGE_NEWEST = [a, c, b],
    /// MESSAGE_OLDEST = [b, c, a]. Each lives in its own conversation, so the
    /// conversation group order mirrors the visible order.
    fn four_way_favorites() -> Vec<FavoriteLite> {
        vec![
            fav("a", "ca", "Alpha", 100, 3_000),
            fav("b", "cb", "Bravo", 200, 1_000),
            fav("c", "cc", "Charlie", 200, 2_000),
        ]
    }

    // ── Wire shape ───────────────────────────────────────────────────────────

    #[test]
    fn request_and_response_wire_shapes_are_locked_camel_case() {
        let wire_request = FavoritesViewRequest {
            favorites: vec![fav("a", "c1", "Alpha", 100, 1_000)],
            search_result_ids: Some(vec!["a".into(), "ghost".into()]),
            folders: vec![folder("f1", "Folder 1")],
            memberships: vec![member("a", "f1")],
            folder_filter: Some("f1".into()),
            group_mode_id: "FOLDER".into(),
            sort_mode_id: "OLDEST".into(),
            unfiled_title: "未分类".into(),
        };
        let request_json = serde_json::to_string(&wire_request).unwrap();
        assert_eq!(
            request_json,
            concat!(
                r#"{"favorites":[{"favoriteId":"a","conversationId":"c1","#,
                r#""conversationTitle":"Alpha","createdAt":100,"messageCreatedAt":1000}],"#,
                r#""searchResultIds":["a","ghost"],"folders":[{"id":"f1","name":"Folder 1"}],"#,
                r#""memberships":[{"favoriteId":"a","folderId":"f1"}],"folderFilter":"f1","#,
                r#""groupModeId":"FOLDER","sortModeId":"OLDEST","unfiledTitle":"未分类"}"#,
            )
        );
        assert_eq!(
            serde_json::from_str::<FavoritesViewRequest>(&request_json).unwrap(),
            wire_request
        );

        let response = favorites_view(&wire_request);
        let response_json = serde_json::to_string(&response).unwrap();
        // `folderId` is always present (null for non-folder groups); `itemIds`
        // and `visibleIds` follow the Rust declaration order.
        assert_eq!(
            response_json,
            concat!(
                r#"{"groups":[{"key":"f1","title":"Folder 1","folderId":"f1","itemIds":["a"]}],"#,
                r#""visibleIds":["a"]}"#,
            )
        );
        assert_eq!(
            serde_json::from_str::<FavoritesViewResponse>(&response_json).unwrap(),
            response
        );

        // An unfiled group serializes `"folderId":null` explicitly too.
        let unfiled = favorites_view(&request(
            vec![fav("a", "c1", "Alpha", 100, 1_000)],
            None,
            vec![folder("f1", "Folder 1")],
            Vec::new(),
            None,
            "FOLDER",
            "NEWEST",
            "未分类",
        ));
        assert_eq!(
            serde_json::to_string(&unfiled).unwrap(),
            concat!(
                r#"{"groups":[{"key":"f1","title":"Folder 1","folderId":"f1","itemIds":[]},"#,
                r#"{"key":"__unfiled__","title":"未分类","folderId":null,"itemIds":["a"]}],"#,
                r#""visibleIds":["a"]}"#,
            )
        );
    }

    #[test]
    fn optional_fields_may_be_omitted_and_unknown_fields_are_ignored() {
        // Only the two `Option` fields are optional; omit both and add a field
        // from a future version. Unknown fields are ignored.
        let parsed: FavoritesViewRequest = serde_json::from_str(concat!(
            r#"{"favorites":[{"favoriteId":"a","conversationId":"c1","#,
            r#""conversationTitle":"Alpha","createdAt":1,"messageCreatedAt":2}],"#,
            r#""folders":[],"memberships":[],"groupModeId":"CONVERSATION","#,
            r#""sortModeId":"NEWEST","unfiledTitle":"U","futureField":{"x":1}}"#,
        ))
        .unwrap();
        assert_eq!(parsed.search_result_ids, None);
        assert_eq!(parsed.folder_filter, None);
        let derived = favorites_view(&parsed);
        assert_eq!(visible(&derived), ["a"]);
        assert_eq!(keys(&derived), ["c1"]);
        assert_eq!(group(&derived, "c1").title, "Alpha");

        // Explicit nulls decode to the same `None` values.
        let explicit: FavoritesViewRequest = serde_json::from_str(concat!(
            r#"{"favorites":[],"searchResultIds":null,"folders":[],"memberships":[],"#,
            r#""folderFilter":null,"groupModeId":"FOLDER","sortModeId":"OLDEST","#,
            r#""unfiledTitle":""}"#,
        ))
        .unwrap();
        assert_eq!(explicit.search_result_ids, None);
        assert_eq!(explicit.folder_filter, None);
    }

    #[test]
    fn malformed_requests_are_rejected_by_serde() {
        // Missing required fields (everything except the two Options).
        let base: serde_json::Value = serde_json::from_str(
            r#"{"favorites":[],"folders":[],"memberships":[],"groupModeId":"CONVERSATION","sortModeId":"NEWEST","unfiledTitle":"U"}"#,
        )
        .unwrap();
        for missing in [
            "favorites",
            "folders",
            "memberships",
            "groupModeId",
            "sortModeId",
            "unfiledTitle",
        ] {
            let mut object = base.as_object().unwrap().clone();
            object.remove(missing);
            let json = serde_json::Value::Object(object).to_string();
            assert!(
                serde_json::from_str::<FavoritesViewRequest>(&json).is_err(),
                "missing {missing} must be rejected: {json}"
            );
        }

        // Wrong shapes / wrong field types.
        for bad in [
            "null",
            "[]",
            "not json",
            r#"{"favorites":{},"folders":[],"memberships":[],"groupModeId":"CONVERSATION","sortModeId":"NEWEST","unfiledTitle":"U"}"#,
            r#"{"favorites":[],"folders":[],"memberships":[],"groupModeId":1,"sortModeId":"NEWEST","unfiledTitle":"U"}"#,
            r#"{"favorites":[],"folders":[],"memberships":[],"groupModeId":"CONVERSATION","sortModeId":"NEWEST","unfiledTitle":"U","searchResultIds":"a"}"#,
            r#"{"favorites":[],"folders":[],"memberships":[],"groupModeId":"CONVERSATION","sortModeId":"NEWEST","unfiledTitle":"U","folderFilter":3}"#,
            r#"{"favorites":[{"favoriteId":"a"}],"folders":[],"memberships":[],"groupModeId":"CONVERSATION","sortModeId":"NEWEST","unfiledTitle":"U"}"#,
        ] {
            assert!(
                serde_json::from_str::<FavoritesViewRequest>(bad).is_err(),
                "bad request must be rejected: {bad}"
            );
        }
    }

    // ── Sorting: every mode, secondary key, id tie-break, stability ──────────

    #[test]
    fn every_sort_mode_id_is_recognized_with_the_expected_order() {
        let favorites = four_way_favorites();
        let expected = [
            ("NEWEST", ["c", "b", "a"]),
            ("OLDEST", ["a", "b", "c"]),
            ("MESSAGE_NEWEST", ["a", "c", "b"]),
            ("MESSAGE_OLDEST", ["b", "c", "a"]),
        ];
        for (sort_mode_id, order) in expected {
            let response = favorites_view(&conversation(favorites.clone(), sort_mode_id, None));
            assert_eq!(visible(&response), order, "sort {sort_mode_id}");
            // Conversation groups appear in first-appearance order of the
            // sorted visible list and each holds its sorted items.
            let expected_keys: Vec<String> = order.iter().map(|id| format!("c{id}")).collect();
            let actual_keys: Vec<&str> = keys(&response);
            assert_eq!(actual_keys, expected_keys, "sort {sort_mode_id}");
            for id in order {
                let cid = format!("c{id}");
                assert_eq!(items(&response, &cid), [id], "sort {sort_mode_id}");
            }
        }
    }

    #[test]
    fn favorite_time_is_the_primary_key_and_message_time_breaks_its_ties() {
        // x and y share createdAt; x has the newer original message.
        let x = fav("x", "cx", "X", 500, 900);
        let y = fav("y", "cy", "Y", 500, 300);
        // p and q share messageCreatedAt; q has the newer favorite time.
        let p = fav("p", "cp", "P", 50, 700);
        let q = fav("q", "cq", "Q", 60, 700);
        let all = vec![x, y, p, q];

        // NEWEST: primary createdAt desc → x/y(500) by message desc →
        // x(900), y(300), then q(60), p(50): [x, y, q, p].
        assert_eq!(
            visible(&favorites_view(&conversation(all.clone(), "NEWEST", None))),
            ["x", "y", "q", "p"]
        );
        // OLDEST: createdAt asc is p(50), q(60), then x/y(500) by message asc
        // → y(300), x(900): [p, q, y, x].
        assert_eq!(
            visible(&favorites_view(&conversation(all.clone(), "OLDEST", None))),
            ["p", "q", "y", "x"]
        );
        // MESSAGE_NEWEST: x(900), then p/q(700) by createdAt desc → q(60),
        // p(50), then y(300) → [x, q, p, y].
        assert_eq!(
            visible(&favorites_view(&conversation(
                all.clone(),
                "MESSAGE_NEWEST",
                None
            ))),
            ["x", "q", "p", "y"]
        );
        // MESSAGE_OLDEST: y(300), then p/q(700) by createdAt asc → p(50),
        // q(60), then x(900) → [y, p, q, x].
        assert_eq!(
            visible(&favorites_view(&conversation(all, "MESSAGE_OLDEST", None))),
            ["y", "p", "q", "x"]
        );

        // The old FavoriteSortTest fixture: same favorited time, x has the
        // newer message. NEWEST puts x first; OLDEST puts y first.
        let same_time = vec![fav("x", "cx", "X", 500, 900), fav("y", "cy", "Y", 500, 300)];
        assert_eq!(
            visible(&favorites_view(&conversation(
                same_time.clone(),
                "NEWEST",
                None
            ))),
            ["x", "y"]
        );
        assert_eq!(
            visible(&favorites_view(&conversation(same_time, "OLDEST", None))),
            ["y", "x"]
        );
    }

    #[test]
    fn id_is_the_final_tie_breaker_with_the_mode_direction() {
        // All times equal: NEWEST / MESSAGE_NEWEST order ids descending,
        // OLDEST / MESSAGE_OLDEST ascending, independent of input order.
        let forward = vec![
            fav("a", "ca", "A", 1, 1),
            fav("b", "cb", "B", 1, 1),
            fav("c", "cc", "C", 1, 1),
        ];
        let reversed = forward.iter().cloned().rev().collect::<Vec<_>>();
        for items in [forward, reversed] {
            for (sort_mode_id, expected) in [
                ("NEWEST", ["c", "b", "a"]),
                ("OLDEST", ["a", "b", "c"]),
                ("MESSAGE_NEWEST", ["c", "b", "a"]),
                ("MESSAGE_OLDEST", ["a", "b", "c"]),
            ] {
                assert_eq!(
                    visible(&favorites_view(&conversation(
                        items.clone(),
                        sort_mode_id,
                        None
                    ))),
                    expected,
                    "sort {sort_mode_id}"
                );
            }
        }

        // The old FavoriteSortTest `tied` fixture: both times equal and the
        // input order reversed does not change the output.
        let tied = vec![fav("b", "cb", "B", 1, 1), fav("a", "ca", "A", 1, 1)];
        let first = favorites_view(&conversation(tied.clone(), "NEWEST", None));
        let second = favorites_view(&conversation(
            tied.into_iter().rev().collect(),
            "NEWEST",
            None,
        ));
        assert_eq!(visible(&first), ["b", "a"]);
        assert_eq!(visible(&first), visible(&second));
    }

    #[test]
    fn id_tie_break_uses_utf16_code_unit_order_like_kotlin() {
        // U+E000 is a single UTF-16 unit 0xE000; U+1F600 is the surrogate pair
        // D83D DE00. Kotlin compares strings by UTF-16 unit, so U+E000 > 😀;
        // a UTF-8 byte comparison would instead put U+E000 (EE 80 80) before
        // 😀 (F0 9F 98 80). The id tie-break follows Kotlin.
        let e000 = "\u{E000}";
        let emoji = "\u{1F600}";
        let items = vec![
            fav(e000, "ce", "BMP", 1, 1),
            fav(emoji, "cf", "Astral", 1, 1),
        ];
        // Descending id: U+E000 first for NEWEST / MESSAGE_NEWEST.
        assert_eq!(
            visible(&favorites_view(&conversation(
                items.clone(),
                "NEWEST",
                None
            ))),
            [e000, emoji]
        );
        assert_eq!(
            visible(&favorites_view(&conversation(
                items.clone(),
                "MESSAGE_NEWEST",
                None
            ))),
            [e000, emoji]
        );
        // Ascending id: the surrogate pair sorts first for OLDEST / MESSAGE_OLDEST.
        assert_eq!(
            visible(&favorites_view(&conversation(
                items.clone(),
                "OLDEST",
                None
            ))),
            [emoji, e000]
        );
        assert_eq!(
            visible(&favorites_view(&conversation(
                items,
                "MESSAGE_OLDEST",
                None
            ))),
            [emoji, e000]
        );
    }

    #[test]
    fn timestamps_are_compared_as_signed_integers() {
        let negatives = vec![
            fav("newer", "c1", "Newer", -10, i64::MAX),
            fav("oldest", "c2", "Oldest", i64::MIN, i64::MIN),
            fav("zero", "c3", "Zero", 0, -1),
        ];
        assert_eq!(
            visible(&favorites_view(&conversation(
                negatives.clone(),
                "NEWEST",
                None
            ))),
            ["zero", "newer", "oldest"]
        );
        assert_eq!(
            visible(&favorites_view(&conversation(
                negatives.clone(),
                "OLDEST",
                None
            ))),
            ["oldest", "newer", "zero"]
        );
        assert_eq!(
            visible(&favorites_view(&conversation(
                negatives.clone(),
                "MESSAGE_NEWEST",
                None
            ))),
            ["newer", "zero", "oldest"]
        );
        assert_eq!(
            visible(&favorites_view(&conversation(
                negatives,
                "MESSAGE_OLDEST",
                None
            ))),
            ["oldest", "zero", "newer"]
        );
    }

    #[test]
    fn full_key_ties_are_stable_and_duplicate_favorite_rows_are_kept() {
        // Duplicate favourite ids cannot come from Room (primary key), but the
        // old `sortedWith` was stable and kept both rows. The derivation does
        // the same: identical keys keep input order and both rows stay.
        let first = fav("dup", "c1", "First title", 10, 20);
        let second = fav("dup", "c1", "Second title", 10, 20);
        let forward = favorites_view(&conversation(
            vec![first.clone(), second.clone()],
            "NEWEST",
            None,
        ));
        let backward = favorites_view(&conversation(vec![second, first], "NEWEST", None));
        assert_eq!(visible(&forward), ["dup", "dup"]);
        assert_eq!(visible(&backward), ["dup", "dup"]);
        // One group, both rows, title from whichever row sorted first.
        assert_eq!(keys(&forward), ["c1"]);
        assert_eq!(items(&forward, "c1"), ["dup", "dup"]);
        assert_eq!(group(&forward, "c1").title, "First title");
        assert_eq!(group(&backward, "c1").title, "Second title");
    }

    // ── CONVERSATION groups ──────────────────────────────────────────────────

    #[test]
    fn conversation_groups_follow_sorted_visible_order_and_first_appearance() {
        // a: c1 old; b: c2 newest; c: c1 newest; d: c2 older.
        let favorites = vec![
            fav("a", "c1", "Old c1 title", 100, 1_000),
            fav("b", "c2", "Two", 400, 4_000),
            fav("c", "c1", "One changed", 300, 3_000),
            fav("d", "c2", "Two changed", 200, 2_000),
        ];
        let response = favorites_view(&conversation(favorites, "NEWEST", None));
        // NEWEST visible: b(c2), c(c1), d(c2), a(c1).
        assert_eq!(visible(&response), ["b", "c", "d", "a"]);
        // First appearance in the sorted list: c2 then c1.
        assert_eq!(keys(&response), ["c2", "c1"]);
        assert_eq!(items(&response, "c2"), ["b", "d"]);
        assert_eq!(items(&response, "c1"), ["c", "a"]);
        assert_eq!(group(&response, "c2").title, "Two");
        assert_eq!(group(&response, "c1").title, "One changed");
        // Conversation groups never carry a folderId.
        assert!(response
            .groups
            .iter()
            .all(|group| group.folder_id.is_none()));
        assert_eq!(group(&response, "c2").folder_id, None);
    }

    #[test]
    fn conversation_group_title_comes_from_the_first_sorted_item_with_blank_fallback() {
        let favorites = vec![
            // c1: the newest item has a non-blank title with padding — kept verbatim.
            fav("x", "c1", "  Spaced  ", 300, 3_000),
            fav("y", "c1", "Other title", 100, 1_000),
            // c2: the newest item's title is blank → "", even though the older
            // item has a real title.
            fav("z", "c2", "   ", 200, 2_000),
            fav("w", "c2", "Not used", 50, 500),
            // c3: a non-breaking space is blank for Kotlin `isNotBlank`, too.
            fav("n", "c3", "\u{00A0}", 150, 1_500),
        ];
        let response = favorites_view(&conversation(favorites, "NEWEST", None));
        assert_eq!(visible(&response), ["x", "z", "n", "y", "w"]);
        assert_eq!(keys(&response), ["c1", "c2", "c3"]);
        assert_eq!(group(&response, "c1").title, "  Spaced  ");
        assert_eq!(group(&response, "c2").title, "");
        assert_eq!(group(&response, "c3").title, "");
        // Item order and membership are unaffected by the title fallback.
        assert_eq!(items(&response, "c2"), ["z", "w"]);
        // A conversation whose title is already empty stays "".
        let empty_title = favorites_view(&conversation(
            vec![fav("e", "c4", "", 1, 1)],
            "NEWEST",
            None,
        ));
        assert_eq!(group(&empty_title, "c4").title, "");
        // Non-ASCII conversation ids and titles pass through unchanged.
        let unicode = favorites_view(&conversation(
            vec![fav("u", "会话-🎉", " 标题 🎉 ", 1, 1)],
            "NEWEST",
            None,
        ));
        assert_eq!(keys(&unicode), ["会话-🎉"]);
        assert_eq!(group(&unicode, "会话-🎉").title, " 标题 🎉 ");
    }

    #[test]
    fn conversation_title_blank_test_matches_kotlin_whitespace_for_control_characters() {
        // Kotlin's `isBlank` = `Character.isWhitespace || Character.isSpaceChar`:
        // U+0085 (NEXT LINE) is NOT whitespace for Kotlin, while U+001C..U+001F
        // (file/group/record/unit separators) ARE. Rust's `char::is_whitespace`
        // agrees on all ordinary whitespace but differs on exactly these, so the
        // helper mirrors Kotlin instead of using `str::trim`.
        let favorites = vec![
            fav("nel", "c1", "\u{0085}", 200, 2_000),
            fav("fs", "c2", "\u{001C}", 100, 1_000),
            fav("fs-space", "c3", "\u{001C}  ", 50, 500),
        ];
        let response = favorites_view(&conversation(favorites, "NEWEST", None));
        assert_eq!(
            group(&response, "c1").title,
            "\u{0085}",
            "NEXT LINE is not blank for Kotlin isNotBlank"
        );
        assert_eq!(
            group(&response, "c2").title,
            "",
            "U+001C is blank for Kotlin"
        );
        assert_eq!(
            group(&response, "c3").title,
            "",
            "U+001C plus spaces is blank for Kotlin"
        );
    }

    // ── FOLDER groups ────────────────────────────────────────────────────────

    #[test]
    fn folder_mode_lists_every_folder_in_order_including_empty_ones_and_unfiled_last() {
        let favorites = vec![
            fav("a", "c1", "A", 400, 4_000),
            fav("b", "c2", "B", 300, 3_000),
            fav("c", "c3", "C", 200, 2_000),
            fav("d", "c4", "D", 100, 1_000),
        ];
        let folders = vec![
            folder("f2", "Second"),
            folder("f3", "Empty"),
            folder("f1", "First"),
        ];
        let memberships = vec![
            member("a", "f1"),
            member("b", "f2"),
            member("b", "f1"),
            // c has no memberships at all.
            // d only belongs to a folder that no longer exists.
            member("d", "ghost"),
            // Membership rows for unknown favorites are harmless.
            member("missing-favorite", "f1"),
        ];
        let response = favorites_view(&folder_request(
            favorites,
            folders,
            memberships,
            None,
            "NEWEST",
        ));
        assert_eq!(visible(&response), ["a", "b", "c", "d"]);
        // Folders in request order, the empty folder kept, unfiled last.
        assert_eq!(keys(&response), ["f2", "f3", "f1", "__unfiled__"]);
        assert_eq!(items(&response, "f2"), ["b"]);
        assert_eq!(items(&response, "f3"), Vec::<&str>::new());
        assert_eq!(items(&response, "f1"), ["a", "b"]);
        assert_eq!(items(&response, "__unfiled__"), ["c", "d"]);

        // Titles: folder names verbatim; unfiled title from the request.
        assert_eq!(group(&response, "f2").title, "Second");
        assert_eq!(group(&response, "f3").title, "Empty");
        assert_eq!(group(&response, "f1").title, "First");
        assert_eq!(group(&response, "__unfiled__").title, "未分类");

        // folderId: Some(folder id) for folder groups, None for unfiled.
        assert_eq!(group(&response, "f2").folder_id.as_deref(), Some("f2"));
        assert_eq!(group(&response, "f3").folder_id.as_deref(), Some("f3"));
        assert_eq!(group(&response, "f1").folder_id.as_deref(), Some("f1"));
        assert_eq!(group(&response, "__unfiled__").folder_id, None);
    }

    #[test]
    fn folder_group_items_follow_sorted_visible_order_not_folders_or_membership_order() {
        // Visible NEWEST order is b(400), c(300), a(100); folder f1 contains
        // a (membership listed first) and b, listed here as [a, b] in
        // membership order — the group must still read [b, a].
        let favorites = vec![
            fav("a", "c1", "A", 100, 1_000),
            fav("b", "c2", "B", 400, 4_000),
            fav("c", "c3", "C", 300, 3_000),
        ];
        let folders = vec![folder("f1", "F1"), folder("f2", "F2")];
        let memberships = vec![
            member("a", "f1"),
            member("c", "f1"),
            member("b", "f1"),
            member("b", "f2"),
            member("a", "f2"),
        ];
        let newest = favorites_view(&folder_request(
            favorites.clone(),
            folders.clone(),
            memberships.clone(),
            None,
            "NEWEST",
        ));
        assert_eq!(visible(&newest), ["b", "c", "a"]);
        assert_eq!(items(&newest, "f1"), ["b", "c", "a"]);
        assert_eq!(items(&newest, "f2"), ["b", "a"]);
        // No unfiled group here: every visible favorite is filed.
        assert_eq!(keys(&newest), ["f1", "f2"]);

        // The same membership data under OLDEST reverses the item order.
        let oldest = favorites_view(&folder_request(
            favorites,
            folders,
            memberships,
            None,
            "OLDEST",
        ));
        assert_eq!(visible(&oldest), ["a", "c", "b"]);
        assert_eq!(items(&oldest, "f1"), ["a", "c", "b"]);
        assert_eq!(items(&oldest, "f2"), ["a", "b"]);
    }

    #[test]
    fn a_favorite_in_several_folders_appears_in_each_once_even_with_duplicate_memberships() {
        let favorites = vec![
            fav("a", "c1", "A", 300, 3_000),
            fav("b", "c2", "B", 200, 2_000),
        ];
        let folders = vec![folder("f1", "F1"), folder("f2", "F2")];
        let memberships = vec![
            member("a", "f1"),
            member("a", "f1"), // duplicate membership row
            member("a", "f2"),
            member("a", "f1"), // and again
            member("b", "f1"),
            member("b", "f1"),
        ];
        let response = favorites_view(&folder_request(
            favorites,
            folders,
            memberships,
            None,
            "NEWEST",
        ));
        assert_eq!(visible(&response), ["a", "b"]);
        assert_eq!(items(&response, "f1"), ["a", "b"]);
        assert_eq!(items(&response, "f2"), ["a"]);
        // Everything is filed in an existing folder → no unfiled group.
        assert_eq!(keys(&response), ["f1", "f2"]);
    }

    #[test]
    fn folder_filter_keeps_only_that_folder_and_never_appends_unfiled() {
        let favorites = vec![
            fav("a", "c1", "A", 400, 4_000),
            fav("b", "c2", "B", 300, 3_000),
            fav("c", "c3", "C", 200, 2_000),
            fav("d", "c4", "D", 100, 1_000),
        ];
        let folders = vec![
            folder("f2", "Second"),
            folder("f3", "Empty"),
            folder("f1", "First"),
        ];
        let memberships = vec![
            member("a", "f1"),
            member("b", "f2"),
            member("b", "f1"),
            member("d", "ghost"),
        ];
        let make = |filter: &str| {
            folder_request(
                favorites.clone(),
                folders.clone(),
                memberships.clone(),
                Some(filter),
                "NEWEST",
            )
        };

        let f1 = favorites_view(&make("f1"));
        assert_eq!(visible(&f1), ["a", "b"]);
        assert_eq!(keys(&f1), ["f1"]);
        assert_eq!(items(&f1, "f1"), ["a", "b"]);
        assert_eq!(group(&f1, "f1").folder_id.as_deref(), Some("f1"));

        let f2 = favorites_view(&make("f2"));
        assert_eq!(visible(&f2), ["b"]);
        assert_eq!(keys(&f2), ["f2"]);
        assert_eq!(items(&f2, "f2"), ["b"]);

        // An existing but empty folder still appears as an empty group; the
        // visible set is empty (the old page showed its folder-empty state).
        let f3 = favorites_view(&make("f3"));
        assert_eq!(visible(&f3), Vec::<&str>::new());
        assert_eq!(keys(&f3), ["f3"]);
        assert_eq!(items(&f3, "f3"), Vec::<&str>::new());

        // Selecting an existing folder excludes every unfiled favorite (c has
        // no memberships; d only belongs to a missing folder) even though the
        // unfiled fallback is non-empty in the unfiltered view.
        let unfiltered = favorites_view(&folder_request(
            favorites.clone(),
            folders.clone(),
            memberships.clone(),
            None,
            "NEWEST",
        ));
        assert_eq!(items(&unfiltered, "__unfiled__"), ["c", "d"]);
        assert!(!keys(&f1).contains(&"__unfiled__"));
        assert!(!keys(&f2).contains(&"__unfiled__"));
        assert!(!keys(&f3).contains(&"__unfiled__"));
    }

    #[test]
    fn missing_folder_filter_keeps_matching_memberships_but_emits_no_folder_groups() {
        // The filter names a folder absent from `folders`, but memberships with
        // that literal id still exist (imported / hand-edited database).
        let favorites = vec![
            fav("a", "c1", "A", 300, 3_000),
            fav("b", "c2", "B", 200, 2_000),
        ];
        let folders = vec![folder("f1", "First")];
        let memberships = vec![member("a", "ghost"), member("b", "f1")];

        let folder_mode = favorites_view(&folder_request(
            favorites.clone(),
            folders.clone(),
            memberships.clone(),
            Some("ghost"),
            "NEWEST",
        ));
        // visible filter matches the literal membership id, so a stays visible,
        // but no folder group can be built and unfiled is suppressed under a
        // filter: groups is empty while visibleIds is not.
        assert_eq!(visible(&folder_mode), ["a"]);
        assert_eq!(keys(&folder_mode), Vec::<&str>::new());

        // The same request in CONVERSATION mode still groups the visible item.
        let conversation_mode = favorites_view(&request(
            favorites.clone(),
            None,
            folders.clone(),
            memberships.clone(),
            Some("ghost"),
            "CONVERSATION",
            "NEWEST",
            "未分类",
        ));
        assert_eq!(visible(&conversation_mode), ["a"]);
        assert_eq!(keys(&conversation_mode), ["c1"]);
        assert_eq!(items(&conversation_mode, "c1"), ["a"]);
        assert_eq!(group(&conversation_mode, "c1").title, "A");

        // If no membership carries the missing id either, nothing is visible
        // and the old page showed its folder-empty state.
        let nothing = favorites_view(&folder_request(
            favorites,
            folders,
            memberships,
            Some("ghost-2"),
            "NEWEST",
        ));
        assert_eq!(visible(&nothing), Vec::<&str>::new());
        assert_eq!(keys(&nothing), Vec::<&str>::new());
    }

    #[test]
    fn folder_filter_is_matched_verbatim_without_trimming_or_blank_normalization() {
        // `FavoritesUiState` normalizes blank filters to None before they reach
        // this request; the pure derivation itself compares the id literally,
        // exactly like the old `it.folderId == filter`.
        let favorites = vec![
            fav("a", "ca", "A", 300, 3_000),
            fav("b", "cb", "B", 200, 2_000),
            fav("c", "cc", "C", 100, 1_000),
        ];
        let folders = vec![
            folder("f1", "F1"),
            folder(" f1 ", "Padded"),
            folder("", "Blank id"),
        ];
        let memberships = vec![member("a", "f1"), member("b", " f1 "), member("c", "")];

        let spaced = favorites_view(&folder_request(
            favorites.clone(),
            folders.clone(),
            memberships.clone(),
            Some(" f1 "),
            "NEWEST",
        ));
        assert_eq!(visible(&spaced), ["b"]);
        assert_eq!(keys(&spaced), [" f1 "]);
        assert_eq!(items(&spaced, " f1 "), ["b"]);

        let upper = favorites_view(&folder_request(
            favorites.clone(),
            folders.clone(),
            memberships.clone(),
            Some("F1"),
            "NEWEST",
        ));
        assert_eq!(visible(&upper), Vec::<&str>::new());
        assert_eq!(keys(&upper), Vec::<&str>::new());

        // A literal empty-string filter would match only memberships stored
        // with an empty folder id (never sent by the normalized UI state).
        let blank = favorites_view(&folder_request(
            favorites,
            folders,
            memberships,
            Some(""),
            "NEWEST",
        ));
        assert_eq!(visible(&blank), ["c"]);
        assert_eq!(keys(&blank), [""]);
        assert_eq!(items(&blank, ""), ["c"]);
    }

    #[test]
    fn folder_mode_with_no_folders_puts_every_visible_favorite_in_unfiled() {
        let favorites = vec![
            fav("a", "c1", "A", 200, 2_000),
            fav("b", "c2", "B", 100, 1_000),
        ];
        let unfiltered = favorites_view(&folder_request(
            favorites.clone(),
            Vec::new(),
            vec![member("a", "ghost")],
            None,
            "NEWEST",
        ));
        assert_eq!(visible(&unfiltered), ["a", "b"]);
        assert_eq!(keys(&unfiltered), ["__unfiled__"]);
        assert_eq!(items(&unfiltered, "__unfiled__"), ["a", "b"]);
        assert_eq!(group(&unfiltered, "__unfiled__").title, "未分类");
        assert_eq!(group(&unfiltered, "__unfiled__").folder_id, None);

        // With a filter there are no folder groups and no unfiled fallback.
        let filtered = favorites_view(&folder_request(
            favorites.clone(),
            Vec::new(),
            vec![member("a", "ghost")],
            Some("ghost"),
            "NEWEST",
        ));
        assert_eq!(visible(&filtered), ["a"]);
        assert_eq!(keys(&filtered), Vec::<&str>::new());

        // No favorites at all → no unfiled group either.
        let empty = favorites_view(&folder_request(
            Vec::new(),
            Vec::new(),
            Vec::new(),
            None,
            "NEWEST",
        ));
        assert_eq!(keys(&empty), Vec::<&str>::new());
        assert_eq!(visible(&empty), Vec::<&str>::new());
    }

    #[test]
    fn duplicate_folder_entries_still_produce_one_group_per_entry_and_titles_are_verbatim() {
        // The old `.map` over `folders` produced a group for every entry, even
        // with a repeated id; titles were `folder.name` without a blank
        // fallback (the UI applies its own `ifBlank` when rendering).
        let favorites = vec![fav("a", "c1", "A", 1, 1)];
        let folders = vec![
            folder("f1", "First name"),
            folder("f1", "Second name"),
            folder("blank", "   "),
        ];
        let memberships = vec![member("a", "f1")];
        let response = favorites_view(&folder_request(
            favorites,
            folders,
            memberships,
            None,
            "NEWEST",
        ));
        assert_eq!(keys(&response), ["f1", "f1", "blank"]);
        assert_eq!(response.groups.len(), 3);
        assert_eq!(response.groups[0].title, "First name");
        assert_eq!(response.groups[0].folder_id.as_deref(), Some("f1"));
        assert_eq!(items(&response, "f1"), ["a"]);
        assert_eq!(response.groups[1].title, "Second name");
        assert_eq!(response.groups[1].folder_id.as_deref(), Some("f1"));
        assert_eq!(response.groups[1].item_ids, ["a"]);
        assert_eq!(response.groups[2].title, "   ");
        assert_eq!(response.groups[2].item_ids, Vec::<String>::new());
        // `a` is filed in f1, so it is not unfiled even though "blank" is empty.
        assert!(!keys(&response).contains(&"__unfiled__"));
    }

    #[test]
    fn unfiled_title_is_passed_through_verbatim_and_only_rendered_when_unfiled_is_non_empty() {
        let favorites = vec![fav("a", "c1", "A", 1, 1)];
        let with_unfiled = request(
            favorites.clone(),
            None,
            vec![folder("f1", "F1")],
            Vec::new(),
            None,
            "FOLDER",
            "NEWEST",
            "  Uncategorised  ",
        );
        let response = favorites_view(&with_unfiled);
        assert_eq!(keys(&response), ["f1", "__unfiled__"]);
        assert_eq!(group(&response, "__unfiled__").title, "  Uncategorised  ");

        // An empty title is kept as "" (the UI decides what to display).
        let empty_title = request(
            favorites.clone(),
            None,
            vec![folder("f1", "F1")],
            Vec::new(),
            None,
            "FOLDER",
            "NEWEST",
            "",
        );
        assert_eq!(
            group(&favorites_view(&empty_title), "__unfiled__").title,
            ""
        );

        // No unfiled items → the unfiled title is never rendered as a group.
        let no_unfiled = request(
            favorites,
            None,
            vec![folder("f1", "F1")],
            vec![member("a", "f1")],
            None,
            "FOLDER",
            "NEWEST",
            "Unused title",
        );
        assert_eq!(keys(&favorites_view(&no_unfiled)), ["f1"]);
        // CONVERSATION mode ignores the unfiled title entirely.
        let conversation_mode = request(
            vec![fav("a", "c1", "A", 1, 1)],
            None,
            vec![folder("f1", "F1")],
            Vec::new(),
            None,
            "CONVERSATION",
            "NEWEST",
            "Unused title",
        );
        let conversation_response = favorites_view(&conversation_mode);
        assert_eq!(keys(&conversation_response), ["c1"]);
        assert!(!keys(&conversation_response).contains(&"__unfiled__"));
    }

    // ── Search results ───────────────────────────────────────────────────────

    #[test]
    fn search_results_restrict_and_order_the_visible_set_before_sorting() {
        let favorites = four_way_favorites();
        // Results order [a, c, ghost]: ghost is ignored; the surviving a and c
        // are still sorted by the active sort, never by result order.
        let search = Some(vec!["a", "c", "ghost"]);
        let newest = favorites_view(&conversation(favorites.clone(), "NEWEST", search.clone()));
        assert_eq!(visible(&newest), ["c", "a"]);
        assert_eq!(keys(&newest), ["cc", "ca"]);

        let oldest = favorites_view(&conversation(favorites.clone(), "OLDEST", search.clone()));
        assert_eq!(visible(&oldest), ["a", "c"]);
        assert_eq!(keys(&oldest), ["ca", "cc"]);

        // Result order alone does not decide: MESSAGE_NEWEST puts a(3000)
        // before c(2000), MESSAGE_OLDEST the other way around.
        assert_eq!(
            visible(&favorites_view(&conversation(
                favorites.clone(),
                "MESSAGE_NEWEST",
                Some(vec!["c", "a"])
            ))),
            ["a", "c"]
        );
        assert_eq!(
            visible(&favorites_view(&conversation(
                favorites.clone(),
                "MESSAGE_OLDEST",
                Some(vec!["c", "a"])
            ))),
            ["c", "a"]
        );

        // A result id that is not a favorite is simply skipped.
        let all_missing = favorites_view(&conversation(
            favorites.clone(),
            "NEWEST",
            Some(vec!["ghost-1", "ghost-2"]),
        ));
        assert_eq!(visible(&all_missing), Vec::<&str>::new());
        assert_eq!(keys(&all_missing), Vec::<&str>::new());

        // `Some([])` means "search returned nothing", distinct from `None`.
        let empty_results =
            favorites_view(&conversation(favorites.clone(), "NEWEST", Some(Vec::new())));
        assert_eq!(visible(&empty_results), Vec::<&str>::new());
        assert_eq!(keys(&empty_results), Vec::<&str>::new());

        // `None` means "no search": every favorite is visible, sorted.
        let all = favorites_view(&conversation(favorites, "NEWEST", None));
        assert_eq!(visible(&all), ["c", "b", "a"]);
        assert_eq!(keys(&all), ["cc", "cb", "ca"]);
    }

    #[test]
    fn duplicate_search_result_ids_keep_the_duplicate_in_result_order() {
        // The old `vm.results` list was used as-is: if it somehow contained the
        // same favorite twice, the visible list and groups had it twice. The
        // id-based request preserves that by keeping every resolvable result id.
        let favorites = vec![
            fav("a", "c1", "A", 100, 1_000),
            fav("b", "c2", "B", 200, 2_000),
        ];
        let response = favorites_view(&conversation(
            favorites,
            "NEWEST",
            Some(vec!["a", "a", "b"]),
        ));
        assert_eq!(visible(&response), ["b", "a", "a"]);
        assert_eq!(keys(&response), ["c2", "c1"]);
        assert_eq!(items(&response, "c1"), ["a", "a"]);
    }

    #[test]
    fn search_results_combine_with_the_folder_filter_and_unfiled_fallback() {
        let favorites = vec![
            fav("a", "c1", "A", 400, 4_000),
            fav("b", "c2", "B", 300, 3_000),
            fav("c", "c3", "C", 200, 2_000),
            fav("d", "c4", "D", 100, 1_000),
        ];
        let folders = vec![folder("f1", "F1"), folder("f2", "F2")];
        let memberships = vec![
            member("a", "f1"),
            member("b", "f1"),
            member("c", "f2"),
            // d is unfiled.
        ];

        // Search results [c, d, b, a] ∩ folder f1 = {b, a}; sorted NEWEST → a, b.
        let filtered = request(
            favorites.clone(),
            Some(vec!["c", "d", "b", "a"]),
            folders.clone(),
            memberships.clone(),
            Some("f1"),
            "FOLDER",
            "NEWEST",
            "未分类",
        );
        let response = favorites_view(&filtered);
        assert_eq!(visible(&response), ["a", "b"]);
        assert_eq!(keys(&response), ["f1"]);
        assert_eq!(items(&response, "f1"), ["a", "b"]);

        // Search results [c] (filed in f2) with no folder filter: only f2 holds
        // c; f1 is still kept as an empty folder group and there is no unfiled
        // group because nothing visible is unfiled.
        let unfiled_search = request(
            favorites.clone(),
            Some(vec!["c"]),
            folders.clone(),
            memberships.clone(),
            None,
            "FOLDER",
            "NEWEST",
            "未分类",
        );
        let response = favorites_view(&unfiled_search);
        assert_eq!(visible(&response), ["c"]);
        assert_eq!(keys(&response), ["f1", "f2"]);
        assert_eq!(items(&response, "f1"), Vec::<&str>::new());
        assert_eq!(items(&response, "f2"), ["c"]);

        // Search results [d] (unfiled) → only the unfiled group is non-empty;
        // empty folder groups are still present before it.
        let only_unfiled = request(
            favorites.clone(),
            Some(vec!["d"]),
            folders.clone(),
            memberships.clone(),
            None,
            "FOLDER",
            "NEWEST",
            "未分类",
        );
        let response = favorites_view(&only_unfiled);
        assert_eq!(visible(&response), ["d"]);
        assert_eq!(keys(&response), ["f1", "f2", "__unfiled__"]);
        assert_eq!(items(&response, "__unfiled__"), ["d"]);

        // Search results that miss the selected folder: visible is empty, the
        // existing folder group stays as an empty group, no unfiled.
        let no_match = request(
            favorites,
            Some(vec!["c", "d"]),
            folders,
            memberships,
            Some("f1"),
            "FOLDER",
            "NEWEST",
            "未分类",
        );
        let response = favorites_view(&no_match);
        assert_eq!(visible(&response), Vec::<&str>::new());
        assert_eq!(keys(&response), ["f1"]);
        assert_eq!(items(&response, "f1"), Vec::<&str>::new());
    }

    // ── Mode / sort id handling ──────────────────────────────────────────────

    #[test]
    fn unknown_group_and_sort_ids_fall_back_to_the_kotlin_from_id_defaults() {
        let favorites = vec![
            fav("a", "c1", "A", 100, 3_000),
            fav("b", "c2", "B", 200, 1_000),
        ];
        let folders = vec![folder("f1", "F1")];
        let memberships = vec![member("a", "f1"), member("b", "f1")];

        // Every invalid group id is treated as CONVERSATION (group keys are
        // conversation ids, folderId is null), never as FOLDER and never an error.
        for group_id in [
            "", "   ", "folder", "Folder", "FOLDER ", " FOLDER", "UNKNOWN", "NEWEST",
        ] {
            let response = favorites_view(&request(
                favorites.clone(),
                None,
                folders.clone(),
                memberships.clone(),
                None,
                group_id,
                "NEWEST",
                "未分类",
            ));
            assert_eq!(keys(&response), ["c2", "c1"], "group id {group_id:?}");
            assert!(response
                .groups
                .iter()
                .all(|group| group.folder_id.is_none()));
            assert_eq!(visible(&response), ["b", "a"], "group id {group_id:?}");
        }

        // Every invalid sort id is treated as NEWEST: b (newer createdAt) first.
        for sort_id in [
            "",
            "   ",
            "newest",
            "Oldest",
            "NEWEST ",
            " NEWEST",
            "MESSAGE_NEW",
            "RELEVANCE",
            "FOLDER",
        ] {
            let response = favorites_view(&request(
                favorites.clone(),
                None,
                folders.clone(),
                memberships.clone(),
                None,
                "CONVERSATION",
                sort_id,
                "未分类",
            ));
            assert_eq!(visible(&response), ["b", "a"], "sort id {sort_id:?}");
        }

        // Both valid ids are still honoured.
        let both_valid = favorites_view(&request(
            favorites,
            None,
            folders,
            memberships,
            None,
            "FOLDER",
            "OLDEST",
            "未分类",
        ));
        assert_eq!(keys(&both_valid), ["f1"]);
        assert_eq!(items(&both_valid, "f1"), ["a", "b"]);
        assert_eq!(visible(&both_valid), ["a", "b"]);
    }

    // ── Empty / boundary inputs ──────────────────────────────────────────────

    #[test]
    fn empty_inputs_yield_no_groups_and_no_visible_ids_in_both_modes() {
        for group_mode_id in ["CONVERSATION", "FOLDER"] {
            for search_result_ids in [None, Some(Vec::new()), Some(vec!["ghost"])] {
                let response = favorites_view(&request(
                    Vec::new(),
                    search_result_ids.clone(),
                    vec![folder("f1", "Empty folder")],
                    Vec::new(),
                    None,
                    group_mode_id,
                    "NEWEST",
                    "未分类",
                ));
                // FOLDER mode with a folder still yields the folder's empty
                // group; CONVERSATION mode yields nothing.
                if group_mode_id == "FOLDER" {
                    assert_eq!(keys(&response), ["f1"]);
                    assert_eq!(items(&response, "f1"), Vec::<&str>::new());
                } else {
                    assert_eq!(keys(&response), Vec::<&str>::new());
                }
                assert_eq!(visible(&response), Vec::<&str>::new());
            }
        }
    }

    #[test]
    fn every_folder_is_empty_when_only_memberships_of_unknown_favorites_exist() {
        let favorites = vec![fav("a", "c1", "A", 1, 1)];
        let folders = vec![folder("f1", "F1"), folder("f2", "F2")];
        // These memberships name a favorite that is not in `favorites`; they
        // must not file `a` anywhere.
        let memberships = vec![member("ghost", "f1"), member("ghost", "f2")];
        let response = favorites_view(&folder_request(
            favorites,
            folders,
            memberships,
            None,
            "NEWEST",
        ));
        assert_eq!(keys(&response), ["f1", "f2", "__unfiled__"]);
        assert_eq!(items(&response, "f1"), Vec::<&str>::new());
        assert_eq!(items(&response, "f2"), Vec::<&str>::new());
        assert_eq!(items(&response, "__unfiled__"), ["a"]);
    }

    #[test]
    fn mixed_larger_scenario_keeps_sort_group_and_filter_consistent() {
        // End-to-end-ish fixture mixing search results, a missing result id,
        // duplicate memberships, a dangling membership, an empty folder and an
        // unfiled favorite under folder mode.
        let favorites = vec![
            fav("a", "c1", "Alpha", 100, 5_000),
            fav("b", "c2", "", 300, 2_000),
            fav("c", "c1", "Alpha", 200, 4_000),
            fav("d", "c3", "Delta", 400, 1_000),
            fav("e", "c4", "Echo", 250, 3_000),
        ];
        let folders = vec![
            folder("f1", "Work"),
            folder("f2", "Empty"),
            folder("f3", "Home"),
        ];
        let memberships = vec![
            member("a", "f1"),
            member("a", "f1"),
            member("a", "f3"),
            member("c", "f1"),
            member("c", "ghost"),
            member("d", "f3"),
            // b and e have no memberships at all.
        ];
        // Search results are [e, ghost, d, a, c] (b is not a hit).
        let search = Some(vec!["e", "ghost", "d", "a", "c"]);

        // NEWEST among hits: d(400), e(250), c(200), a(100).
        let all = request(
            favorites.clone(),
            search.clone(),
            folders.clone(),
            memberships.clone(),
            None,
            "FOLDER",
            "NEWEST",
            "未分类",
        );
        let response = favorites_view(&all);
        assert_eq!(visible(&response), ["d", "e", "c", "a"]);
        assert_eq!(keys(&response), ["f1", "f2", "f3", "__unfiled__"]);
        assert_eq!(items(&response, "f1"), ["c", "a"]);
        assert_eq!(items(&response, "f2"), Vec::<&str>::new());
        assert_eq!(items(&response, "f3"), ["d", "a"]);
        assert_eq!(items(&response, "__unfiled__"), ["e"]);

        // Same search in CONVERSATION mode, MESSAGE_NEWEST: a(5000), c(4000),
        // e(3000), d(1000). c1's first (sorted) item is a → title "Alpha";
        // c4 (e) → "Echo"; c3 (d) → "Delta".
        let conversation_response = favorites_view(&request(
            favorites.clone(),
            search.clone(),
            folders.clone(),
            memberships.clone(),
            None,
            "CONVERSATION",
            "MESSAGE_NEWEST",
            "未分类",
        ));
        assert_eq!(visible(&conversation_response), ["a", "c", "e", "d"]);
        assert_eq!(keys(&conversation_response), ["c1", "c4", "c3"]);
        assert_eq!(items(&conversation_response, "c1"), ["a", "c"]);
        assert_eq!(items(&conversation_response, "c4"), ["e"]);
        assert_eq!(items(&conversation_response, "c3"), ["d"]);
        assert_eq!(group(&conversation_response, "c1").title, "Alpha");

        // And with a folder filter f3: only d (f3) and a (f3) remain visible,
        // sorted NEWEST → d, a; only f3's group is listed; no unfiled.
        let filtered = request(
            favorites,
            search,
            folders,
            memberships,
            Some("f3"),
            "FOLDER",
            "NEWEST",
            "未分类",
        );
        let response = favorites_view(&filtered);
        assert_eq!(visible(&response), ["d", "a"]);
        assert_eq!(keys(&response), ["f3"]);
        assert_eq!(items(&response, "f3"), ["d", "a"]);
    }
}
