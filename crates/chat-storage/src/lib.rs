//! JSON snapshot persistence for the Rust Simple Chat application.
//!
//! The storage format is an internal, versioned snapshot (`simplechat-snapshot`
//! v1). It deliberately uses the domain types from [`chat_core`] directly and is
//! separate from the Android legacy `simplechat-backup` export format. Legacy
//! backups are rejected rather than silently interpreted as snapshots.

use chat_core::{Conversation, Favorite, FavoriteFolder, Message, Preset, ROOT_PARENT};
use serde::{Deserialize, Serialize};
use std::collections::{HashMap, HashSet};
use std::ffi::{OsStr, OsString};
use std::fs::{self, File, OpenOptions};
use std::io::{self, ErrorKind, Write};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::time::{SystemTime, UNIX_EPOCH};
use thiserror::Error;

/// Identifier of the internal storage snapshot format.
///
/// This is intentionally different from `chat_core::BackupFile::FORMAT`
/// (`simplechat-backup`), which describes the Android legacy backup format.
pub const SNAPSHOT_FORMAT: &str = "simplechat-snapshot";
/// Current version of the internal storage snapshot format.
pub const SNAPSHOT_VERSION: u32 = 1;
/// Maximum accepted identifier length in bytes.
pub const MAX_ID_LENGTH: usize = 256;

static NEXT_TEMP_FILE: AtomicU64 = AtomicU64::new(0);

/// Errors returned while loading, validating or saving a snapshot.
#[derive(Debug, Error)]
pub enum StorageError {
    #[error("snapshot file not found: {0}")]
    NotFound(PathBuf),
    #[error("failed to read snapshot {path}: {source}")]
    Read {
        path: PathBuf,
        #[source]
        source: io::Error,
    },
    #[error("failed to write snapshot {path}: {source}")]
    Write {
        path: PathBuf,
        #[source]
        source: io::Error,
    },
    #[error("invalid snapshot JSON in {path}: {source}")]
    InvalidJson {
        path: PathBuf,
        #[source]
        source: serde_json::Error,
    },
    #[error("failed to serialize snapshot: {0}")]
    Serialization(#[source] serde_json::Error),
    #[error("unsupported snapshot format {0:?}")]
    UnsupportedFormat(String),
    #[error("unsupported snapshot version {found} (supported: {supported})")]
    UnsupportedVersion { found: u32, supported: u32 },
    #[error("invalid snapshot data: {0}")]
    InvalidData(String),
}

/// A complete, self-contained view of locally persisted chat data.
///
/// The snapshot stores normalized top-level collections using the existing
/// [`chat_core`] types. Messages reference conversations through
/// `Message::conversation_id`; favorites can reference favorite folders.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct Snapshot {
    pub format: String,
    pub version: u32,
    #[serde(default)]
    pub conversations: Vec<Conversation>,
    #[serde(default)]
    pub messages: Vec<Message>,
    #[serde(default)]
    pub presets: Vec<Preset>,
    #[serde(default)]
    pub favorite_folders: Vec<FavoriteFolder>,
    #[serde(default)]
    pub favorites: Vec<Favorite>,
}

impl Snapshot {
    /// Format marker written to and expected from snapshot files.
    pub const FORMAT: &'static str = SNAPSHOT_FORMAT;
    /// Format version written to and expected from snapshot files.
    pub const VERSION: u32 = SNAPSHOT_VERSION;

    /// Creates an empty snapshot in the current internal format.
    pub fn new() -> Self {
        Self {
            format: SNAPSHOT_FORMAT.to_owned(),
            version: SNAPSHOT_VERSION,
            conversations: Vec::new(),
            messages: Vec::new(),
            presets: Vec::new(),
            favorite_folders: Vec::new(),
            favorites: Vec::new(),
        }
    }

    /// Creates a snapshot from existing chat-core collections.
    pub fn from_parts(
        conversations: Vec<Conversation>,
        messages: Vec<Message>,
        presets: Vec<Preset>,
        favorite_folders: Vec<FavoriteFolder>,
        favorites: Vec<Favorite>,
    ) -> Self {
        Self {
            format: SNAPSHOT_FORMAT.to_owned(),
            version: SNAPSHOT_VERSION,
            conversations,
            messages,
            presets,
            favorite_folders,
            favorites,
        }
    }

    /// Validates the format/version marker and all stored records.
    pub fn validate(&self) -> Result<(), StorageError> {
        if self.format != SNAPSHOT_FORMAT {
            return Err(StorageError::UnsupportedFormat(self.format.clone()));
        }
        if self.version != SNAPSHOT_VERSION {
            return Err(StorageError::UnsupportedVersion {
                found: self.version,
                supported: SNAPSHOT_VERSION,
            });
        }
        self.validate_data()
    }

    fn validate_data(&self) -> Result<(), StorageError> {
        let mut conversation_ids = HashSet::new();
        for conversation in &self.conversations {
            validate_safe_id("conversation", &conversation.id)?;
            if !conversation_ids.insert(conversation.id.as_str()) {
                return invalid_data(format!("duplicate conversation id {:?}", conversation.id));
            }
            if let Some(preset_id) = &conversation.preset_id {
                validate_safe_id("preset", preset_id)?;
            }
        }

        let mut preset_ids = HashSet::new();
        for preset in &self.presets {
            validate_safe_id("preset", &preset.id)?;
            if !preset_ids.insert(preset.id.as_str()) {
                return invalid_data(format!("duplicate preset id {:?}", preset.id));
            }
            if preset.temperature.is_some_and(|value| !value.is_finite()) {
                return invalid_data(format!(
                    "preset {:?} has a non-finite temperature",
                    preset.id
                ));
            }
            if preset.top_p.is_some_and(|value| !value.is_finite()) {
                return invalid_data(format!("preset {:?} has a non-finite top_p", preset.id));
            }
        }

        let mut folder_ids = HashSet::new();
        for folder in &self.favorite_folders {
            validate_safe_id("favorite folder", &folder.id)?;
            if !folder_ids.insert(folder.id.as_str()) {
                return invalid_data(format!("duplicate favorite folder id {:?}", folder.id));
            }
        }

        let mut message_conversations: HashMap<&str, &str> = HashMap::new();
        for message in &self.messages {
            validate_safe_id("message", &message.id)?;
            validate_safe_id("conversation", &message.conversation_id)?;
            if !conversation_ids.contains(message.conversation_id.as_str()) {
                return invalid_data(format!(
                    "message {:?} references missing conversation {:?}",
                    message.id, message.conversation_id
                ));
            }
            if message_conversations
                .insert(message.id.as_str(), message.conversation_id.as_str())
                .is_some()
            {
                return invalid_data(format!("duplicate message id {:?}", message.id));
            }
        }

        // Parents can appear after their children in the vector, so validate
        // references after all message ids are known.
        for message in &self.messages {
            if is_root_parent(&message.parent_id) {
                continue;
            }
            validate_safe_id("message parent", &message.parent_id)?;
            if message.parent_id == message.id {
                return invalid_data(format!("message {:?} cannot be its own parent", message.id));
            }
            match message_conversations.get(message.parent_id.as_str()) {
                None => {
                    return invalid_data(format!(
                        "message {:?} references missing parent {:?}",
                        message.id, message.parent_id
                    ));
                }
                Some(parent_conversation) if *parent_conversation != message.conversation_id => {
                    return invalid_data(format!(
                        "message {:?} has parent {:?} in another conversation",
                        message.id, message.parent_id
                    ));
                }
                Some(_) => {}
            }
        }

        // Reject cycles in the message tree.
        let parent_by_id: HashMap<&str, &str> = self
            .messages
            .iter()
            .map(|message| (message.id.as_str(), message.parent_id.as_str()))
            .collect();
        for message in &self.messages {
            let mut seen = HashSet::new();
            let mut cursor = message.id.as_str();
            loop {
                if !seen.insert(cursor) {
                    return invalid_data(format!(
                        "message tree cycle detected at {:?}",
                        message.id
                    ));
                }
                let parent = parent_by_id.get(cursor).copied().unwrap_or_default();
                if is_root_parent(parent) {
                    break;
                }
                cursor = parent;
            }
        }

        let mut favorite_ids = HashSet::new();
        for favorite in &self.favorites {
            validate_safe_id("favorite", &favorite.id)?;
            if !favorite_ids.insert(favorite.id.as_str()) {
                return invalid_data(format!("duplicate favorite id {:?}", favorite.id));
            }
            validate_safe_id("favorite message", &favorite.message_id)?;
            if !message_conversations.contains_key(favorite.message_id.as_str()) {
                return invalid_data(format!(
                    "favorite {:?} references missing message {:?}",
                    favorite.id, favorite.message_id
                ));
            }
            if let Some(folder_id) = &favorite.folder_id {
                validate_safe_id("favorite folder", folder_id)?;
                if !folder_ids.contains(folder_id.as_str()) {
                    return invalid_data(format!(
                        "favorite {:?} references missing folder {:?}",
                        favorite.id, folder_id
                    ));
                }
            }
        }

        Ok(())
    }
}

impl Default for Snapshot {
    fn default() -> Self {
        Self::new()
    }
}

fn invalid_data<T>(message: impl Into<String>) -> Result<T, StorageError> {
    Err(StorageError::InvalidData(message.into()))
}

fn is_root_parent(parent_id: &str) -> bool {
    parent_id.is_empty() || parent_id == ROOT_PARENT
}

/// Returns true when `id` is safe to use as an internal storage identifier.
///
/// Safe identifiers are non-empty, at most [`MAX_ID_LENGTH`] bytes, contain no
/// whitespace or control characters, no path separators or Windows-reserved
/// filename characters, do not start or end with a dot, and do not name a
/// Windows reserved device (`CON`, `NUL`, `COM1`, ...). Unicode letters are
/// allowed.
pub fn is_safe_id(id: &str) -> bool {
    if id.is_empty() || id.len() > MAX_ID_LENGTH {
        return false;
    }
    if id == "." || id == ".." || id.starts_with('.') || id.ends_with('.') {
        return false;
    }
    let mut has_non_dot = false;
    for ch in id.chars() {
        if ch == '.' {
            continue;
        }
        has_non_dot = true;
        if ch.is_control() || ch.is_whitespace() {
            return false;
        }
        if matches!(ch, '/' | '\\' | '<' | '>' | ':' | '"' | '|' | '?' | '*') {
            return false;
        }
    }
    if !has_non_dot {
        return false;
    }
    let stem = id.split('.').next().unwrap_or(id);
    !is_windows_reserved_name(stem)
}

fn is_windows_reserved_name(stem: &str) -> bool {
    let upper = stem.to_ascii_uppercase();
    if matches!(upper.as_str(), "CON" | "PRN" | "AUX" | "NUL") {
        return true;
    }
    let bytes = upper.as_bytes();
    bytes.len() == 4
        && (upper.starts_with("COM") || upper.starts_with("LPT"))
        && matches!(bytes[3], b'1'..=b'9')
}

/// Validates an identifier and returns a descriptive [`StorageError::InvalidData`].
pub fn validate_safe_id(kind: &str, id: &str) -> Result<(), StorageError> {
    if is_safe_id(id) {
        Ok(())
    } else {
        invalid_data(format!("{kind} id {id:?} is not safe"))
    }
}

/// Repository that loads and atomically saves [`Snapshot`] JSON files.
#[derive(Debug, Clone)]
pub struct JsonSnapshotRepository {
    path: PathBuf,
}

/// Alias for callers that prefer the shorter repository name.
pub type SnapshotRepository = JsonSnapshotRepository;

impl JsonSnapshotRepository {
    /// Creates a repository handle for `path`. No I/O is performed here.
    pub fn new(path: impl Into<PathBuf>) -> Self {
        Self { path: path.into() }
    }

    /// Path of the snapshot file managed by this repository.
    pub fn path(&self) -> &Path {
        &self.path
    }

    /// Returns true when the snapshot file currently exists.
    pub fn exists(&self) -> bool {
        self.path.is_file()
    }

    /// Loads and validates the snapshot file.
    ///
    /// Returns [`StorageError::NotFound`] when the file does not exist. A
    /// legacy `simplechat-backup` payload is rejected with
    /// [`StorageError::UnsupportedFormat`] before its body is interpreted.
    pub fn load(&self) -> Result<Snapshot, StorageError> {
        let bytes = match fs::read(&self.path) {
            Ok(bytes) => bytes,
            Err(source) if source.kind() == ErrorKind::NotFound => {
                return Err(StorageError::NotFound(self.path.clone()));
            }
            Err(source) => {
                return Err(StorageError::Read {
                    path: self.path.clone(),
                    source,
                });
            }
        };

        let header: SnapshotHeader =
            serde_json::from_slice(&bytes).map_err(|source| StorageError::InvalidJson {
                path: self.path.clone(),
                source,
            })?;
        if header.format != SNAPSHOT_FORMAT {
            return Err(StorageError::UnsupportedFormat(header.format));
        }
        if header.version != SNAPSHOT_VERSION {
            return Err(StorageError::UnsupportedVersion {
                found: header.version,
                supported: SNAPSHOT_VERSION,
            });
        }

        let snapshot: Snapshot =
            serde_json::from_slice(&bytes).map_err(|source| StorageError::InvalidJson {
                path: self.path.clone(),
                source,
            })?;
        snapshot.validate_data()?;
        Ok(snapshot)
    }

    /// Loads the snapshot, or returns an empty snapshot when the file is absent.
    ///
    /// Corrupt, unsupported, or invalid snapshot files still return an error.
    pub fn load_or_default(&self) -> Result<Snapshot, StorageError> {
        match self.load() {
            Ok(snapshot) => Ok(snapshot),
            Err(StorageError::NotFound(_)) => Ok(Snapshot::new()),
            Err(error) => Err(error),
        }
    }

    /// Validates and atomically replaces the snapshot file.
    ///
    /// The payload is fully validated and serialized before any file is
    /// touched. Data is written to a uniquely named temporary file in the same
    /// directory, flushed and synced, then renamed over the target path. If any
    /// step fails, the temporary file is removed and the previous target file
    /// is left unchanged.
    pub fn save(&self, snapshot: &Snapshot) -> Result<(), StorageError> {
        snapshot.validate()?;

        let mut bytes = serde_json::to_vec_pretty(snapshot).map_err(StorageError::Serialization)?;
        bytes.push(b'\n');

        let parent = self.parent_dir();
        fs::create_dir_all(parent).map_err(|source| StorageError::Write {
            path: self.path.clone(),
            source,
        })?;

        let temp_path =
            self.write_temp_file(parent, &bytes)
                .map_err(|source| StorageError::Write {
                    path: self.path.clone(),
                    source,
                })?;

        if let Err(source) = fs::rename(&temp_path, &self.path) {
            let _ = fs::remove_file(&temp_path);
            return Err(StorageError::Write {
                path: self.path.clone(),
                source,
            });
        }

        sync_directory(parent);
        Ok(())
    }

    fn parent_dir(&self) -> &Path {
        match self.path.parent() {
            Some(parent) if !parent.as_os_str().is_empty() => parent,
            _ => Path::new("."),
        }
    }

    fn write_temp_file(&self, parent: &Path, bytes: &[u8]) -> io::Result<PathBuf> {
        let (temp_path, mut file) = self.create_temp_file(parent)?;
        let write_result = (|| -> io::Result<()> {
            file.write_all(bytes)?;
            file.flush()?;
            file.sync_all()
        })();
        drop(file);
        match write_result {
            Ok(()) => Ok(temp_path),
            Err(error) => {
                let _ = fs::remove_file(&temp_path);
                Err(error)
            }
        }
    }

    fn create_temp_file(&self, parent: &Path) -> io::Result<(PathBuf, File)> {
        let file_name: OsString = self
            .path
            .file_name()
            .map(OsStr::to_os_string)
            .unwrap_or_else(|| OsString::from("snapshot.json"));

        for _ in 0..256 {
            let sequence = NEXT_TEMP_FILE.fetch_add(1, Ordering::Relaxed);
            let nanos = SystemTime::now()
                .duration_since(UNIX_EPOCH)
                .map(|duration| duration.as_nanos())
                .unwrap_or(0);
            let mut temp_name = OsString::from(".");
            temp_name.push(&file_name);
            temp_name.push(format!(
                ".{}.{}.{}.tmp",
                std::process::id(),
                nanos,
                sequence
            ));
            let temp_path = parent.join(temp_name);
            match OpenOptions::new()
                .write(true)
                .create_new(true)
                .open(&temp_path)
            {
                Ok(file) => return Ok((temp_path, file)),
                Err(error) if error.kind() == ErrorKind::AlreadyExists => continue,
                Err(error) => return Err(error),
            }
        }

        Err(io::Error::new(
            ErrorKind::AlreadyExists,
            "unable to allocate a unique temporary snapshot file",
        ))
    }
}

#[derive(Deserialize)]
struct SnapshotHeader {
    format: String,
    version: u32,
}

fn sync_directory(_parent: &Path) {
    #[cfg(unix)]
    {
        if let Ok(directory) = File::open(_parent) {
            let _ = directory.sync_all();
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use chat_core::{
        Attachment, BackupConversation, BackupFile, Citation, MessageLight, MessageStatus, Role,
    };
    use serde_json::Value;
    use std::sync::atomic::AtomicU64;
    use std::time::{SystemTime, UNIX_EPOCH};

    static NEXT_TEST_DIR: AtomicU64 = AtomicU64::new(0);

    struct TestDir {
        path: PathBuf,
    }

    impl TestDir {
        fn new(label: &str) -> Self {
            let nanos = SystemTime::now()
                .duration_since(UNIX_EPOCH)
                .map(|duration| duration.as_nanos())
                .unwrap_or(0);
            let sequence = NEXT_TEST_DIR.fetch_add(1, Ordering::Relaxed);
            let path = std::env::temp_dir().join(format!(
                "chat-storage-{label}-{}-{nanos}-{sequence}",
                std::process::id()
            ));
            fs::create_dir_all(&path).expect("create unique test directory");
            Self { path }
        }

        fn join(&self, name: &str) -> PathBuf {
            self.path.join(name)
        }
    }

    impl Drop for TestDir {
        fn drop(&mut self) {
            let _ = fs::remove_dir_all(&self.path);
        }
    }

    fn sample_conversation(id: &str, preset_id: Option<&str>) -> Conversation {
        Conversation {
            id: id.to_owned(),
            title: format!("Conversation {id}"),
            preset_id: preset_id.map(str::to_owned),
            created_at: 1_700_000_000_000,
            updated_at: 1_700_000_100_000,
            pinned: true,
            archived: false,
            wallpaper: Some("wallpaper://sunset".to_owned()),
        }
    }

    fn sample_message(
        id: &str,
        conversation_id: &str,
        parent_id: &str,
        role: Role,
        active: bool,
    ) -> Message {
        Message {
            id: id.to_owned(),
            conversation_id: conversation_id.to_owned(),
            parent_id: parent_id.to_owned(),
            role,
            content: format!("content for {id}"),
            reasoning: format!("reasoning for {id}"),
            status: MessageStatus::Complete,
            active,
            visible: true,
            trashed_at: None,
            variant_index: if active { 0 } else { 1 },
            version_group: Some(format!("group-{parent_id}")),
            created_at: 1_700_000_200_000,
            updated_at: 1_700_000_300_000,
            attachments: vec![Attachment {
                id: format!("att-{id}"),
                name: "photo.png".to_owned(),
                mime_type: "image/png".to_owned(),
                local_path: Some("files/photo.png".to_owned()),
                width: Some(640),
                height: Some(480),
                byte_count: Some(42_424),
            }],
            citations: vec![Citation {
                url: "https://example.com/source".to_owned(),
                title: Some("Example".to_owned()),
            }],
        }
    }

    fn sample_snapshot() -> Snapshot {
        let conversation_a = sample_conversation("conv-a", Some("preset-1"));
        let mut conversation_b = sample_conversation("conv-b", None);
        conversation_b.pinned = false;
        conversation_b.archived = true;
        conversation_b.wallpaper = None;

        Snapshot::from_parts(
            vec![conversation_a, conversation_b],
            vec![
                sample_message("msg-1", "conv-a", ROOT_PARENT, Role::User, true),
                sample_message("msg-2", "conv-a", "msg-1", Role::Assistant, true),
                sample_message("msg-3", "conv-a", "msg-1", Role::Assistant, false),
                sample_message("msg-4", "conv-b", "", Role::System, true),
                sample_message("msg-5", "conv-b", "msg-4", Role::Tool, true),
            ],
            vec![Preset {
                id: "preset-1".to_owned(),
                name: "Writer".to_owned(),
                system_prompt: "Write clearly.".to_owned(),
                model: Some("deepseek-chat".to_owned()),
                temperature: Some(0.7),
                top_p: Some(0.9),
            }],
            vec![FavoriteFolder {
                id: "folder-1".to_owned(),
                name: "Favorites".to_owned(),
                created_at: 1_700_000_000_000,
            }],
            vec![
                Favorite {
                    id: "fav-1".to_owned(),
                    message_id: "msg-2".to_owned(),
                    folder_id: Some("folder-1".to_owned()),
                    note: "Useful answer".to_owned(),
                    created_at: 1_700_000_400_000,
                },
                Favorite {
                    id: "fav-2".to_owned(),
                    message_id: "msg-4".to_owned(),
                    folder_id: None,
                    note: String::new(),
                    created_at: 1_700_000_500_000,
                },
            ],
        )
    }

    fn assert_no_temp_files(directory: &Path) {
        let entries: Vec<String> = fs::read_dir(directory)
            .expect("read directory")
            .map(|entry| {
                entry
                    .expect("directory entry")
                    .file_name()
                    .to_string_lossy()
                    .into_owned()
            })
            .collect();
        assert!(
            entries.iter().all(|name| !name.ends_with(".tmp")),
            "temporary files left behind: {entries:?}"
        );
    }

    #[test]
    fn snapshot_round_trips_all_core_types_and_chat_tree_semantics() {
        let dir = TestDir::new("roundtrip");
        let path = dir.join("nested").join("snapshot.json");
        let repository = JsonSnapshotRepository::new(&path);
        let snapshot = sample_snapshot();

        assert!(!repository.exists());
        repository.save(&snapshot).expect("save snapshot");
        assert!(repository.exists());
        assert!(path.is_file());
        assert_no_temp_files(path.parent().unwrap());

        let raw = fs::read_to_string(&path).expect("read raw snapshot");
        let json: Value = serde_json::from_str(&raw).expect("valid snapshot JSON");
        assert_eq!(json["format"], SNAPSHOT_FORMAT);
        assert_eq!(json["version"], SNAPSHOT_VERSION);
        assert_ne!(SNAPSHOT_FORMAT, BackupFile::FORMAT);
        assert_ne!(SNAPSHOT_VERSION, BackupFile::VERSION);
        assert!(json["conversations"].is_array());
        assert!(json["messages"].is_array());
        assert!(json["presets"].is_array());
        assert!(json["favorite_folders"].is_array());
        assert!(json["favorites"].is_array());
        assert!(json.get("favoriteFolders").is_none());
        assert!(raw.ends_with('\n'));

        // A fresh repository handle must reload the exact same domain data.
        let reloaded = JsonSnapshotRepository::new(&path)
            .load()
            .expect("reload snapshot");
        assert_eq!(reloaded, snapshot);

        // Existing chat-core message-tree helpers work on reloaded messages.
        let conversation_a_lights: Vec<MessageLight> = reloaded
            .messages
            .iter()
            .filter(|message| message.conversation_id == "conv-a")
            .map(MessageLight::from)
            .collect();
        let active: Vec<String> = chat_core::message_tree::active_path(&conversation_a_lights)
            .into_iter()
            .map(|message| message.id)
            .collect();
        assert_eq!(active, vec!["msg-1", "msg-2"]);

        let conversation_b_lights: Vec<MessageLight> = reloaded
            .messages
            .iter()
            .filter(|message| message.conversation_id == "conv-b")
            .map(MessageLight::from)
            .collect();
        let active_b: Vec<String> = chat_core::message_tree::active_path(&conversation_b_lights)
            .into_iter()
            .map(|message| message.id)
            .collect();
        assert_eq!(active_b, vec!["msg-4", "msg-5"]);
    }

    #[test]
    fn load_missing_file_is_not_found_and_load_or_default_is_empty() {
        let dir = TestDir::new("missing");
        let repository = JsonSnapshotRepository::new(dir.join("absent.json"));

        match repository.load() {
            Err(StorageError::NotFound(path)) => assert_eq!(path, repository.path()),
            other => panic!("expected NotFound, got {other:?}"),
        }
        assert_eq!(
            repository.load_or_default().expect("default snapshot"),
            Snapshot::new()
        );
    }

    #[test]
    fn corrupt_json_and_missing_header_are_errors_not_defaults() {
        let dir = TestDir::new("corrupt");
        let path = dir.join("snapshot.json");
        fs::write(&path, b"{not valid json").unwrap();
        let repository = JsonSnapshotRepository::new(&path);

        assert!(matches!(
            repository.load(),
            Err(StorageError::InvalidJson { .. })
        ));
        assert!(matches!(
            repository.load_or_default(),
            Err(StorageError::InvalidJson { .. })
        ));

        fs::write(&path, br#"{"conversations": [], "messages": []}"#).unwrap();
        assert!(matches!(
            repository.load(),
            Err(StorageError::InvalidJson { .. })
        ));
    }

    #[test]
    fn rejects_legacy_android_backup_payloads() {
        let dir = TestDir::new("legacy");
        let path = dir.join("legacy-backup.json");
        let mut backup = BackupFile::new(1_700_000_000_000);
        backup.conversations.push(BackupConversation {
            conversation: sample_conversation("conv-legacy", None),
            messages: Vec::new(),
        });
        backup.presets.push(Preset {
            id: "preset-legacy".to_owned(),
            name: "Legacy".to_owned(),
            system_prompt: "Legacy prompt".to_owned(),
            model: None,
            temperature: None,
            top_p: None,
        });
        fs::write(&path, serde_json::to_vec_pretty(&backup).unwrap()).unwrap();

        let repository = JsonSnapshotRepository::new(&path);
        match repository.load() {
            Err(StorageError::UnsupportedFormat(format)) => {
                assert_eq!(format, "simplechat-backup");
                assert_eq!(format, BackupFile::FORMAT);
            }
            other => panic!("expected UnsupportedFormat, got {other:?}"),
        }
        assert!(matches!(
            repository.load_or_default(),
            Err(StorageError::UnsupportedFormat(_))
        ));
    }

    #[test]
    fn rejects_unknown_snapshot_versions_even_with_known_fields() {
        let dir = TestDir::new("version");
        let path = dir.join("snapshot.json");
        let payload = serde_json::json!({
            "format": SNAPSHOT_FORMAT,
            "version": SNAPSHOT_VERSION + 1,
            "conversations": [],
            "messages": [],
            "presets": [],
            "favorite_folders": [],
            "favorites": [],
            "future_field": true
        });
        fs::write(&path, serde_json::to_vec_pretty(&payload).unwrap()).unwrap();

        let repository = JsonSnapshotRepository::new(&path);
        match repository.load() {
            Err(StorageError::UnsupportedVersion { found, supported }) => {
                assert_eq!(found, SNAPSHOT_VERSION + 1);
                assert_eq!(supported, SNAPSHOT_VERSION);
            }
            other => panic!("expected UnsupportedVersion, got {other:?}"),
        }
        assert!(matches!(
            repository.load_or_default(),
            Err(StorageError::UnsupportedVersion { .. })
        ));
    }

    #[test]
    fn overwriting_existing_snapshot_is_complete_and_leaves_no_temp_files() {
        let dir = TestDir::new("overwrite");
        let path = dir.join("snapshot.json");
        let repository = JsonSnapshotRepository::new(&path);

        let first = sample_snapshot();
        repository.save(&first).unwrap();

        let mut second = Snapshot::new();
        second.presets.push(Preset {
            id: "preset-only".to_owned(),
            name: "Only".to_owned(),
            system_prompt: String::new(),
            model: None,
            temperature: Some(-0.25),
            top_p: None,
        });
        repository.save(&second).unwrap();

        assert_eq!(repository.load().unwrap(), second);
        let mut names: Vec<String> = fs::read_dir(&dir.path)
            .unwrap()
            .map(|entry| entry.unwrap().file_name().to_string_lossy().into_owned())
            .collect();
        names.sort();
        assert_eq!(names, vec!["snapshot.json"]);
    }

    #[test]
    fn invalid_snapshot_fails_before_touching_existing_file_or_temp_files() {
        let dir = TestDir::new("atomic-invalid");
        let path = dir.join("snapshot.json");
        let repository = JsonSnapshotRepository::new(&path);

        let original = sample_snapshot();
        repository.save(&original).unwrap();
        let original_bytes = fs::read(&path).unwrap();

        let mut invalid = original.clone();
        invalid.messages[0].id = "../escape".to_owned();
        match repository.save(&invalid) {
            Err(StorageError::InvalidData(message)) => {
                assert!(
                    message.contains("not safe"),
                    "unexpected message: {message}"
                );
            }
            other => panic!("expected InvalidData, got {other:?}"),
        }

        assert_eq!(fs::read(&path).unwrap(), original_bytes);
        assert_eq!(repository.load().unwrap(), original);
        assert_no_temp_files(&dir.path);
    }

    #[test]
    fn save_failure_cleans_up_temp_and_preserves_state() {
        let dir = TestDir::new("failure");
        let target_dir = dir.join("target-is-directory");
        fs::create_dir(&target_dir).unwrap();

        // Rename of the temporary file over an existing directory must fail.
        let repository = JsonSnapshotRepository::new(&target_dir);
        match repository.save(&Snapshot::new()) {
            Err(StorageError::Write { .. }) => {}
            other => panic!("expected Write error, got {other:?}"),
        }
        assert_no_temp_files(&dir.path);

        // A parent path that is a regular file must fail without panicking.
        let blocker = dir.join("parent-is-file");
        fs::write(&blocker, b"not a directory").unwrap();
        let repository = JsonSnapshotRepository::new(blocker.join("snapshot.json"));
        match repository.save(&Snapshot::new()) {
            Err(StorageError::Write { .. }) => {}
            other => panic!("expected Write error, got {other:?}"),
        }
        assert_no_temp_files(&dir.path);
    }

    #[test]
    fn safe_id_policy_rejects_traversal_and_reserved_names() {
        let too_long = "a".repeat(MAX_ID_LENGTH + 1);
        let bad_ids = [
            "",
            ".",
            "..",
            "../evil",
            "a/b",
            "a\\b",
            ".hidden",
            "trailing.",
            "has space",
            "line\nbreak",
            "tab\tid",
            "a:b",
            "a*b",
            "a?b",
            "a\"b",
            "a<b",
            "a>b",
            "a|b",
            "CON",
            "nul",
            "COM1",
            "lpt9.txt",
            too_long.as_str(),
        ];
        for bad in bad_ids {
            assert!(!is_safe_id(bad), "{bad:?} should be rejected as unsafe");
            assert!(validate_safe_id("test", bad).is_err());
        }

        let good_ids = [
            "conv-1",
            "550e8400-e29b-41d4-a716-446655440000",
            "__root__",
            "group.1",
            "id#1",
            "会话一",
        ];
        for good in good_ids {
            assert!(is_safe_id(good), "{good:?} should be accepted as safe");
            assert!(validate_safe_id("test", good).is_ok());
        }
    }

    #[test]
    fn validation_rejects_dangling_duplicate_unsafe_and_cyclic_records() {
        let valid = sample_snapshot();
        assert!(valid.validate().is_ok());
        assert!(valid.validate_data().is_ok());

        fn assert_invalid(snapshot: &Snapshot) {
            match snapshot.validate() {
                Err(StorageError::InvalidData(_)) => {}
                other => panic!("expected InvalidData, got {other:?}"),
            }
        }

        // Unsafe and duplicate conversation ids.
        let mut snapshot = valid.clone();
        snapshot.conversations[0].id = "../conv".to_owned();
        assert_invalid(&snapshot);

        let mut snapshot = valid.clone();
        snapshot.conversations[1].id = "conv-a".to_owned();
        assert_invalid(&snapshot);

        let mut snapshot = valid.clone();
        snapshot.conversations[0].preset_id = Some("../preset".to_owned());
        assert_invalid(&snapshot);

        // Message id safety, uniqueness, and conversation references.
        let mut snapshot = valid.clone();
        snapshot.messages[0].id = "bad/id".to_owned();
        assert_invalid(&snapshot);

        let mut snapshot = valid.clone();
        snapshot.messages[1].id = "msg-1".to_owned();
        assert_invalid(&snapshot);

        let mut snapshot = valid.clone();
        snapshot.messages[0].conversation_id = "missing-conv".to_owned();
        assert_invalid(&snapshot);

        // Parent existence, cross-conversation parents, self-parent and cycles.
        let mut snapshot = valid.clone();
        snapshot.messages[0].parent_id = "missing-parent".to_owned();
        assert_invalid(&snapshot);

        let mut snapshot = valid.clone();
        snapshot.messages[0].parent_id = "msg-4".to_owned();
        assert_invalid(&snapshot);

        let mut snapshot = valid.clone();
        snapshot.messages[0].parent_id = "msg-1".to_owned();
        assert_invalid(&snapshot);

        let mut snapshot = valid.clone();
        snapshot.messages[0].parent_id = "msg-2".to_owned();
        assert_invalid(&snapshot);

        // Presets, favorite folders, and favorites.
        let mut snapshot = valid.clone();
        snapshot.presets[0].id = "..".to_owned();
        assert_invalid(&snapshot);

        let mut snapshot = valid.clone();
        snapshot.presets.push(snapshot.presets[0].clone());
        assert_invalid(&snapshot);

        let mut snapshot = valid.clone();
        snapshot.presets[0].temperature = Some(f32::NAN);
        assert_invalid(&snapshot);

        let mut snapshot = valid.clone();
        snapshot.favorite_folders[0].id = "bad:folder".to_owned();
        assert_invalid(&snapshot);

        let mut snapshot = valid.clone();
        snapshot
            .favorite_folders
            .push(snapshot.favorite_folders[0].clone());
        assert_invalid(&snapshot);

        let mut snapshot = valid.clone();
        snapshot.favorites[0].id = "../fav".to_owned();
        assert_invalid(&snapshot);

        let mut snapshot = valid.clone();
        snapshot.favorites.push(snapshot.favorites[0].clone());
        assert_invalid(&snapshot);

        let mut snapshot = valid.clone();
        snapshot.favorites[0].message_id = "missing-message".to_owned();
        assert_invalid(&snapshot);

        let mut snapshot = valid.clone();
        snapshot.favorites[0].folder_id = Some("missing-folder".to_owned());
        assert_invalid(&snapshot);

        let mut snapshot = valid.clone();
        snapshot.favorites[0].folder_id = Some("../folder".to_owned());
        assert_invalid(&snapshot);
    }

    #[test]
    fn repository_rejects_wrong_format_and_version_before_writing() {
        let dir = TestDir::new("bad-header");
        let path = dir.join("snapshot.json");
        let repository = JsonSnapshotRepository::new(&path);

        let mut snapshot = Snapshot::new();
        snapshot.format = BackupFile::FORMAT.to_owned();
        match repository.save(&snapshot) {
            Err(StorageError::UnsupportedFormat(format)) => {
                assert_eq!(format, BackupFile::FORMAT);
            }
            other => panic!("expected UnsupportedFormat, got {other:?}"),
        }
        assert!(!path.exists());

        let mut snapshot = Snapshot::new();
        snapshot.version = SNAPSHOT_VERSION + 1;
        assert!(matches!(
            repository.save(&snapshot),
            Err(StorageError::UnsupportedVersion { .. })
        ));
        assert!(!path.exists());
        assert_no_temp_files(&dir.path);
    }
}
