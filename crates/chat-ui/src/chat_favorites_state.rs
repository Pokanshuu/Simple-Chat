//! Favorites observation state owned by Rust (migrated from ChatViewModel).
//!
//! Sixteenth ChatViewModel state slice: the four favorites StateFlows. Room
//! still emits favorite/folder/membership rows from the repository; the Kotlin
//! controller feeds each list here, and Rust owns the snapshots plus the two
//! derived views that used to be `.map` in ChatViewModel:
//! - `messageIds`: unique non-null `messageId`s (bookmark icon in action bar);
//! - `idByMessage`: `messageId → favoriteId` (current folder lookup).
//! Folders and memberships are carried through untouched for the UI.
//!
//! Wire snapshot: `{favorites:[{id,messageId}], folders:[...], memberships:[...],
//! messageIds:[...], idByMessage:{...}}` (restore ignores the derived fields).
//! Events: `setFavorites{favorites}`, `setFolders{folders}`,
//! `setMemberships{memberships}`, `reset`, `close`.

use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet};

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(default, rename_all = "camelCase")]
pub struct FavoriteItemData {
    pub id: String,
    pub message_id: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(default, rename_all = "camelCase")]
pub struct FavoriteFolderData {
    pub id: String,
    pub name: String,
    pub sort_order: i32,
    pub created_at: i64,
    pub updated_at: i64,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(default, rename_all = "camelCase")]
pub struct FavoriteMembershipData {
    pub favorite_id: String,
    pub folder_id: String,
    pub added_at: i64,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(default, rename_all = "camelCase")]
pub struct ChatFavoritesState {
    pub favorites: Vec<FavoriteItemData>,
    pub folders: Vec<FavoriteFolderData>,
    pub memberships: Vec<FavoriteMembershipData>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "camelCase")]
pub enum ChatFavoritesEvent {
    SetFavorites { favorites: Vec<FavoriteItemData> },
    SetFolders { folders: Vec<FavoriteFolderData> },
    SetMemberships { memberships: Vec<FavoriteMembershipData> },
    Reset,
    Close,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ChatFavoritesSnapshot {
    pub favorites: Vec<FavoriteItemData>,
    pub folders: Vec<FavoriteFolderData>,
    pub memberships: Vec<FavoriteMembershipData>,
    pub message_ids: Vec<String>,
    pub id_by_message: BTreeMap<String, String>,
}

impl ChatFavoritesState {
    pub fn restore(json: &str) -> Result<Self, serde_json::Error> {
        if json.trim().is_empty() {
            return Ok(Self::default());
        }
        let object: serde_json::Map<String, serde_json::Value> = serde_json::from_str(json)?;
        serde_json::from_value::<Self>(serde_json::Value::Object(object))
    }

    pub fn snapshot(&self) -> ChatFavoritesSnapshot {
        let mut message_ids = BTreeSet::new();
        let mut id_by_message = BTreeMap::new();
        for favorite in &self.favorites {
            if let Some(message_id) = favorite.message_id.as_ref().filter(|id| !id.is_empty()) {
                message_ids.insert(message_id.clone());
                // Matches Kotlin `.toMap()`: later duplicates overwrite earlier ones.
                id_by_message.insert(message_id.clone(), favorite.id.clone());
            }
        }
        ChatFavoritesSnapshot {
            favorites: self.favorites.clone(),
            folders: self.folders.clone(),
            memberships: self.memberships.clone(),
            message_ids: message_ids.into_iter().collect(),
            id_by_message,
        }
    }

    pub fn snapshot_json(&self) -> Result<String, serde_json::Error> {
        serde_json::to_string(&self.snapshot())
    }

    /// Bridge-facing snapshot (includes derived `messageIds` / `idByMessage`).
    pub fn to_json(&self) -> Result<String, serde_json::Error> {
        self.snapshot_json()
    }

    pub fn apply_json(&self, json: &str) -> Result<Self, serde_json::Error> {
        let event: ChatFavoritesEvent = serde_json::from_str(json)?;
        Ok(self.apply(&event))
    }

    pub fn apply(&self, event: &ChatFavoritesEvent) -> Self {
        let mut next = self.clone();
        match event {
            ChatFavoritesEvent::SetFavorites { favorites } => next.favorites = favorites.clone(),
            ChatFavoritesEvent::SetFolders { folders } => next.folders = folders.clone(),
            ChatFavoritesEvent::SetMemberships { memberships } => next.memberships = memberships.clone(),
            ChatFavoritesEvent::Reset | ChatFavoritesEvent::Close => next = Self::default(),
        }
        next
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn favorite(id: &str, message_id: Option<&str>) -> FavoriteItemData {
        FavoriteItemData { id: id.into(), message_id: message_id.map(str::to_string) }
    }

    fn event(json: &str) -> ChatFavoritesEvent {
        serde_json::from_str(json).expect("event json")
    }

    #[test]
    fn default_snapshot_is_empty_with_derived_views() {
        let snapshot = ChatFavoritesState::default().snapshot();
        assert!(snapshot.favorites.is_empty());
        assert!(snapshot.folders.is_empty());
        assert!(snapshot.memberships.is_empty());
        assert!(snapshot.message_ids.is_empty());
        assert!(snapshot.id_by_message.is_empty());
        assert_eq!(
            ChatFavoritesState::default().snapshot_json().unwrap(),
            r#"{"favorites":[],"folders":[],"memberships":[],"messageIds":[],"idByMessage":{}}"#
        );
    }

    #[test]
    fn favorites_derive_unique_message_ids_and_id_map_skipping_nulls() {
        let state = ChatFavoritesState::default().apply(&event(
            r#"{"type":"setFavorites","favorites":[{"id":"f2","messageId":"m2"},{"id":"f1","messageId":null},{"id":"f3","messageId":"m1"},{"id":"f4","messageId":"m2"}]}"#,
        ));
        let snapshot = state.snapshot();
        assert_eq!(snapshot.message_ids, vec!["m1", "m2"]);
        assert_eq!(snapshot.id_by_message.get("m2").map(String::as_str), Some("f4"));
        assert_eq!(snapshot.id_by_message.get("m1").map(String::as_str), Some("f3"));
        assert!(!snapshot.id_by_message.contains_key(""));
    }

    #[test]
    fn folders_memberships_roundtrip_and_reset_clears_everything() {
        let state = ChatFavoritesState::default()
            .apply(&event(
                r#"{"type":"setFolders","folders":[{"id":"default","name":"默认","sortOrder":0,"createdAt":1,"updatedAt":2},{"id":"f","name":"人物","sortOrder":1,"createdAt":3,"updatedAt":4}]}"#,
            ))
            .apply(&event(
                r#"{"type":"setMemberships","memberships":[{"favoriteId":"f1","folderId":"default","addedAt":5},{"favoriteId":"f1","folderId":"f","addedAt":6}]}"#,
            ));
        let restored = ChatFavoritesState::restore(&state.snapshot_json().unwrap()).unwrap();
        assert_eq!(restored, state);
        assert_eq!(restored.folders.len(), 2);
        assert_eq!(restored.folders[1].name, "人物");
        assert_eq!(restored.memberships[1].added_at, 6);
        assert_eq!(restored.apply(&event(r#"{"type":"reset"}"#)), ChatFavoritesState::default());
        assert_eq!(
            ChatFavoritesState::restore(r#"{"favorites":[{"id":"x","messageId":"m"}],"messageIds":["ignored"]}"#)
                .unwrap()
                .snapshot()
                .message_ids,
            vec!["m"]
        );
    }
}
