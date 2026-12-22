//! Settings-page navigation state: the current [`SettingsPage`], the remembered
//! API-profile editor target and the service-page visit counter.
//!
//! `SettingsScreen` used to keep these values in Compose: `var page by
//! rememberSaveable { ... }`, `var editingProfileId by rememberSaveable { ... }`
//! and `var serviceVisit by remember { ... }`, plus local `openService()`,
//! `openProfile()` and `previousPage()` helpers and a `SettingsPage.parent`
//! chain that drove the back transitions. The valid page set, the wire ids, the
//! parent table and the three fields now live in [`SettingsNavState`]; Compose
//! reads the snapshot and sends intents through the Kotlin
//! `SettingsNavController`.
//!
//! What deliberately stays in Kotlin (rendering data and side effects, not
//! navigation state):
//! - the `SettingsPage` enum's rendering metadata (translated title strings,
//!   declaration order) and the `when (target)` content switch. The Kotlin enum
//!   mirrors the Rust wire ids and parent table; the controller tests walk every
//!   enum entry through the real JNI library to assert both agree;
//! - the `startAtImageApi` / `startAtApiProfiles` deep-link inputs and the
//!   `onBack()` / `savingService` / `serviceBack` effects around back. Rust
//!   only says which page is current; the `previousPage()` early-outs and
//!   `requestBack()` routing remain in `SettingsScreen`;
//! - the settings payload itself: `editingProfile` is still derived from
//!   `stored.apiProfiles` by the remembered id, dialogs keep their own local
//!   state, and `serviceBack` / `savingService` are still Compose state.
//!
//! Wire format is fixed and covered by tests:
//! - state fields are camelCase: `page`, `editingProfileId`, `serviceVisit`;
//! - `page` is the snake_case id of a [`SettingsPage`] (`"root"`, `"data"`,
//!   `"api_profiles"`, `"api_profile"`, `"search_api"`, `"files_api"`,
//!   `"image_api"`, `"presets"`, `"memory"`, `"appearance"`, `"chat"`,
//!   `"auto_compact"`, `"cot_style"`, `"thinking"`, `"search_settings"`,
//!   `"loading_words"`, `"voice"`, `"voice_api"`, `"trash"`, `"sync"`,
//!   `"usage"`, `"about"`, `"licenses"`, `"diagnostics"`), matching
//!   `SettingsPage.name.lowercase()` in Kotlin;
//! - events are internally tagged with `type` and camelCase variant/field
//!   names: `{"type":"open","page":"cot_style"}`,
//!   `{"type":"openProfile","id":"p-1"}`,
//!   `{"type":"openService","page":"search_api"}` and `{"type":"back"}`.
//!
//! ## Events
//!
//! - `open { page }` — switch to a valid page id. Only `page` changes:
//!   `editingProfileId` and `serviceVisit` are untouched, mirroring every old
//!   `page = SettingsPage.X` assignment. `api_profile` is the one page that is
//!   normally entered through `openProfile` (it needs a profile to show). A
//!   bare `open("api_profile")` is honoured when a profile id was already
//!   remembered (for example after backing out of the editor); without one the
//!   result normalizes to `api_profiles`, the profile list, exactly like a
//!   corrupt `api_profile` snapshot restored without an id.
//! - `openProfile { id }` — the old `openProfile(profile)`: remember `id` and
//!   switch to `api_profile`. A blank id (empty or whitespace-only) is ignored
//!   and returns the unchanged snapshot; a non-blank id is stored verbatim and
//!   replaces any previously remembered id. `serviceVisit` is untouched.
//! - `openService { page }` — the old `openService(target) { serviceVisit++;
//!   page = target }`: bump `serviceVisit` (saturating at `u32::MAX`) and switch
//!   to `page`; `editingProfileId` is untouched. Any valid page is accepted
//!   (the UI only calls it for `search_api` / `files_api` / `image_api`), and
//!   every call bumps the counter even when re-opening the same page, because
//!   the old counter did. The `api_profile` normalization above applies after
//!   the page switch.
//! - `back` — go to the current page's parent from the table below, or stay at
//!   `root` from `root`. This is the old `page = page.parent ?: ROOT`.
//!   `editingProfileId` is kept (the old code never cleared it on back), and
//!   `serviceVisit` is not decremented. `previousPage()`'s `startAt...` early
//!   returns and `requestBack()`'s `serviceBack` / `savingService` branches are
//!   Kotlin call-site decisions that happen *before* this event is sent.
//!
//! ## Parent table
//!
//! | page | parent | depth |
//! | --- | --- | --- |
//! | `root` | — | 0 |
//! | `data` | `root` | 1 |
//! | `api_profiles` | `root` | 1 |
//! | `api_profile` | `api_profiles` | 2 |
//! | `search_api` | `api_profiles` | 2 |
//! | `files_api` | `api_profiles` | 2 |
//! | `image_api` | `api_profiles` | 2 |
//! | `presets` | `root` | 1 |
//! | `memory` | `root` | 1 |
//! | `appearance` | `root` | 1 |
//! | `chat` | `root` | 1 |
//! | `auto_compact` | `chat` | 2 |
//! | `cot_style` | `chat` | 2 |
//! | `thinking` | `chat` | 2 |
//! | `search_settings` | `chat` | 2 |
//! | `loading_words` | `chat` | 2 |
//! | `voice` | `root` | 1 |
//! | `voice_api` | `voice` | 2 |
//! | `trash` | `data` | 2 |
//! | `sync` | `data` | 2 |
//! | `usage` | `root` | 1 |
//! | `about` | `root` | 1 |
//! | `licenses` | `about` | 2 |
//! | `diagnostics` | `about` | 2 |
//!
//! ## Invariants (enforced by [`SettingsNavState::normalized`] after every
//! event and restore)
//!
//! 1. `editingProfileId` is `None` or non-blank: `Some("")` / `Some("   ")`
//!    normalize to `None`; non-blank ids are kept verbatim.
//! 2. `page == api_profile` implies `editingProfileId` is `Some` (a non-blank
//!    profile id). A state that violates this normalizes to `api_profiles`.
//! 3. `editingProfileId` is *not* tied to the current page: after leaving
//!    `api_profile` it stays remembered until another `openProfile` replaces
//!    it, just like the old `rememberSaveable` variable.
//! 4. `serviceVisit` only increases, by exactly one per accepted `openService`.
//!    `open`, `openProfile`, `back` and ignored events never change it.
//!
//! ## Restore
//!
//! [`SettingsNavState::restore`] accepts the snapshot written by `to_json` and
//! repairs inconsistent but well-typed values. A blank string restores
//! [`Default`]; malformed JSON, a non-object shape, a wrong field type or an
//! unknown page id is an `Err` (the JNI factory falls back to `Default`, i.e.
//! `root`). Missing fields take their default and unknown fields are ignored so
//! older snapshots keep restoring when fields are added.

use serde::{Deserialize, Serialize};

/// Every page `SettingsScreen` can show, in the same order as the Kotlin
/// `SettingsPage` enum.
///
/// Serialized as snake_case (`"api_profiles"`, `"cot_style"`, ...), which is
/// exactly `SettingsPage.name.lowercase()` on the Kotlin side.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize, Default)]
#[serde(rename_all = "snake_case")]
pub enum SettingsPage {
    /// Settings home. The only page with no parent; `back` stays here.
    #[default]
    Root,
    Data,
    ApiProfiles,
    ApiProfile,
    SearchApi,
    FilesApi,
    ImageApi,
    Presets,
    Memory,
    /// Appearance: theme mode, accent colour, font size entries.
    Appearance,
    /// Chat behaviour: thinking collapse, search scope and friends.
    Chat,
    /// Auto-compaction threshold (chat behaviour → second level).
    AutoCompact,
    /// Experimental chain-of-thought style (chat behaviour → second level).
    CotStyle,
    /// Thinking process: master switch plus during/after policies.
    Thinking,
    SearchSettings,
    LoadingWords,
    /// Read-aloud voice picker (system TTS).
    Voice,
    /// Third-party voice model API (read-aloud → second level).
    VoiceApi,
    /// Recycle bin (data management → second level).
    Trash,
    /// Cloud sync (data management → second level).
    Sync,
    /// Usage and balance.
    Usage,
    About,
    /// Open-source licences (about → second level).
    Licenses,
    /// Diagnostics log (about → second level).
    Diagnostics,
}

impl SettingsPage {
    /// All pages in Kotlin declaration order. The table tests walk this list so
    /// a new page cannot be added to the enum without a wire id and a parent.
    pub const ALL: [SettingsPage; 24] = [
        SettingsPage::Root,
        SettingsPage::Data,
        SettingsPage::ApiProfiles,
        SettingsPage::ApiProfile,
        SettingsPage::SearchApi,
        SettingsPage::FilesApi,
        SettingsPage::ImageApi,
        SettingsPage::Presets,
        SettingsPage::Memory,
        SettingsPage::Appearance,
        SettingsPage::Chat,
        SettingsPage::AutoCompact,
        SettingsPage::CotStyle,
        SettingsPage::Thinking,
        SettingsPage::SearchSettings,
        SettingsPage::LoadingWords,
        SettingsPage::Voice,
        SettingsPage::VoiceApi,
        SettingsPage::Trash,
        SettingsPage::Sync,
        SettingsPage::Usage,
        SettingsPage::About,
        SettingsPage::Licenses,
        SettingsPage::Diagnostics,
    ];

    /// Wire id of the page (`"root"`, `"api_profiles"`, ...). Kept in lockstep
    /// with the serde snake_case name by `wire_ids_match_serde_names`.
    pub const fn wire(self) -> &'static str {
        match self {
            SettingsPage::Root => "root",
            SettingsPage::Data => "data",
            SettingsPage::ApiProfiles => "api_profiles",
            SettingsPage::ApiProfile => "api_profile",
            SettingsPage::SearchApi => "search_api",
            SettingsPage::FilesApi => "files_api",
            SettingsPage::ImageApi => "image_api",
            SettingsPage::Presets => "presets",
            SettingsPage::Memory => "memory",
            SettingsPage::Appearance => "appearance",
            SettingsPage::Chat => "chat",
            SettingsPage::AutoCompact => "auto_compact",
            SettingsPage::CotStyle => "cot_style",
            SettingsPage::Thinking => "thinking",
            SettingsPage::SearchSettings => "search_settings",
            SettingsPage::LoadingWords => "loading_words",
            SettingsPage::Voice => "voice",
            SettingsPage::VoiceApi => "voice_api",
            SettingsPage::Trash => "trash",
            SettingsPage::Sync => "sync",
            SettingsPage::Usage => "usage",
            SettingsPage::About => "about",
            SettingsPage::Licenses => "licenses",
            SettingsPage::Diagnostics => "diagnostics",
        }
    }

    /// The page `back` / `previousPage()` returns to. This mirrors
    /// `SettingsPage.parentName` in `SettingsScreen.kt` entry for entry; the
    /// Kotlin controller test walks every Kotlin enum entry through `back` to
    /// lock the two tables together.
    pub const fn parent(self) -> Option<SettingsPage> {
        match self {
            SettingsPage::Root => None,
            SettingsPage::Data
            | SettingsPage::ApiProfiles
            | SettingsPage::Presets
            | SettingsPage::Memory
            | SettingsPage::Appearance
            | SettingsPage::Chat
            | SettingsPage::Voice
            | SettingsPage::Usage
            | SettingsPage::About => Some(SettingsPage::Root),
            SettingsPage::ApiProfile
            | SettingsPage::SearchApi
            | SettingsPage::FilesApi
            | SettingsPage::ImageApi => Some(SettingsPage::ApiProfiles),
            SettingsPage::AutoCompact
            | SettingsPage::CotStyle
            | SettingsPage::Thinking
            | SettingsPage::SearchSettings
            | SettingsPage::LoadingWords => Some(SettingsPage::Chat),
            SettingsPage::VoiceApi => Some(SettingsPage::Voice),
            SettingsPage::Trash | SettingsPage::Sync => Some(SettingsPage::Data),
            SettingsPage::Licenses | SettingsPage::Diagnostics => Some(SettingsPage::About),
        }
    }

    /// Distance from `root`; drives the slide direction in `AnimatedContent`.
    /// Equivalent to Kotlin's `SettingsPage.depth`.
    pub const fn depth(self) -> u32 {
        let mut depth = 0;
        let mut page = self;
        while let Some(parent) = page.parent() {
            depth += 1;
            page = parent;
        }
        depth
    }
}

/// Everything `SettingsScreen` used to keep locally for page navigation.
/// Missing JSON fields fall back to [`Default`], so older snapshots keep
/// restoring after new fields are added.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(default, rename_all = "camelCase")]
pub struct SettingsNavState {
    /// Current page; always one of [`SettingsPage::ALL`].
    pub page: SettingsPage,
    /// Remembered API-profile editor target (the old `editingProfileId`).
    /// `None` or non-blank; retained when navigating to other pages.
    pub editing_profile_id: Option<String>,
    /// Number of `openService` visits (the old `serviceVisit`), so a service
    /// page can tell a fresh visit from a plain recomposition. Saturates at
    /// `u32::MAX`; never decreases.
    pub service_visit: u32,
}

impl Default for SettingsNavState {
    fn default() -> Self {
        Self {
            page: SettingsPage::Root,
            editing_profile_id: None,
            service_visit: 0,
        }
    }
}

/// One settings-navigation intent. JSON:
/// `{"type":"<camelCase variant>", ...fields}`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "camelCase")]
pub enum SettingsNavEvent {
    /// Switch to `page` (the old `page = SettingsPage.X` assignment).
    /// `editingProfileId` and `serviceVisit` are untouched.
    Open { page: SettingsPage },
    /// Remember a profile id and open the profile editor (old `openProfile`).
    /// Blank ids are ignored; non-blank ids are stored verbatim.
    OpenProfile { id: String },
    /// Bump `serviceVisit` and switch to `page` (old `openService`).
    OpenService { page: SettingsPage },
    /// Go to the parent page, or stay at root (old `page.parent ?: ROOT`).
    Back,
}

impl SettingsNavState {
    /// Parses a saved snapshot and repairs it to satisfy the invariants.
    ///
    /// A blank string restores [`Default`]; malformed JSON, a non-object shape,
    /// a wrong field type or an unknown page id is an `Err` so callers can
    /// decide how to recover (the JNI entry point starts from defaults, which
    /// means `root`). Unknown fields are ignored and missing fields take their
    /// default.
    pub fn restore(json: &str) -> Result<Self, serde_json::Error> {
        if json.trim().is_empty() {
            return Ok(Self::default());
        }
        // A snapshot must be a JSON object. Parsing through `Map` first stops
        // serde's positional struct form from accepting `[]`/`["root", ...]` as
        // a state, which would let a wrong wire shape silently restore defaults.
        let object: serde_json::Map<String, serde_json::Value> = serde_json::from_str(json)?;
        serde_json::from_value::<Self>(serde_json::Value::Object(object)).map(Self::normalized)
    }

    /// Serializes the snapshot in the camelCase wire shape.
    pub fn to_json(&self) -> Result<String, serde_json::Error> {
        serde_json::to_string(self)
    }

    /// Pure transition: returns the state after `event` without mutating `self`.
    pub fn apply(&self, event: &SettingsNavEvent) -> Self {
        let mut next = self.clone().normalized();
        match event {
            SettingsNavEvent::Open { page } => {
                // Old `page = SettingsPage.X`: only the page changes. A bare
                // open to `api_profile` without a remembered profile is
                // repaired to the profile list by `normalized()`.
                next.page = *page;
            }
            SettingsNavEvent::OpenProfile { id } => {
                // Old `openProfile(profile) { editingProfileId = profile.id;
                // ...; page = SettingsPage.API_PROFILE }`. A blank id cannot
                // identify a profile, so it is ignored without touching the
                // current page or a previously remembered id.
                if !id.trim().is_empty() {
                    next.editing_profile_id = Some(id.clone());
                    next.page = SettingsPage::ApiProfile;
                }
            }
            SettingsNavEvent::OpenService { page } => {
                // Old `openService(target) { serviceVisit++; page = target }`.
                next.service_visit = next.service_visit.saturating_add(1);
                next.page = *page;
            }
            SettingsNavEvent::Back => {
                // Old `previousPage(): page = page.parent ?: SettingsPage.ROOT`.
                next.page = next.page.parent().unwrap_or(SettingsPage::Root);
            }
        }
        next.normalized()
    }

    /// Parses one event JSON and applies it. Malformed events (including an
    /// unknown page id) return `Err` and leave the caller's state untouched
    /// (this method does not mutate).
    pub fn apply_json(&self, event_json: &str) -> Result<Self, serde_json::Error> {
        let event: SettingsNavEvent = serde_json::from_str(event_json)?;
        Ok(self.apply(&event))
    }

    /// Checks every invariant documented at module level.
    pub fn invariants_hold(&self) -> bool {
        let profile_id_shape = self
            .editing_profile_id
            .as_deref()
            .is_none_or(|id| !id.trim().is_empty());
        let profile_page_has_id =
            self.page != SettingsPage::ApiProfile || self.editing_profile_id.is_some();
        profile_id_shape && profile_page_has_id
    }

    /// Repairs every invariant deterministically:
    /// - a blank `editingProfileId` (`Some("")`, `Some("   ")`, ...) becomes
    ///   `None`; non-blank ids are kept verbatim (not trimmed);
    /// - `api_profile` without a remembered profile id falls back to its
    ///   parent `api_profiles`, the profile list; the other pages are never
    ///   rewritten (a remembered profile id is allowed on any page).
    fn normalized(mut self) -> Self {
        if self
            .editing_profile_id
            .as_deref()
            .is_some_and(|id| id.trim().is_empty())
        {
            self.editing_profile_id = None;
        }
        if self.page == SettingsPage::ApiProfile && self.editing_profile_id.is_none() {
            self.page = SettingsPage::ApiProfiles;
        }
        self
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const DEFAULT_JSON: &str = r#"{"page":"root","editingProfileId":null,"serviceVisit":0}"#;

    /// The single source of truth for the wire contract: every page, its
    /// snake_case id, its parent and its depth, in Kotlin declaration order.
    const TABLE: &[(SettingsPage, &str, Option<SettingsPage>, u32)] = &[
        (SettingsPage::Root, "root", None, 0),
        (SettingsPage::Data, "data", Some(SettingsPage::Root), 1),
        (
            SettingsPage::ApiProfiles,
            "api_profiles",
            Some(SettingsPage::Root),
            1,
        ),
        (
            SettingsPage::ApiProfile,
            "api_profile",
            Some(SettingsPage::ApiProfiles),
            2,
        ),
        (
            SettingsPage::SearchApi,
            "search_api",
            Some(SettingsPage::ApiProfiles),
            2,
        ),
        (
            SettingsPage::FilesApi,
            "files_api",
            Some(SettingsPage::ApiProfiles),
            2,
        ),
        (
            SettingsPage::ImageApi,
            "image_api",
            Some(SettingsPage::ApiProfiles),
            2,
        ),
        (
            SettingsPage::Presets,
            "presets",
            Some(SettingsPage::Root),
            1,
        ),
        (SettingsPage::Memory, "memory", Some(SettingsPage::Root), 1),
        (
            SettingsPage::Appearance,
            "appearance",
            Some(SettingsPage::Root),
            1,
        ),
        (SettingsPage::Chat, "chat", Some(SettingsPage::Root), 1),
        (
            SettingsPage::AutoCompact,
            "auto_compact",
            Some(SettingsPage::Chat),
            2,
        ),
        (
            SettingsPage::CotStyle,
            "cot_style",
            Some(SettingsPage::Chat),
            2,
        ),
        (
            SettingsPage::Thinking,
            "thinking",
            Some(SettingsPage::Chat),
            2,
        ),
        (
            SettingsPage::SearchSettings,
            "search_settings",
            Some(SettingsPage::Chat),
            2,
        ),
        (
            SettingsPage::LoadingWords,
            "loading_words",
            Some(SettingsPage::Chat),
            2,
        ),
        (SettingsPage::Voice, "voice", Some(SettingsPage::Root), 1),
        (
            SettingsPage::VoiceApi,
            "voice_api",
            Some(SettingsPage::Voice),
            2,
        ),
        (SettingsPage::Trash, "trash", Some(SettingsPage::Data), 2),
        (SettingsPage::Sync, "sync", Some(SettingsPage::Data), 2),
        (SettingsPage::Usage, "usage", Some(SettingsPage::Root), 1),
        (SettingsPage::About, "about", Some(SettingsPage::Root), 1),
        (
            SettingsPage::Licenses,
            "licenses",
            Some(SettingsPage::About),
            2,
        ),
        (
            SettingsPage::Diagnostics,
            "diagnostics",
            Some(SettingsPage::About),
            2,
        ),
    ];

    fn state(page: SettingsPage, profile: Option<&str>, visit: u32) -> SettingsNavState {
        SettingsNavState {
            page,
            editing_profile_id: profile.map(str::to_owned),
            service_visit: visit,
        }
    }

    fn apply(base: &SettingsNavState, event: SettingsNavEvent) -> SettingsNavState {
        base.apply(&event)
    }

    fn event(json: &str) -> SettingsNavEvent {
        serde_json::from_str(json).unwrap_or_else(|error| panic!("bad event {json}: {error}"))
    }

    #[test]
    fn default_state_is_root_without_profile_or_visits() {
        let default = SettingsNavState::default();
        assert_eq!(default.page, SettingsPage::Root);
        assert_eq!(default.editing_profile_id, None);
        assert_eq!(default.service_visit, 0);
        assert!(default.invariants_hold());
        assert_eq!(default.to_json().unwrap(), DEFAULT_JSON);
    }

    #[test]
    fn state_json_is_locked_and_camel_case() {
        assert_eq!(
            state(SettingsPage::ApiProfile, Some("p-1"), 3)
                .to_json()
                .unwrap(),
            r#"{"page":"api_profile","editingProfileId":"p-1","serviceVisit":3}"#
        );
        assert_eq!(
            state(SettingsPage::SearchApi, None, 2).to_json().unwrap(),
            r#"{"page":"search_api","editingProfileId":null,"serviceVisit":2}"#
        );
        // Every page serializes to its documented wire id, and the snapshot
        // keeps the struct field order page -> editingProfileId -> serviceVisit.
        for &(page, wire, _, _) in TABLE {
            let json = state(page, None, 0).to_json().unwrap();
            assert_eq!(
                json,
                format!(r#"{{"page":"{wire}","editingProfileId":null,"serviceVisit":0}}"#),
                "wire shape of {page:?}"
            );
        }
    }

    #[test]
    fn page_table_matches_kotlin_settings_page_order() {
        // Rust sole source of truth: ALL order, wire id (const + serde),
        // parent and depth all agree with TABLE.
        assert_eq!(SettingsPage::ALL.len(), 24);
        assert_eq!(TABLE.len(), 24);
        for (index, &(page, wire, parent, depth)) in TABLE.iter().enumerate() {
            assert_eq!(SettingsPage::ALL[index], page, "ALL order at {index}");
            assert_eq!(page.wire(), wire, "wire() of {page:?}");
            assert_eq!(
                serde_json::to_value(page).unwrap(),
                serde_json::Value::String(wire.to_owned()),
                "serde name of {page:?}"
            );
            assert_eq!(
                serde_json::from_value::<SettingsPage>(serde_json::Value::String(wire.to_owned()))
                    .unwrap(),
                page,
                "serde round trip of {wire}"
            );
            assert_eq!(page.parent(), parent, "parent of {page:?}");
            assert_eq!(page.depth(), depth, "depth of {page:?}");
        }
        // The wire ids are unique; all 24 ids are accounted for.
        let mut wires: Vec<&str> = TABLE.iter().map(|entry| entry.1).collect();
        wires.sort_unstable();
        wires.dedup();
        assert_eq!(wires.len(), 24);
        // Only root has no parent, and every parent is itself a valid page.
        assert_eq!(
            TABLE
                .iter()
                .filter(|entry| entry.2.is_none())
                .map(|entry| entry.0)
                .collect::<Vec<_>>(),
            vec![SettingsPage::Root]
        );
        for &(page, _, parent, depth) in TABLE {
            if let Some(parent) = parent {
                assert!(TABLE.iter().any(|entry| entry.0 == parent));
                assert_eq!(depth, parent.depth() + 1, "depth of {page:?}");
                assert_eq!(parent.parent(), page.parent().and_then(|p| p.parent()));
            }
        }
    }

    #[test]
    fn event_json_shapes_are_locked() {
        assert_eq!(
            serde_json::to_string(&SettingsNavEvent::Open {
                page: SettingsPage::CotStyle
            })
            .unwrap(),
            r#"{"type":"open","page":"cot_style"}"#
        );
        assert_eq!(
            serde_json::to_string(&SettingsNavEvent::OpenProfile {
                id: "p-1".to_owned()
            })
            .unwrap(),
            r#"{"type":"openProfile","id":"p-1"}"#
        );
        assert_eq!(
            serde_json::to_string(&SettingsNavEvent::OpenService {
                page: SettingsPage::SearchApi
            })
            .unwrap(),
            r#"{"type":"openService","page":"search_api"}"#
        );
        assert_eq!(
            serde_json::to_string(&SettingsNavEvent::Back).unwrap(),
            r#"{"type":"back"}"#
        );
        // ... and the same four strings parse back to the same events.
        assert_eq!(
            event(r#"{"type":"open","page":"cot_style"}"#),
            SettingsNavEvent::Open {
                page: SettingsPage::CotStyle
            }
        );
        assert_eq!(
            event(r#"{"type":"openProfile","id":"p-1"}"#),
            SettingsNavEvent::OpenProfile {
                id: "p-1".to_owned()
            }
        );
        assert_eq!(
            event(r#"{"type":"openService","page":"search_api"}"#),
            SettingsNavEvent::OpenService {
                page: SettingsPage::SearchApi
            }
        );
        assert_eq!(event(r#"{"type":"back"}"#), SettingsNavEvent::Back);
        // Unknown extra event fields are ignored by serde, like every other
        // wire event in chat-ui; they never change the transition.
        assert_eq!(
            event(r#"{"type":"back","page":"chat","future":true}"#),
            SettingsNavEvent::Back
        );
        assert_eq!(
            event(r#"{"type":"open","page":"chat","future":true}"#),
            SettingsNavEvent::Open {
                page: SettingsPage::Chat
            }
        );
    }

    #[test]
    fn event_json_rejects_unknown_pages_and_wrong_shapes() {
        for bad in [
            "",
            "not json",
            "[]",
            "{}",
            "null",
            r#"{"type":"open"}"#,
            r#"{"type":"open","page":null}"#,
            r#"{"type":"open","page":1}"#,
            r#"{"type":"open","page":"bogus"}"#,
            r#"{"type":"open","page":"ROOT"}"#,
            r#"{"type":"open","page":"api-profile"}"#,
            r#"{"type":"open","page":"api_profiles "}"#,
            r#"{"type":"openProfile"}"#,
            r#"{"type":"openProfile","id":null}"#,
            r#"{"type":"openProfile","id":1}"#,
            r#"{"type":"openService"}"#,
            r#"{"type":"openService","page":"bogus"}"#,
            r#"{"type":"open_service","page":"chat"}"#,
            r#"{"type":"closed"}"#,
            r#"{"type":"open","page":"chat"} trailing"#,
        ] {
            let base = state(SettingsPage::About, Some("p-1"), 2);
            assert!(
                base.apply_json(bad).is_err(),
                "bad event must be rejected: {bad}"
            );
            assert_eq!(base, state(SettingsPage::About, Some("p-1"), 2));
        }
    }

    #[test]
    fn open_switches_page_and_leaves_profile_and_visit_untouched() {
        let base = state(SettingsPage::CotStyle, Some("p-1"), 4);
        let next = apply(
            &base,
            SettingsNavEvent::Open {
                page: SettingsPage::Thinking,
            },
        );
        assert_eq!(next, state(SettingsPage::Thinking, Some("p-1"), 4));
        let next = apply(
            &next,
            SettingsNavEvent::Open {
                page: SettingsPage::Root,
            },
        );
        assert_eq!(next, state(SettingsPage::Root, Some("p-1"), 4));
        // Opening the page that is already current is a true no-op.
        assert_eq!(
            apply(
                &base,
                SettingsNavEvent::Open {
                    page: SettingsPage::CotStyle
                }
            ),
            base
        );
        // The receiver was never mutated.
        assert_eq!(base, state(SettingsPage::CotStyle, Some("p-1"), 4));
    }

    #[test]
    fn open_accepts_every_legal_page() {
        // A remembered profile id makes even api_profile reachable by `open`.
        let base = state(SettingsPage::Root, Some("p0"), 0);
        for &(page, wire, _, _) in TABLE {
            let next = base.apply_json(&format!(r#"{{"type":"open","page":"{wire}"}}"#));
            let next = next.unwrap_or_else(|error| panic!("open {wire}: {error}"));
            assert_eq!(next.page, page, "open {wire}");
            assert_eq!(
                next.editing_profile_id.as_deref(),
                Some("p0"),
                "open {wire}"
            );
            assert_eq!(next.service_visit, 0, "open {wire}");
            assert!(next.invariants_hold());
            assert_eq!(
                next.to_json().unwrap(),
                format!(r#"{{"page":"{wire}","editingProfileId":"p0","serviceVisit":0}}"#)
            );
        }
    }

    #[test]
    fn open_api_profile_without_remembered_profile_falls_back_to_profile_list() {
        let next = SettingsNavState::default().apply(&SettingsNavEvent::Open {
            page: SettingsPage::ApiProfile,
        });
        assert_eq!(next, state(SettingsPage::ApiProfiles, None, 0));
        assert!(next.invariants_hold());

        let next = state(SettingsPage::Chat, None, 3).apply(&SettingsNavEvent::Open {
            page: SettingsPage::ApiProfile,
        });
        assert_eq!(next, state(SettingsPage::ApiProfiles, None, 3));
    }

    #[test]
    fn open_api_profile_with_remembered_profile_enters_editor() {
        let next = state(SettingsPage::Root, Some("p9"), 2).apply(&SettingsNavEvent::Open {
            page: SettingsPage::ApiProfile,
        });
        assert_eq!(next, state(SettingsPage::ApiProfile, Some("p9"), 2));
    }

    #[test]
    fn open_profile_remembers_id_and_enters_editor() {
        let base = SettingsNavState::default();
        let opened = base.apply(&SettingsNavEvent::OpenProfile {
            id: "p-1".to_owned(),
        });
        assert_eq!(opened, state(SettingsPage::ApiProfile, Some("p-1"), 0));
        assert_eq!(
            opened.to_json().unwrap(),
            r#"{"page":"api_profile","editingProfileId":"p-1","serviceVisit":0}"#
        );
        // The same JSON through apply_json.
        assert_eq!(
            base.apply_json(r#"{"type":"openProfile","id":"p-1"}"#)
                .unwrap(),
            opened
        );
        // Editing another profile replaces the remembered id.
        let replaced = opened.apply(&SettingsNavEvent::OpenProfile {
            id: "p-2".to_owned(),
        });
        assert_eq!(replaced, state(SettingsPage::ApiProfile, Some("p-2"), 0));
        // Re-opening the same profile is a no-op.
        assert_eq!(
            replaced.apply(&SettingsNavEvent::OpenProfile {
                id: "p-2".to_owned()
            }),
            replaced
        );
        // Opening a profile from another page jumps back to the editor.
        let from_elsewhere =
            state(SettingsPage::About, Some("p-old"), 5).apply(&SettingsNavEvent::OpenProfile {
                id: "p-3".to_owned(),
            });
        assert_eq!(
            from_elsewhere,
            state(SettingsPage::ApiProfile, Some("p-3"), 5)
        );
    }

    #[test]
    fn open_profile_ignores_blank_ids() {
        for blank in ["", "   ", "\t\n"] {
            assert_eq!(
                SettingsNavState::default().apply(&SettingsNavEvent::OpenProfile {
                    id: blank.to_owned()
                }),
                SettingsNavState::default(),
                "blank id {blank:?} from default"
            );
            let base = state(SettingsPage::Chat, Some("p-1"), 2);
            assert_eq!(
                base.apply(&SettingsNavEvent::OpenProfile {
                    id: blank.to_owned()
                }),
                base,
                "blank id {blank:?} must not clear the remembered id or move"
            );
        }
    }

    #[test]
    fn open_profile_keeps_non_blank_id_verbatim() {
        let opened = SettingsNavState::default().apply(&SettingsNavEvent::OpenProfile {
            id: " p-1 ".to_owned(),
        });
        assert_eq!(opened, state(SettingsPage::ApiProfile, Some(" p-1 "), 0));
        assert!(opened.invariants_hold());
        // ... and it survives a snapshot round trip untouched.
        let restored = SettingsNavState::restore(&opened.to_json().unwrap()).unwrap();
        assert_eq!(restored, opened);
    }

    #[test]
    fn open_profile_does_not_touch_service_visit() {
        let next = state(SettingsPage::Root, None, 7).apply(&SettingsNavEvent::OpenProfile {
            id: "p-1".to_owned(),
        });
        assert_eq!(next, state(SettingsPage::ApiProfile, Some("p-1"), 7));
    }

    #[test]
    fn back_follows_the_parent_table_from_every_page() {
        for &(page, _, parent, _) in TABLE {
            // Remember a profile so even api_profile is a valid starting state.
            let base = state(page, Some("p-keep"), 5);
            assert!(base.invariants_hold(), "base for {page:?}");
            let next = base.apply(&SettingsNavEvent::Back);
            let expected = state(parent.unwrap_or(SettingsPage::Root), Some("p-keep"), 5);
            assert_eq!(next, expected, "back from {page:?}");
            assert!(next.invariants_hold(), "after back from {page:?}");
            assert_eq!(
                next.service_visit, 5,
                "back never changes visit from {page:?}"
            );
        }
    }

    #[test]
    fn back_from_root_is_a_noop() {
        assert_eq!(
            SettingsNavState::default().apply(&SettingsNavEvent::Back),
            SettingsNavState::default()
        );
        let with_profile = state(SettingsPage::Root, Some("p-1"), 2);
        assert_eq!(with_profile.apply(&SettingsNavEvent::Back), with_profile);
        // Repeated back at root stays at root without clearing anything.
        let mut cursor = state(SettingsPage::Chat, Some("p-1"), 3);
        for _ in 0..5 {
            cursor = cursor.apply(&SettingsNavEvent::Back);
        }
        assert_eq!(cursor, state(SettingsPage::Root, Some("p-1"), 3));
    }

    #[test]
    fn back_keeps_remembered_profile_id_when_leaving_the_editor() {
        // Old code never cleared editingProfileId: openProfile(p1) -> back ->
        // api_profiles (p1 remembered) -> back -> root (p1 still remembered).
        let opened = SettingsNavState::default().apply(&SettingsNavEvent::OpenProfile {
            id: "p1".to_owned(),
        });
        let list = opened.apply(&SettingsNavEvent::Back);
        assert_eq!(list, state(SettingsPage::ApiProfiles, Some("p1"), 0));
        let root = list.apply(&SettingsNavEvent::Back);
        assert_eq!(root, state(SettingsPage::Root, Some("p1"), 0));
        assert_eq!(
            root.to_json().unwrap(),
            r#"{"page":"root","editingProfileId":"p1","serviceVisit":0}"#
        );
    }

    #[test]
    fn back_from_nested_pages_walks_up_one_level_at_a_time() {
        let chains: &[(SettingsPage, &[SettingsPage])] = &[
            (
                SettingsPage::AutoCompact,
                &[SettingsPage::Chat, SettingsPage::Root],
            ),
            (
                SettingsPage::CotStyle,
                &[SettingsPage::Chat, SettingsPage::Root],
            ),
            (
                SettingsPage::Thinking,
                &[SettingsPage::Chat, SettingsPage::Root],
            ),
            (
                SettingsPage::SearchSettings,
                &[SettingsPage::Chat, SettingsPage::Root],
            ),
            (
                SettingsPage::LoadingWords,
                &[SettingsPage::Chat, SettingsPage::Root],
            ),
            (
                SettingsPage::VoiceApi,
                &[SettingsPage::Voice, SettingsPage::Root],
            ),
            (
                SettingsPage::Trash,
                &[SettingsPage::Data, SettingsPage::Root],
            ),
            (
                SettingsPage::Sync,
                &[SettingsPage::Data, SettingsPage::Root],
            ),
            (
                SettingsPage::Licenses,
                &[SettingsPage::About, SettingsPage::Root],
            ),
            (
                SettingsPage::Diagnostics,
                &[SettingsPage::About, SettingsPage::Root],
            ),
            (
                SettingsPage::SearchApi,
                &[SettingsPage::ApiProfiles, SettingsPage::Root],
            ),
            (
                SettingsPage::FilesApi,
                &[SettingsPage::ApiProfiles, SettingsPage::Root],
            ),
            (
                SettingsPage::ImageApi,
                &[SettingsPage::ApiProfiles, SettingsPage::Root],
            ),
        ];
        for &(start, trail) in chains {
            let mut cursor = state(start, None, 0);
            for &expected in trail {
                cursor = cursor.apply(&SettingsNavEvent::Back);
                assert_eq!(cursor.page, expected, "walk from {start:?}");
            }
            assert_eq!(cursor.page, SettingsPage::Root, "walk from {start:?}");
        }
    }

    #[test]
    fn open_service_increments_visit_each_time() {
        let mut cursor = SettingsNavState::default();
        cursor = cursor.apply(&SettingsNavEvent::OpenService {
            page: SettingsPage::SearchApi,
        });
        assert_eq!(cursor, state(SettingsPage::SearchApi, None, 1));
        // Re-opening the same service page is a new visit, as the old
        // `serviceVisit++; page = target` did.
        cursor = cursor.apply(&SettingsNavEvent::OpenService {
            page: SettingsPage::SearchApi,
        });
        assert_eq!(cursor, state(SettingsPage::SearchApi, None, 2));
        cursor = cursor.apply(&SettingsNavEvent::OpenService {
            page: SettingsPage::FilesApi,
        });
        assert_eq!(cursor, state(SettingsPage::FilesApi, None, 3));
        // Back to the list keeps the counter; re-opening image API bumps it once.
        cursor = cursor.apply(&SettingsNavEvent::Back);
        assert_eq!(cursor, state(SettingsPage::ApiProfiles, None, 3));
        cursor = cursor.apply(&SettingsNavEvent::OpenService {
            page: SettingsPage::ImageApi,
        });
        assert_eq!(cursor, state(SettingsPage::ImageApi, None, 4));
        cursor = cursor.apply(&SettingsNavEvent::Back);
        cursor = cursor.apply(&SettingsNavEvent::OpenService {
            page: SettingsPage::ImageApi,
        });
        assert_eq!(cursor, state(SettingsPage::ImageApi, None, 5));
        assert_eq!(
            cursor.to_json().unwrap(),
            r#"{"page":"image_api","editingProfileId":null,"serviceVisit":5}"#
        );
    }

    #[test]
    fn open_service_accepts_any_page_and_leaves_profile_untouched() {
        let next = state(SettingsPage::Chat, Some("p"), 0).apply(&SettingsNavEvent::OpenService {
            page: SettingsPage::CotStyle,
        });
        assert_eq!(next, state(SettingsPage::CotStyle, Some("p"), 1));
        let next = next.apply(&SettingsNavEvent::OpenService {
            page: SettingsPage::Root,
        });
        assert_eq!(next, state(SettingsPage::Root, Some("p"), 2));
        // `api_profile` without a remembered id falls back to the list after
        // the visit has been counted.
        let next = SettingsNavState::default().apply(&SettingsNavEvent::OpenService {
            page: SettingsPage::ApiProfile,
        });
        assert_eq!(next, state(SettingsPage::ApiProfiles, None, 1));
    }

    #[test]
    fn plain_open_never_bumps_service_visit() {
        let mut cursor = SettingsNavState::default();
        cursor = cursor.apply(&SettingsNavEvent::Open {
            page: SettingsPage::SearchApi,
        });
        assert_eq!(cursor, state(SettingsPage::SearchApi, None, 0));
        cursor = cursor.apply(&SettingsNavEvent::Back);
        cursor = cursor.apply(&SettingsNavEvent::Open {
            page: SettingsPage::ImageApi,
        });
        assert_eq!(cursor, state(SettingsPage::ImageApi, None, 0));
        cursor = cursor.apply(&SettingsNavEvent::Open {
            page: SettingsPage::FilesApi,
        });
        assert_eq!(cursor, state(SettingsPage::FilesApi, None, 0));
    }

    #[test]
    fn service_visit_saturates_instead_of_wrapping() {
        let next =
            state(SettingsPage::Root, None, u32::MAX).apply(&SettingsNavEvent::OpenService {
                page: SettingsPage::SearchApi,
            });
        assert_eq!(next, state(SettingsPage::SearchApi, None, u32::MAX));
    }

    #[test]
    fn profile_id_is_remembered_across_unrelated_pages() {
        let mut cursor = SettingsNavState::default();
        cursor = cursor.apply(&SettingsNavEvent::OpenProfile {
            id: "p1".to_owned(),
        });
        cursor = cursor.apply(&SettingsNavEvent::Back);
        for page in [
            SettingsPage::CotStyle,
            SettingsPage::About,
            SettingsPage::ApiProfiles,
            SettingsPage::Trash,
            SettingsPage::Root,
        ] {
            cursor = cursor.apply(&SettingsNavEvent::Open { page });
            assert_eq!(cursor.page, page);
            assert_eq!(
                cursor.editing_profile_id.as_deref(),
                Some("p1"),
                "profile remembered on {page:?}"
            );
        }
    }

    #[test]
    fn restore_round_trips_saved_snapshots() {
        let samples = [
            SettingsNavState::default(),
            state(SettingsPage::ApiProfile, Some("p-1"), 0),
            state(SettingsPage::ApiProfiles, Some("p-1"), 2),
            state(SettingsPage::Root, Some("p-1"), 0),
            state(SettingsPage::SearchApi, None, 3),
            state(SettingsPage::CotStyle, None, 7),
            state(SettingsPage::Licenses, None, u32::MAX),
        ];
        for sample in samples {
            let json = sample.to_json().unwrap();
            let restored = SettingsNavState::restore(&json).unwrap();
            assert_eq!(restored, sample, "round trip of {json}");
            assert!(restored.invariants_hold());
        }
        assert_eq!(
            SettingsNavState::restore(DEFAULT_JSON).unwrap(),
            SettingsNavState::default()
        );
    }

    #[test]
    fn restore_treats_blank_strings_as_default() {
        for blank in ["", "   ", "\n\t  \r\n"] {
            assert_eq!(
                SettingsNavState::restore(blank).unwrap(),
                SettingsNavState::default(),
                "blank restore {blank:?}"
            );
        }
    }

    #[test]
    fn restore_rejects_malformed_or_wrong_shaped_json() {
        for bad in [
            "not json",
            "{",
            "null",
            "[]",
            r#"["root",null,0]"#,
            r#""root""#,
            "0",
            r#"{"page":"bogus"}"#,
            r#"{"page":"ROOT"}"#,
            r#"{"page":"api-profile"}"#,
            r#"{"page":"api_profile "}"#,
            r#"{"page":null}"#,
            r#"{"page":1}"#,
            r#"{"page":["root"]}"#,
            r#"{"editingProfileId":1}"#,
            r#"{"editingProfileId":[]}"#,
            r#"{"serviceVisit":"1"}"#,
            r#"{"serviceVisit":-1}"#,
            r#"{"serviceVisit":1.5}"#,
            r#"{"serviceVisit":4294967296}"#,
            r#"{"serviceVisit":null}"#,
        ] {
            assert!(
                SettingsNavState::restore(bad).is_err(),
                "restore must reject {bad}"
            );
        }
    }

    #[test]
    fn restore_defaults_missing_fields_and_ignores_unknown_fields() {
        assert_eq!(
            SettingsNavState::restore("{}").unwrap(),
            SettingsNavState::default()
        );
        assert_eq!(
            SettingsNavState::restore(r#"{"page":"chat"}"#).unwrap(),
            state(SettingsPage::Chat, None, 0)
        );
        assert_eq!(
            SettingsNavState::restore(
                r#"{"page":"search_api","futureField":{"nested":true},"later":[1,2]}"#
            )
            .unwrap(),
            state(SettingsPage::SearchApi, None, 0)
        );
        assert_eq!(
            SettingsNavState::restore(r#"{"serviceVisit":3}"#).unwrap(),
            state(SettingsPage::Root, None, 3)
        );
        assert_eq!(
            SettingsNavState::restore(
                r#"{"editingProfileId":"p-1","page":"voice","serviceVisit":4,"future":null}"#
            )
            .unwrap(),
            state(SettingsPage::Voice, Some("p-1"), 4)
        );
    }

    #[test]
    fn restore_preserves_profile_id_on_non_profile_pages() {
        // A remembered id is not page-scoped: leaving the editor keeps it.
        let restored = SettingsNavState::restore(
            r#"{"page":"chat","editingProfileId":"p-1","serviceVisit":2}"#,
        )
        .unwrap();
        assert_eq!(restored, state(SettingsPage::Chat, Some("p-1"), 2));
        assert!(restored.invariants_hold());
    }

    #[test]
    fn restore_repairs_blank_profile_ids_to_none() {
        for (json, expected) in [
            (
                r#"{"page":"api_profiles","editingProfileId":""}"#,
                state(SettingsPage::ApiProfiles, None, 0),
            ),
            (
                r#"{"page":"chat","editingProfileId":"   ","serviceVisit":2}"#,
                state(SettingsPage::Chat, None, 2),
            ),
            (
                r#"{"page":"api_profile","editingProfileId":"   ","serviceVisit":2}"#,
                state(SettingsPage::ApiProfiles, None, 2),
            ),
            (
                r#"{"page":"api_profile","editingProfileId":null,"serviceVisit":4}"#,
                state(SettingsPage::ApiProfiles, None, 4),
            ),
            (
                r#"{"page":"api_profile","serviceVisit":1}"#,
                state(SettingsPage::ApiProfiles, None, 1),
            ),
        ] {
            let restored = SettingsNavState::restore(json).unwrap();
            assert_eq!(restored, expected, "repair of {json}");
            assert!(restored.invariants_hold());
            // The repaired snapshot is stable on the next round trip.
            assert_eq!(
                SettingsNavState::restore(&restored.to_json().unwrap()).unwrap(),
                expected
            );
        }
    }

    #[test]
    fn restore_keeps_a_valid_profile_editor_snapshot() {
        let json = r#"{"page":"api_profile","editingProfileId":"p-1","serviceVisit":2}"#;
        let restored = SettingsNavState::restore(json).unwrap();
        assert_eq!(restored, state(SettingsPage::ApiProfile, Some("p-1"), 2));
        assert_eq!(restored.to_json().unwrap(), json);
    }

    #[test]
    fn apply_json_accepts_the_documented_wire_events() {
        let mut expected = SettingsNavState::default();
        let steps: &[(&str, SettingsNavEvent)] = &[
            (
                r#"{"type":"open","page":"chat"}"#,
                SettingsNavEvent::Open {
                    page: SettingsPage::Chat,
                },
            ),
            (
                r#"{"type":"open","page":"cot_style"}"#,
                SettingsNavEvent::Open {
                    page: SettingsPage::CotStyle,
                },
            ),
            (
                r#"{"type":"openProfile","id":"p-1"}"#,
                SettingsNavEvent::OpenProfile {
                    id: "p-1".to_owned(),
                },
            ),
            (r#"{"type":"back"}"#, SettingsNavEvent::Back),
            (
                r#"{"type":"openService","page":"search_api"}"#,
                SettingsNavEvent::OpenService {
                    page: SettingsPage::SearchApi,
                },
            ),
            (r#"{"type":"back"}"#, SettingsNavEvent::Back),
            (
                r#"{"type":"openService","page":"files_api"}"#,
                SettingsNavEvent::OpenService {
                    page: SettingsPage::FilesApi,
                },
            ),
            (r#"{"type":"back"}"#, SettingsNavEvent::Back),
            (
                r#"{"type":"openService","page":"image_api"}"#,
                SettingsNavEvent::OpenService {
                    page: SettingsPage::ImageApi,
                },
            ),
            (r#"{"type":"back"}"#, SettingsNavEvent::Back),
            (
                r#"{"type":"open","page":"voice"}"#,
                SettingsNavEvent::Open {
                    page: SettingsPage::Voice,
                },
            ),
            (
                r#"{"type":"open","page":"voice_api"}"#,
                SettingsNavEvent::Open {
                    page: SettingsPage::VoiceApi,
                },
            ),
            (r#"{"type":"back"}"#, SettingsNavEvent::Back),
            (r#"{"type":"back"}"#, SettingsNavEvent::Back),
            (
                r#"{"type":"openProfile","id":"p-2"}"#,
                SettingsNavEvent::OpenProfile {
                    id: "p-2".to_owned(),
                },
            ),
            (r#"{"type":"back"}"#, SettingsNavEvent::Back),
        ];
        for &(json, ref event) in steps {
            let actual = expected
                .apply_json(json)
                .unwrap_or_else(|error| panic!("event {json}: {error}"));
            expected = expected.apply(event);
            assert!(expected.invariants_hold());
            assert_eq!(actual, expected, "event {json}");
            assert_eq!(actual.to_json().unwrap(), expected.to_json().unwrap());
        }
        assert_eq!(expected, state(SettingsPage::ApiProfiles, Some("p-2"), 3));
        assert_eq!(
            expected.to_json().unwrap(),
            r#"{"page":"api_profiles","editingProfileId":"p-2","serviceVisit":3}"#
        );
    }

    #[test]
    fn apply_json_is_a_pure_transition_that_never_mutates_the_receiver() {
        let base = state(SettingsPage::CotStyle, Some("p-1"), 2);
        let snapshot = base.clone();
        let _ = base
            .apply_json(r#"{"type":"openService","page":"image_api"}"#)
            .unwrap();
        let _ = base
            .apply_json(r#"{"type":"openProfile","id":"p-2"}"#)
            .unwrap();
        let _ = base.apply_json(r#"{"type":"back"}"#).unwrap();
        let _ = base.apply_json(r#"{"type":"open","page":"root"}"#).unwrap();
        let _ = base.apply_json(r#"{"type":"bad"}"#);
        assert_eq!(base, snapshot);
    }

    #[test]
    fn every_event_from_every_raw_state_holds_invariants_and_round_trips() {
        // Raw combinations include the dirty shapes normalization must repair:
        // blank ids, api_profile without an id and the extreme visit counter.
        let raw_states = {
            let mut states = Vec::new();
            for page in SettingsPage::ALL {
                for profile in [None, Some(""), Some("   "), Some("p-1"), Some(" p-1 ")] {
                    for visit in [0, 1, u32::MAX] {
                        states.push(state(page, profile, visit));
                    }
                }
            }
            states
        };
        let mut events: Vec<SettingsNavEvent> = Vec::new();
        for page in SettingsPage::ALL {
            events.push(SettingsNavEvent::Open { page });
            events.push(SettingsNavEvent::OpenService { page });
        }
        events.push(SettingsNavEvent::OpenProfile { id: String::new() });
        events.push(SettingsNavEvent::OpenProfile {
            id: "   ".to_owned(),
        });
        events.push(SettingsNavEvent::OpenProfile {
            id: "p-1".to_owned(),
        });
        events.push(SettingsNavEvent::Back);

        for raw in &raw_states {
            for event in &events {
                let next = raw.apply(event);
                assert!(
                    next.invariants_hold(),
                    "invariants after {event:?} from {raw:?}: {next:?}"
                );
                // Idempotent normalization: applying the event to an already
                // normalized base gives the same state.
                let normalized_base = SettingsNavState::restore(&raw.to_json().unwrap()).unwrap();
                assert_eq!(
                    raw.clone().normalized(),
                    normalized_base,
                    "normalized() must match restore() for {raw:?}"
                );
                assert_eq!(
                    normalized_base.apply(event),
                    next,
                    "event {event:?} from normalized {raw:?}"
                );
                assert_eq!(next.clone().normalized(), next, "idempotent normalize");
                // Every reachable snapshot round-trips through the wire.
                let json = next.to_json().unwrap();
                assert_eq!(
                    SettingsNavState::restore(&json).unwrap(),
                    next,
                    "restore round trip of {json}"
                );
            }
        }
    }
}
