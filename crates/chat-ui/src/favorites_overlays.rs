//! Favorites-page modal/sheet target state (the 20th stateful UI registry).
//!
//! `FavoritesScreen` used to keep seven independent Compose fields for the
//! page's transient dialogs/menus:
//!
//! - `sheetRequest: FolderSheetRequest?` — folder-management sheet (manage /
//!   single favorite / batch add to folders);
//! - `filterMenuOpen: Boolean` — sort/filter menu anchor;
//! - `creatingFolder: Boolean` — new-folder name dialog;
//! - `noteTarget: FavoriteEntity?` — edit-note dialog;
//! - `deleteTarget: FavoriteEntity?` — single-favorite delete confirm;
//! - `viewer: Pair<List<Attachment>, Attachment>?` — favorite image viewer;
//! - `batchDeleteOpen: Boolean` — batch delete confirm for the selection.
//!
//! Only target ids/kinds/flags are state; Compose resolves favorite entities
//! against the live favorites list, decodes image attachments for the viewer,
//! renders dialogs and performs all VM side effects (set folders / update note
//! / delete / selection exit). This module owns the state machine in Rust.
//!
//! Events (camelCase, internally tagged `type`):
//! - `openSheet { kind: "manage"|"batch"|"single", favoriteId? }` — open/replace
//!   the folder sheet; `single` requires a non-blank id, otherwise ignored
//!   (the previous sheet stays); `manage`/`batch` normalize the id to null.
//! - `closeSheet`.
//! - `openFilterMenu` / `closeFilterMenu`, `openCreateFolder` / `closeCreateFolder`,
//!   `openBatchDelete` / `closeBatchDelete`.
//! - `openNote { favoriteId }` / `closeNote`, `openDelete { favoriteId }` /
//!   `closeDelete`, `openViewer { favoriteId }` / `closeViewer` — blank ids are
//!   ignored and leave the state unchanged; non-blank ids are kept verbatim.
//! - `reset` / `close` — every field back to defaults; idempotent, `close`
//!   keeps the handle usable/releasable.
//!
//! Default wire (all fields present):
//! `{"sheet":null,"filterMenuOpen":false,"creatingFolder":false,"noteTargetId":null,"deleteTargetId":null,"viewerFavoriteId":null,"batchDeleteOpen":false}`.
//! A sheet serializes as `{"kind":"manage","favoriteId":null}` etc.
//! Restore drops blank ids (including a `single` sheet without a valid id),
//! ignores unknown fields, treats blank input as defaults and rejects wrong
//! types/non-object JSON. Invariants: every present id is non-blank and a
//! `single` sheet always carries a non-blank favorite id.

use serde::{Deserialize, Serialize};

/// Which folder-sheet flow is open.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub enum FavoriteSheetKind {
    /// Manage folders only (rename / delete / create).
    Manage,
    /// Add the current selection to folders (only adds).
    Batch,
    /// Choose folders for one favorite.
    Single,
}

/// Folder-sheet state; `kind` + optional favorite id (present only for Single).
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct FavoriteSheet {
    pub kind: FavoriteSheetKind,
    #[serde(default, rename = "favoriteId")]
    pub favorite_id: Option<String>,
}

impl FavoriteSheet {
    fn normalized(self) -> Option<Self> {
        match self.kind {
            FavoriteSheetKind::Single => {
                let id = self.favorite_id.filter(|id| !id.trim().is_empty())?;
                Some(Self { kind: self.kind, favorite_id: Some(id) })
            }
            FavoriteSheetKind::Manage | FavoriteSheetKind::Batch => {
                Some(Self { kind: self.kind, favorite_id: None })
            }
        }
    }
}

/// Favorites-page transient dialog/menu state.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(default, rename_all = "camelCase")]
pub struct FavoriteOverlaysState {
    pub sheet: Option<FavoriteSheet>,
    pub filter_menu_open: bool,
    pub creating_folder: bool,
    pub note_target_id: Option<String>,
    pub delete_target_id: Option<String>,
    pub viewer_favorite_id: Option<String>,
    pub batch_delete_open: bool,
}

/// One favorites-overlay intent. JSON is internally tagged with `type`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "camelCase")]
pub enum FavoriteOverlayEvent {
    /// Open/replace the folder sheet. Single requires a non-blank favoriteId.
    OpenSheet {
        kind: FavoriteSheetKind,
        #[serde(default, rename = "favoriteId")]
        favorite_id: Option<String>,
    },
    CloseSheet,
    OpenFilterMenu,
    CloseFilterMenu,
    OpenCreateFolder,
    CloseCreateFolder,
    OpenNote {
        #[serde(default, rename = "favoriteId")]
        favorite_id: String,
    },
    CloseNote,
    OpenDelete {
        #[serde(default, rename = "favoriteId")]
        favorite_id: String,
    },
    CloseDelete,
    OpenViewer {
        #[serde(default, rename = "favoriteId")]
        favorite_id: String,
    },
    CloseViewer,
    OpenBatchDelete,
    CloseBatchDelete,
    Reset,
    Close,
}

fn clean_id(id: Option<String>) -> Option<String> {
    id.filter(|id| !id.trim().is_empty())
}

impl FavoriteOverlaysState {
    /// Parses a saved snapshot; blank input restores defaults.
    pub fn restore(json: &str) -> Result<Self, serde_json::Error> {
        if json.trim().is_empty() {
            return Ok(Self::default());
        }
        let object: serde_json::Map<String, serde_json::Value> = serde_json::from_str(json)?;
        serde_json::from_value::<Self>(serde_json::Value::Object(object)).map(Self::normalized)
    }

    pub fn to_json(&self) -> Result<String, serde_json::Error> {
        serde_json::to_string(self)
    }

    /// Pure transition: returns the state after `event` without mutating `self`.
    pub fn apply(&self, event: &FavoriteOverlayEvent) -> Self {
        let mut next = self.clone().normalized();
        match event {
            FavoriteOverlayEvent::OpenSheet { kind, favorite_id } => {
                let candidate = FavoriteSheet { kind: *kind, favorite_id: favorite_id.clone() }.normalized();
                if let Some(sheet) = candidate {
                    next.sheet = Some(sheet);
                }
            }
            FavoriteOverlayEvent::CloseSheet => next.sheet = None,
            FavoriteOverlayEvent::OpenFilterMenu => next.filter_menu_open = true,
            FavoriteOverlayEvent::CloseFilterMenu => next.filter_menu_open = false,
            FavoriteOverlayEvent::OpenCreateFolder => next.creating_folder = true,
            FavoriteOverlayEvent::CloseCreateFolder => next.creating_folder = false,
            FavoriteOverlayEvent::OpenNote { favorite_id } => {
                if let Some(id) = clean_id(Some(favorite_id.clone())) {
                    next.note_target_id = Some(id);
                }
            }
            FavoriteOverlayEvent::CloseNote => next.note_target_id = None,
            FavoriteOverlayEvent::OpenDelete { favorite_id } => {
                if let Some(id) = clean_id(Some(favorite_id.clone())) {
                    next.delete_target_id = Some(id);
                }
            }
            FavoriteOverlayEvent::CloseDelete => next.delete_target_id = None,
            FavoriteOverlayEvent::OpenViewer { favorite_id } => {
                if let Some(id) = clean_id(Some(favorite_id.clone())) {
                    next.viewer_favorite_id = Some(id);
                }
            }
            FavoriteOverlayEvent::CloseViewer => next.viewer_favorite_id = None,
            FavoriteOverlayEvent::OpenBatchDelete => next.batch_delete_open = true,
            FavoriteOverlayEvent::CloseBatchDelete => next.batch_delete_open = false,
            FavoriteOverlayEvent::Reset | FavoriteOverlayEvent::Close => return Self::default(),
        }
        next.normalized()
    }

    /// Parses one event JSON and applies it; malformed events return `Err`
    /// and leave the caller's state untouched.
    pub fn apply_json(&self, event_json: &str) -> Result<Self, serde_json::Error> {
        let event: FavoriteOverlayEvent = serde_json::from_str(event_json)?;
        Ok(self.apply(&event))
    }

    fn normalized(mut self) -> Self {
        self.sheet = self.sheet.and_then(FavoriteSheet::normalized);
        self.note_target_id = clean_id(self.note_target_id);
        self.delete_target_id = clean_id(self.delete_target_id);
        self.viewer_favorite_id = clean_id(self.viewer_favorite_id);
        self
    }

    /// Invariants: present ids are non-blank; a Single sheet always has a
    /// non-blank id; Manage/Batch sheets never carry an id.
    pub fn invariants_hold(&self) -> bool {
        let ids_ok = [
            &self.note_target_id,
            &self.delete_target_id,
            &self.viewer_favorite_id,
        ]
        .into_iter()
        .all(|id| id.as_ref().is_none_or(|id| !id.trim().is_empty()));
        let sheet_ok = match &self.sheet {
            None => true,
            Some(sheet) => match sheet.kind {
                FavoriteSheetKind::Single => sheet
                    .favorite_id
                    .as_ref()
                    .is_some_and(|id| !id.trim().is_empty()),
                FavoriteSheetKind::Manage | FavoriteSheetKind::Batch => sheet.favorite_id.is_none(),
            },
        };
        ids_ok && sheet_ok
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    const DEFAULT_JSON: &str = r#"{"sheet":null,"filterMenuOpen":false,"creatingFolder":false,"noteTargetId":null,"deleteTargetId":null,"viewerFavoriteId":null,"batchDeleteOpen":false}"#;

    fn event(value: serde_json::Value) -> FavoriteOverlayEvent {
        serde_json::from_value(value).expect("valid event")
    }

    fn apply(state: &FavoriteOverlaysState, value: serde_json::Value) -> FavoriteOverlaysState {
        state.apply(&event(value))
    }

    #[test]
    fn default_wire_and_sheet_variants_round_trip() {
        let state = FavoriteOverlaysState::default();
        assert_eq!(state.to_json().unwrap(), DEFAULT_JSON);
        assert!(state.invariants_hold());

        let manage = apply(&state, json!({"type":"openSheet","kind":"manage"}));
        assert_eq!(
            manage.to_json().unwrap(),
            r#"{"sheet":{"kind":"manage","favoriteId":null},"filterMenuOpen":false,"creatingFolder":false,"noteTargetId":null,"deleteTargetId":null,"viewerFavoriteId":null,"batchDeleteOpen":false}"#
        );
        let batch = apply(&manage, json!({"type":"openSheet","kind":"batch","favoriteId":"ignored"}));
        assert_eq!(batch.to_json().unwrap(), manage.to_json().unwrap().replace("manage", "batch"));
        let single = apply(&batch, json!({"type":"openSheet","kind":"single","favoriteId":"f1"}));
        assert_eq!(
            single.to_json().unwrap(),
            r#"{"sheet":{"kind":"single","favoriteId":"f1"},"filterMenuOpen":false,"creatingFolder":false,"noteTargetId":null,"deleteTargetId":null,"viewerFavoriteId":null,"batchDeleteOpen":false}"#
        );
        assert_eq!(
            apply(&single, json!({"type":"closeSheet"})),
            FavoriteOverlaysState::default()
        );
    }

    #[test]
    fn single_sheet_requires_non_blank_id_and_keeps_previous_on_blank() {
        let manage = apply(&FavoriteOverlaysState::default(), json!({"type":"openSheet","kind":"manage"}));
        for blank in [None, Some(""), Some("   ")] {
            let mut ev = json!({"type":"openSheet","kind":"single"});
            if let Some(b) = blank {
                ev["favoriteId"] = json!(b);
            }
            assert_eq!(apply(&manage, ev), manage);
        }
        let single = apply(&manage, json!({"type":"openSheet","kind":"single","favoriteId":" f1 "}));
        assert_eq!(single.sheet.as_ref().and_then(|s| s.favorite_id.as_deref()), Some(" f1 "));
        // Single with blank id does not replace an existing single.
        assert_eq!(apply(&single, json!({"type":"openSheet","kind":"single","favoriteId":"  "})), single);
    }

    #[test]
    fn target_ids_open_replace_close_and_ignore_blank() {
        let state = FavoriteOverlaysState::default();
        let note = apply(&state, json!({"type":"openNote","favoriteId":"f1"}));
        assert_eq!(note.note_target_id.as_deref(), Some("f1"));
        let note2 = apply(&note, json!({"type":"openNote","favoriteId":"f2"}));
        assert_eq!(note2.note_target_id.as_deref(), Some("f2"));
        assert_eq!(apply(&note2, json!({"type":"openNote","favoriteId":"  "})), note2);
        assert_eq!(apply(&note2, json!({"type":"closeNote"})).note_target_id, None);

        let delete = apply(&note2, json!({"type":"openDelete","favoriteId":"f3"}));
        assert_eq!(delete.delete_target_id.as_deref(), Some("f3"));
        assert_eq!(delete.note_target_id.as_deref(), Some("f2"));
        assert_eq!(apply(&delete, json!({"type":"openDelete","favoriteId":""})), delete);

        let viewer = apply(&delete, json!({"type":"openViewer","favoriteId":"f4"}));
        assert_eq!(viewer.viewer_favorite_id.as_deref(), Some("f4"));
        assert_eq!(apply(&viewer, json!({"type":"openViewer"})), viewer);
        let closed = apply(&viewer, json!({"type":"closeViewer"}));
        assert_eq!(closed.viewer_favorite_id, None);
        assert_eq!(closed.delete_target_id.as_deref(), Some("f3"));
        assert_eq!(closed.note_target_id.as_deref(), Some("f2"));
    }

    #[test]
    fn boolean_overlays_toggle_independently_and_idempotently() {
        let state = FavoriteOverlaysState::default();
        let menu = apply(&state, json!({"type":"openFilterMenu"}));
        assert!(menu.filter_menu_open);
        assert_eq!(apply(&menu, json!({"type":"openFilterMenu"})), menu);
        let folder = apply(&menu, json!({"type":"openCreateFolder"}));
        assert!(folder.filter_menu_open && folder.creating_folder);
        let batch = apply(&folder, json!({"type":"openBatchDelete"}));
        assert!(batch.filter_menu_open && batch.creating_folder && batch.batch_delete_open);
        let closed = apply(&batch, json!({"type":"closeFilterMenu"}));
        assert!(!closed.filter_menu_open && closed.creating_folder && closed.batch_delete_open);
        let closed = apply(&closed, json!({"type":"closeCreateFolder"}));
        assert!(!closed.creating_folder && closed.batch_delete_open);
        let closed = apply(&closed, json!({"type":"closeBatchDelete"}));
        assert_eq!(closed, state);
    }

    #[test]
    fn reset_and_close_forget_every_overlay_idempotently() {
        let full = apply(
            &apply(
                &apply(
                    &apply(
                        &apply(
                            &apply(
                                &apply(&FavoriteOverlaysState::default(), json!({"type":"openSheet","kind":"single","favoriteId":"f1"})),
                                json!({"type":"openFilterMenu"}),
                            ),
                            json!({"type":"openCreateFolder"}),
                        ),
                        json!({"type":"openNote","favoriteId":"f2"}),
                    ),
                    json!({"type":"openDelete","favoriteId":"f3"}),
                ),
                json!({"type":"openViewer","favoriteId":"f4"}),
            ),
            json!({"type":"openBatchDelete"}),
        );
        for kind in ["reset", "close"] {
            let cleared = apply(&full, json!({"type": kind}));
            assert_eq!(cleared, FavoriteOverlaysState::default());
            assert_eq!(cleared.to_json().unwrap(), DEFAULT_JSON);
            assert_eq!(apply(&cleared, json!({"type": kind})), cleared);
        }
    }

    #[test]
    fn malformed_events_are_rejected_without_mutating_state() {
        let state = apply(&FavoriteOverlaysState::default(), json!({"type":"openNote","favoriteId":"f1"}));
        for bad in [
            r#"{"type":"unknown"}"#,
            r#"{"type":"openSheet"}"#,
            r#"{"type":"openSheet","kind":"nope"}"#,
            r#"{"type":"openNote","favoriteId":7}"#,
            r#"{"type":"openViewer","favoriteId":["f"]}"#,
            r#"[]"#,
        ] {
            assert!(state.apply_json(bad).is_err(), "should reject {bad}");
        }
        // Missing optional ids default safely.
        let missing = state.apply_json(r#"{"type":"openSheet","kind":"manage"}"#).unwrap();
        assert_eq!(missing.sheet.as_ref().unwrap().kind, FavoriteSheetKind::Manage);
        assert_eq!(missing.note_target_id.as_deref(), Some("f1"));
        // Missing note id is a valid blank no-op.
        assert_eq!(state.apply_json(r#"{"type":"openNote"}"#).unwrap(), state);
        // Unknown fields on valid events are ignored.
        let next = state.apply_json(r#"{"type":"openBatchDelete","future":1}"#).unwrap();
        assert!(next.batch_delete_open);
    }

    #[test]
    fn restore_normalizes_blank_ids_and_rejects_bad_shapes() {
        assert_eq!(FavoriteOverlaysState::restore("  ").unwrap(), FavoriteOverlaysState::default());
        assert_eq!(FavoriteOverlaysState::restore("{}").unwrap(), FavoriteOverlaysState::default());
        assert!(FavoriteOverlaysState::restore("[]").is_err());
        assert!(FavoriteOverlaysState::restore("{bad").is_err());
        assert!(FavoriteOverlaysState::restore(r#"{"viewerFavoriteId":5}"#).is_err());
        assert!(FavoriteOverlaysState::restore(r#"{"sheet":{"kind":"nope","favoriteId":null}}"#).is_err());
        assert!(FavoriteOverlaysState::restore(r#"{"filterMenuOpen":"yes"}"#).is_err());

        let blank_single = FavoriteOverlaysState::restore(
            r#"{"sheet":{"kind":"single","favoriteId":"  "},"noteTargetId":" ","deleteTargetId":"","viewerFavoriteId":"f4","future":1}"#,
        )
        .unwrap();
        assert_eq!(blank_single.sheet, None);
        assert_eq!(blank_single.note_target_id, None);
        assert_eq!(blank_single.delete_target_id, None);
        assert_eq!(blank_single.viewer_favorite_id.as_deref(), Some("f4"));
        assert!(blank_single.invariants_hold());

        let normalized = FavoriteOverlaysState::restore(
            r#"{"sheet":{"kind":"manage","favoriteId":"f1"},"batchDeleteOpen":true}"#,
        )
        .unwrap();
        assert_eq!(normalized.sheet.as_ref().unwrap().favorite_id, None);
        assert!(normalized.batch_delete_open);
        assert!(normalized.invariants_hold());
    }
}
