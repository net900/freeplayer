//! SQLite storage for local playback state, ported from
//! `shell/lib/core/storage/library_db.dart`.
//!
//! The Dart client binds `winsqlite3.dll` by hand; this port uses a bundled
//! SQLite so the same code runs on Windows and Android. The schema, query
//! order and every special case (resume points, hidden rows, the 300-row
//! position cap, the JSON import) are kept from the original.

use std::collections::{BTreeMap, BTreeSet};
use std::fs;
use std::io::Read;
use std::path::{Path, PathBuf};
use std::time::{SystemTime, UNIX_EPOCH};

use rusqlite::{params, Connection, OptionalExtension, TransactionBehavior};
use serde_json::Value;
use thiserror::Error;

#[derive(Debug, Error)]
pub enum StoreError {
    #[error(transparent)]
    Sqlite(#[from] rusqlite::Error),
    #[error(transparent)]
    Io(#[from] std::io::Error),
}

const MAX_MIGRATION_JSON_BYTES: u64 = 16 * 1024 * 1024;

const SCHEMA: &str = r#"
CREATE TABLE IF NOT EXISTS history (
  series_key TEXT PRIMARY KEY,
  title TEXT NOT NULL DEFAULT '',
  cover TEXT NOT NULL DEFAULT '',
  source_id TEXT NOT NULL DEFAULT '',
  item_id TEXT NOT NULL DEFAULT '',
  episode_id TEXT NOT NULL DEFAULT '',
  episode_index INTEGER NOT NULL DEFAULT 0,
  position_sec INTEGER NOT NULL DEFAULT 0,
  duration_sec INTEGER NOT NULL DEFAULT 0,
  updated_at TEXT NOT NULL DEFAULT '',
  episode_count INTEGER NOT NULL DEFAULT 0,
  finished INTEGER NOT NULL DEFAULT 0,
  category TEXT NOT NULL DEFAULT ''
);
CREATE TABLE IF NOT EXISTS episode_positions (
  series_key TEXT NOT NULL,
  episode_id TEXT NOT NULL,
  position_sec INTEGER NOT NULL DEFAULT 0,
  duration_sec INTEGER NOT NULL DEFAULT 0,
  completed INTEGER NOT NULL DEFAULT 0,
  updated_at TEXT NOT NULL DEFAULT '',
  PRIMARY KEY (series_key, episode_id)
);
CREATE TABLE IF NOT EXISTS favorites (
  series_key TEXT PRIMARY KEY,
  title TEXT NOT NULL DEFAULT '',
  cover TEXT NOT NULL DEFAULT '',
  source_id TEXT NOT NULL DEFAULT '',
  item_id TEXT NOT NULL DEFAULT '',
  episode_id TEXT NOT NULL DEFAULT '',
  episode_index INTEGER NOT NULL DEFAULT 0,
  position_sec INTEGER NOT NULL DEFAULT 0,
  duration_sec INTEGER NOT NULL DEFAULT 0,
  updated_at TEXT NOT NULL DEFAULT '',
  episode_count INTEGER NOT NULL DEFAULT 0,
  finished INTEGER NOT NULL DEFAULT 0,
  category TEXT NOT NULL DEFAULT ''
);
CREATE TABLE IF NOT EXISTS downloads (
  asset_id TEXT PRIMARY KEY,
  series_key TEXT NOT NULL DEFAULT '',
  title TEXT NOT NULL DEFAULT '',
  path TEXT NOT NULL DEFAULT '',
  bytes INTEGER NOT NULL DEFAULT 0,
  state TEXT NOT NULL DEFAULT 'queued',
  created_at TEXT NOT NULL DEFAULT '',
  episode_id TEXT NOT NULL DEFAULT '',
  episode_label TEXT NOT NULL DEFAULT '',
  quality TEXT NOT NULL DEFAULT '',
  cover TEXT NOT NULL DEFAULT '',
  episode_index INTEGER NOT NULL DEFAULT 0,
  segments_done INTEGER NOT NULL DEFAULT 0,
  segments_total INTEGER NOT NULL DEFAULT 0
);
CREATE TABLE IF NOT EXISTS hidden_favorites (series_key TEXT PRIMARY KEY);
CREATE TABLE IF NOT EXISTS hidden_history (series_key TEXT PRIMARY KEY);
CREATE TABLE IF NOT EXISTS meta (key TEXT PRIMARY KEY, value TEXT NOT NULL DEFAULT '');
"#;

/// One row of `history` or `favorites`.
#[derive(Debug, Clone, Default, PartialEq, Eq, serde::Serialize)]
pub struct SeriesRecord {
    pub series_key: String,
    pub title: String,
    pub cover: String,
    pub source_id: String,
    pub item_id: String,
    pub episode_id: String,
    pub episode_index: i64,
    pub position_sec: i64,
    pub duration_sec: i64,
    pub updated_at: String,
    pub episode_count: i64,
    pub finished: bool,
    pub category: String,
}

/// One row of `downloads`.
#[derive(Debug, Clone, Default, PartialEq, Eq, serde::Serialize)]
pub struct DownloadRecord {
    pub asset_id: String,
    pub series_key: String,
    pub title: String,
    pub path: String,
    pub bytes: i64,
    pub state: String,
    pub created_at: String,
    pub episode_id: String,
    pub episode_label: String,
    pub quality: String,
    pub cover: String,
    pub episode_index: i64,
    pub segments_done: i64,
    pub segments_total: i64,
}

#[derive(Debug, Clone, Copy, Default, PartialEq, Eq, serde::Serialize)]
pub struct EpisodeProgress {
    pub position: i64,
    pub duration: i64,
}

pub struct LibraryDb {
    conn: Connection,
    migration_ok: bool,
}

impl LibraryDb {
    /// Opens (or creates) the database and imports the old `library.json`
    /// once, exactly like the Dart client.
    pub fn open(path: impl AsRef<Path>) -> Result<Self, StoreError> {
        let path = path.as_ref();
        if let Some(parent) = path.parent() {
            if !parent.as_os_str().is_empty() {
                fs::create_dir_all(parent)?;
            }
        }
        let conn = Connection::open(path)?;
        let mut db = Self::from_connection(conn)?;
        db.migration_ok = db.migrate_json(path);
        Ok(db)
    }

    /// Opens the database; if the existing file cannot be read (for example a
    /// corrupt or truncated SQLite file), moves it and its WAL/SHM siblings to
    /// `*.corrupt-*` backups and starts a fresh database instead of failing
    /// application startup. The original bytes are preserved for recovery.
    pub fn open_recovering(path: impl AsRef<Path>) -> Result<Self, StoreError> {
        let path = path.as_ref();
        match Self::open(path) {
            Ok(db) => Ok(db),
            Err(error) => {
                if !path.is_file() {
                    return Err(error);
                }
                let stamp = SystemTime::now()
                    .duration_since(UNIX_EPOCH)
                    .map(|duration| duration.as_nanos())
                    .unwrap_or(0);
                let mut moved = false;
                for candidate in [
                    path.to_path_buf(),
                    append_suffix(path, "-wal"),
                    append_suffix(path, "-shm"),
                    append_suffix(path, "-journal"),
                ] {
                    if !candidate.exists() {
                        continue;
                    }
                    let backup = append_suffix(&candidate, &format!(".corrupt-{stamp}"));
                    if fs::rename(&candidate, &backup).is_ok() {
                        moved = true;
                    }
                }
                if !moved {
                    return Err(error);
                }
                Self::open(path)
            }
        }
    }

    /// In-memory database for tests; no JSON import.
    pub fn open_in_memory() -> Result<Self, StoreError> {
        Self::from_connection(Connection::open_in_memory()?)
    }

    fn from_connection(conn: Connection) -> Result<Self, StoreError> {
        conn.execute_batch("PRAGMA journal_mode=WAL; PRAGMA synchronous=NORMAL;")?;
        conn.execute_batch(SCHEMA)?;
        Ok(Self {
            conn,
            migration_ok: true,
        })
    }

    /// False when the one-time JSON import failed; the caller can keep using
    /// the JSON store for this session instead of showing an empty library.
    pub fn migration_ok(&self) -> bool {
        self.migration_ok
    }

    // ---------------------------------------------------------------- reads

    pub fn history(&self) -> Result<Vec<SeriesRecord>, StoreError> {
        query_series(&self.conn, "SELECT * FROM history ORDER BY rowid DESC")
    }

    pub fn favorites(&self) -> Result<Vec<SeriesRecord>, StoreError> {
        query_series(&self.conn, "SELECT * FROM favorites ORDER BY rowid DESC")
    }

    pub fn downloads(&self) -> Result<Vec<DownloadRecord>, StoreError> {
        let mut statement = self
            .conn
            .prepare("SELECT * FROM downloads ORDER BY rowid DESC")?;
        let rows = statement.query_map([], |row| {
            Ok(DownloadRecord {
                asset_id: row.get("asset_id")?,
                series_key: row.get("series_key")?,
                title: row.get("title")?,
                path: row.get("path")?,
                bytes: row.get("bytes")?,
                state: row.get("state")?,
                created_at: row.get("created_at")?,
                episode_id: row.get("episode_id")?,
                episode_label: row.get("episode_label")?,
                quality: row.get("quality")?,
                cover: row.get("cover")?,
                episode_index: row.get("episode_index")?,
                segments_done: row.get("segments_done")?,
                segments_total: row.get("segments_total")?,
            })
        })?;
        Ok(rows.collect::<rusqlite::Result<Vec<_>>>()?)
    }

    /// episode id -> resume seconds. A finished episode keeps its duration
    /// (or 6 seconds) so the episode drawer can mark it watched.
    pub fn episode_positions(&self, series_key: &str) -> Result<BTreeMap<String, i64>, StoreError> {
        let mut statement = self.conn.prepare(
            "SELECT episode_id, position_sec, duration_sec, completed \
             FROM episode_positions WHERE series_key = ?1",
        )?;
        let rows = statement.query_map([series_key], |row| {
            let episode_id: String = row.get(0)?;
            let position: i64 = row.get(1)?;
            let duration: i64 = row.get(2)?;
            let completed: i64 = row.get(3)?;
            Ok((episode_id, position, duration, completed))
        })?;
        let mut out = BTreeMap::new();
        for row in rows {
            let (episode_id, position, duration, completed) = row?;
            // A completed episode stays "watched" even while it is being
            // replayed from the beginning; callers use the duration marker.
            if completed == 1 {
                out.insert(episode_id, if duration > 0 { duration } else { 6 });
            } else if position > 0 {
                out.insert(episode_id, position);
            }
        }
        Ok(out)
    }

    /// `"{series}|{episode}"` -> position/duration, for rows with both.
    pub fn episode_progress(&self) -> Result<BTreeMap<String, EpisodeProgress>, StoreError> {
        let mut statement = self.conn.prepare(
            "SELECT series_key, episode_id, position_sec, duration_sec FROM episode_positions",
        )?;
        let rows = statement.query_map([], |row| {
            Ok((
                row.get::<_, String>(0)?,
                row.get::<_, String>(1)?,
                row.get::<_, i64>(2)?,
                row.get::<_, i64>(3)?,
            ))
        })?;
        let mut out = BTreeMap::new();
        for row in rows {
            let (series_key, episode_id, position, duration) = row?;
            if position <= 0 || duration <= 0 {
                continue;
            }
            out.insert(
                format!("{series_key}|{episode_id}"),
                EpisodeProgress { position, duration },
            );
        }
        Ok(out)
    }

    /// Resume seconds for one episode. A finished row (or one saved at the
    /// very end) restarts from zero.
    pub fn episode_resume(&self, series_key: &str, episode_id: &str) -> Result<i64, StoreError> {
        let row: Option<(i64, i64, i64)> = self
            .conn
            .query_row(
                "SELECT position_sec, duration_sec, completed FROM episode_positions \
                 WHERE series_key = ?1 AND episode_id = ?2 LIMIT 1",
                params![series_key, episode_id],
                |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?)),
            )
            .optional()?;
        let Some((position, duration, completed)) = row else {
            return Ok(0);
        };
        if completed == 1 {
            return Ok(0);
        }
        if position <= 0 {
            return Ok(0);
        }
        if duration > 0 && position >= duration - 5 {
            return Ok(0);
        }
        Ok(position)
    }

    pub fn playback_rate(&self) -> Result<f64, StoreError> {
        let value = self.meta("playback_rate")?;
        let Some(value) = value else {
            return Ok(1.0);
        };
        match value.parse::<f64>() {
            Ok(rate) if (0.25..=5.0).contains(&rate) => Ok(rate),
            _ => Ok(1.0),
        }
    }

    pub fn hidden_favorites(&self) -> Result<BTreeSet<String>, StoreError> {
        self.hidden("hidden_favorites")
    }

    pub fn hidden_history(&self) -> Result<BTreeSet<String>, StoreError> {
        self.hidden("hidden_history")
    }

    fn hidden(&self, table: &str) -> Result<BTreeSet<String>, StoreError> {
        let table = match table {
            "hidden_favorites" => "hidden_favorites",
            "hidden_history" => "hidden_history",
            _ => {
                return Err(StoreError::Io(std::io::Error::other(
                    "unknown hidden table",
                )))
            }
        };
        let mut statement = self
            .conn
            .prepare(&format!("SELECT series_key FROM {table}"))?;
        let rows = statement.query_map([], |row| row.get::<_, String>(0))?;
        let mut out = BTreeSet::new();
        for row in rows {
            let key = row?;
            if !key.is_empty() {
                out.insert(key);
            }
        }
        Ok(out)
    }

    // --------------------------------------------------------------- writes

    pub fn record_progress(&mut self, record: &SeriesRecord) -> Result<(), StoreError> {
        let tx = self
            .conn
            .transaction_with_behavior(TransactionBehavior::Immediate)?;
        write_series(&tx, "history", record)?;
        tx.execute(
            "DELETE FROM hidden_history WHERE series_key = ?1",
            [&record.series_key],
        )?;
        tx.commit()?;
        Ok(())
    }

    pub fn record_episode_position(
        &mut self,
        series_key: &str,
        episode_id: &str,
        position_sec: i64,
        duration_sec: i64,
        completed: bool,
        updated_at: &str,
    ) -> Result<(), StoreError> {
        write_position(
            &self.conn,
            series_key,
            episode_id,
            position_sec,
            duration_sec,
            completed,
            updated_at,
        )?;
        self.prune_positions()
    }

    /// One transaction for a progress tick: history row plus the resume point.
    /// Replaying an already finished episode keeps both the history row and
    /// the per-episode row marked completed.
    pub fn record_playback(
        &mut self,
        record: &SeriesRecord,
        resume_position_sec: i64,
        resume_duration_sec: i64,
        completed: bool,
    ) -> Result<(), StoreError> {
        let tx = self
            .conn
            .transaction_with_behavior(TransactionBehavior::Immediate)?;
        let prior: Option<(String, bool, i64, i64)> = tx
            .query_row(
                "SELECT episode_id, finished, position_sec, duration_sec FROM history \
                 WHERE series_key = ?1",
                [&record.series_key],
                |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?, row.get(3)?)),
            )
            .optional()?;
        let prior_completed = prior.as_ref().is_some_and(|(episode, finished, pos, dur)| {
            *episode == record.episode_id
                && (*finished || (*dur > 0 && *pos > 0 && *pos >= dur.saturating_sub(5)))
        });
        let mut stored = record.clone();
        if prior_completed {
            stored.finished = true;
        }
        write_series(&tx, "history", &stored)?;
        tx.execute(
            "DELETE FROM hidden_history WHERE series_key = ?1",
            [&record.series_key],
        )?;
        if !record.episode_id.is_empty() {
            write_position(
                &tx,
                &record.series_key,
                &record.episode_id,
                resume_position_sec,
                resume_duration_sec,
                completed || prior_completed,
                &record.updated_at,
            )?;
        }
        tx.commit()?;
        self.prune_positions()
    }

    pub fn set_playback_rate(&mut self, rate: f64) -> Result<(), StoreError> {
        self.set_meta("playback_rate", &format_dart_double(rate))
    }

    /// Per-series speed override, stored as a JSON map in `meta`. A series
    /// without an entry falls back to the global default speed.
    pub fn series_playback_rate(&self, series_key: &str) -> Result<Option<f64>, StoreError> {
        if series_key.is_empty() {
            return Ok(None);
        }
        let Some(raw) = self.meta("series_playback_rates")? else {
            return Ok(None);
        };
        let rates: BTreeMap<String, f64> = serde_json::from_str(&raw).unwrap_or_default();
        Ok(rates
            .get(series_key)
            .copied()
            .filter(|rate| (0.25..=5.0).contains(rate)))
    }

    pub fn set_series_playback_rate(
        &mut self,
        series_key: &str,
        rate: f64,
    ) -> Result<(), StoreError> {
        if series_key.is_empty() || !rate.is_finite() || !(0.25..=5.0).contains(&rate) {
            return Ok(());
        }
        let mut rates: BTreeMap<String, f64> = self
            .meta("series_playback_rates")?
            .and_then(|raw| serde_json::from_str(&raw).ok())
            .unwrap_or_default();
        rates.insert(series_key.to_string(), rate);
        let encoded = serde_json::to_string(&rates).unwrap_or_else(|_| "{}".to_string());
        self.set_meta("series_playback_rates", &encoded)
    }

    pub fn toggle_favorite(&mut self, record: &SeriesRecord) -> Result<(), StoreError> {
        if record.series_key.is_empty() {
            return Ok(());
        }
        let exists: bool = self
            .conn
            .query_row(
                "SELECT 1 FROM favorites WHERE series_key = ?1",
                [&record.series_key],
                |_| Ok(true),
            )
            .optional()?
            .unwrap_or(false);
        let tx = self
            .conn
            .transaction_with_behavior(TransactionBehavior::Immediate)?;
        if exists {
            tx.execute(
                "DELETE FROM favorites WHERE series_key = ?1",
                [&record.series_key],
            )?;
        } else {
            write_series(&tx, "favorites", record)?;
            tx.execute(
                "DELETE FROM hidden_favorites WHERE series_key = ?1",
                [&record.series_key],
            )?;
        }
        tx.commit()?;
        Ok(())
    }

    pub fn is_favorite(&self, series_key: &str) -> Result<bool, StoreError> {
        Ok(self
            .conn
            .query_row(
                "SELECT 1 FROM favorites WHERE series_key = ?1",
                [series_key],
                |_| Ok(true),
            )
            .optional()?
            .unwrap_or(false))
    }

    pub fn remove_favorites(&mut self, keys: &BTreeSet<String>) -> Result<(), StoreError> {
        if keys.is_empty() {
            return Ok(());
        }
        let tx = self
            .conn
            .transaction_with_behavior(TransactionBehavior::Immediate)?;
        for key in keys {
            tx.execute("DELETE FROM favorites WHERE series_key = ?1", [key])?;
            tx.execute(
                "INSERT OR IGNORE INTO hidden_favorites(series_key) VALUES(?1)",
                [key],
            )?;
        }
        tx.commit()?;
        Ok(())
    }

    pub fn remove_history(&mut self, keys: &BTreeSet<String>) -> Result<(), StoreError> {
        if keys.is_empty() {
            return Ok(());
        }
        let tx = self
            .conn
            .transaction_with_behavior(TransactionBehavior::Immediate)?;
        for key in keys {
            tx.execute("DELETE FROM history WHERE series_key = ?1", [key])?;
            tx.execute(
                "INSERT OR IGNORE INTO hidden_history(series_key) VALUES(?1)",
                [key],
            )?;
        }
        tx.commit()?;
        Ok(())
    }

    pub fn add_download(&mut self, record: &DownloadRecord) -> Result<(), StoreError> {
        write_download(&self.conn, record)?;
        Ok(())
    }

    pub fn remove_download(&mut self, asset_id: &str) -> Result<(), StoreError> {
        self.conn
            .execute("DELETE FROM downloads WHERE asset_id = ?1", [asset_id])?;
        Ok(())
    }

    pub fn meta(&self, key: &str) -> Result<Option<String>, StoreError> {
        Ok(self
            .conn
            .query_row("SELECT value FROM meta WHERE key = ?1", [key], |row| {
                row.get(0)
            })
            .optional()?)
    }

    pub fn set_meta(&mut self, key: &str, value: &str) -> Result<(), StoreError> {
        self.conn.execute(
            "INSERT OR REPLACE INTO meta(key,value) VALUES(?1,?2)",
            params![key, value],
        )?;
        Ok(())
    }

    fn prune_positions(&self) -> Result<(), StoreError> {
        self.conn.execute(
            "DELETE FROM episode_positions WHERE rowid NOT IN ( \
             SELECT rowid FROM episode_positions ORDER BY updated_at DESC LIMIT 300 \
             )",
            [],
        )?;
        Ok(())
    }

    /// Releases the file handle; the app keeps one database for its lifetime.
    pub fn close(self) -> Result<(), StoreError> {
        let _ = self.conn.execute_batch("PRAGMA wal_checkpoint(TRUNCATE)");
        Ok(())
    }

    // ------------------------------------------------------------- migration

    /// Imports the old single-file state once and keeps the file as a backup.
    /// Returns false when the import failed, so the caller can keep reading
    /// the JSON store for this session.
    pub fn migrate_json(&mut self, db_path: &Path) -> bool {
        self.try_migrate_json(db_path).is_ok()
    }

    fn try_migrate_json(&mut self, db_path: &Path) -> Result<(), StoreError> {
        if self.meta("migrated")?.is_some() {
            return Ok(());
        }
        let json_path = json_sibling(db_path);
        if !json_path.exists() {
            self.set_meta("migrated", "1")?;
            return Ok(());
        }
        let metadata = fs::metadata(&json_path)?;
        if !metadata.is_file() || metadata.len() > MAX_MIGRATION_JSON_BYTES {
            return Err(StoreError::Io(std::io::Error::other(
                "library.json is too large or not a file",
            )));
        }
        let mut bytes = Vec::new();
        fs::File::open(&json_path)?
            .take(MAX_MIGRATION_JSON_BYTES + 1)
            .read_to_end(&mut bytes)?;
        if bytes.len() as u64 > MAX_MIGRATION_JSON_BYTES {
            return Err(StoreError::Io(std::io::Error::other(
                "library.json is too large",
            )));
        }
        let raw = String::from_utf8(bytes)
            .map_err(|_| StoreError::Io(std::io::Error::other("library.json is not UTF-8")))?;
        let parsed: Value = serde_json::from_str(&raw)
            .map_err(|_| StoreError::Io(std::io::Error::other("library.json is not JSON")))?;
        let Value::Object(object) = parsed else {
            return Ok(());
        };

        let tx = self
            .conn
            .transaction_with_behavior(TransactionBehavior::Immediate)?;
        for row in list(object.get("history")) {
            write_series(&tx, "history", &SeriesRecord::from_json(row))?;
        }
        for row in list(object.get("favorites")) {
            write_series(&tx, "favorites", &SeriesRecord::from_json(row))?;
        }
        if let Some(Value::Object(positions)) = object.get("episode_positions") {
            for (key, value) in positions {
                let Some((series_key, episode_id)) = key.split_once('|') else {
                    continue;
                };
                let row = map_or_empty(value);
                write_position(
                    &tx,
                    series_key,
                    episode_id,
                    int_or(row.get("position_sec")),
                    int_or(row.get("duration_sec")),
                    false,
                    &text_or(row.get("updated_at")),
                )?;
            }
        }
        for row in list(object.get("downloads")) {
            write_download(&tx, &DownloadRecord::from_json(row))?;
        }
        for key in list(object.get("hidden_favorites")) {
            tx.execute(
                "INSERT OR IGNORE INTO hidden_favorites(series_key) VALUES(?1)",
                [text_or(Some(key))],
            )?;
        }
        for key in list(object.get("hidden_history")) {
            tx.execute(
                "INSERT OR IGNORE INTO hidden_history(series_key) VALUES(?1)",
                [text_or(Some(key))],
            )?;
        }
        if let Some(rate) = object.get("playback_rate").and_then(Value::as_f64) {
            tx.execute(
                "INSERT OR REPLACE INTO meta(key,value) VALUES('playback_rate', ?1)",
                [format_dart_double(rate)],
            )?;
        }
        // Mark the import done in the same transaction as the copied rows so a
        // crash cannot re-import the old JSON over newer database progress.
        tx.execute(
            "INSERT OR REPLACE INTO meta(key,value) VALUES('migrated', '1')",
            [],
        )?;
        tx.commit()?;
        Ok(())
    }
}

fn append_suffix(path: &Path, suffix: &str) -> PathBuf {
    let mut name = path.as_os_str().to_os_string();
    name.push(suffix);
    PathBuf::from(name)
}

fn json_sibling(db_path: &Path) -> PathBuf {
    if db_path.to_string_lossy().ends_with(".db") {
        db_path.with_extension("json")
    } else {
        let mut path = db_path.as_os_str().to_os_string();
        path.push(".json");
        PathBuf::from(path)
    }
}

fn query_series(conn: &Connection, sql: &str) -> Result<Vec<SeriesRecord>, StoreError> {
    let mut statement = conn.prepare(sql)?;
    let rows = statement.query_map([], |row| {
        Ok(SeriesRecord {
            series_key: row.get("series_key")?,
            title: row.get("title")?,
            cover: row.get("cover")?,
            source_id: row.get("source_id")?,
            item_id: row.get("item_id")?,
            episode_id: row.get("episode_id")?,
            episode_index: row.get("episode_index")?,
            position_sec: row.get("position_sec")?,
            duration_sec: row.get("duration_sec")?,
            updated_at: row.get("updated_at")?,
            episode_count: row.get("episode_count")?,
            finished: row.get::<_, i64>("finished")? != 0,
            category: row.get("category")?,
        })
    })?;
    Ok(rows.collect::<rusqlite::Result<Vec<_>>>()?)
}

fn write_series(conn: &Connection, table: &str, record: &SeriesRecord) -> rusqlite::Result<()> {
    let table = match table {
        "history" => "history",
        "favorites" => "favorites",
        _ => return Err(rusqlite::Error::InvalidQuery),
    };
    conn.execute(
        &format!(
            "INSERT OR REPLACE INTO {table} ( \
             series_key,title,cover,source_id,item_id,episode_id,episode_index, \
             position_sec,duration_sec,updated_at,episode_count,finished,category \
             ) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)"
        ),
        params![
            record.series_key,
            record.title,
            record.cover,
            record.source_id,
            record.item_id,
            record.episode_id,
            record.episode_index,
            record.position_sec,
            record.duration_sec,
            record.updated_at,
            record.episode_count,
            record.finished as i64,
            record.category,
        ],
    )?;
    Ok(())
}

#[allow(clippy::too_many_arguments)]
fn write_position(
    conn: &Connection,
    series_key: &str,
    episode_id: &str,
    position_sec: i64,
    duration_sec: i64,
    completed: bool,
    updated_at: &str,
) -> rusqlite::Result<()> {
    conn.execute(
        "INSERT INTO episode_positions ( \
         series_key,episode_id,position_sec,duration_sec,completed,updated_at \
         ) VALUES(?,?,?,?,?,?) \
         ON CONFLICT(series_key, episode_id) DO UPDATE SET \
         position_sec = excluded.position_sec, \
         duration_sec = CASE WHEN excluded.duration_sec > 0 THEN excluded.duration_sec \
                             ELSE episode_positions.duration_sec END, \
         completed = CASE WHEN episode_positions.completed = 1 OR excluded.completed = 1 \
                          THEN 1 ELSE 0 END, \
         updated_at = excluded.updated_at",
        params![
            series_key,
            episode_id,
            position_sec,
            duration_sec,
            completed as i64,
            updated_at,
        ],
    )?;
    Ok(())
}

fn write_download(conn: &Connection, record: &DownloadRecord) -> rusqlite::Result<()> {
    conn.execute(
        "INSERT OR REPLACE INTO downloads ( \
         asset_id,series_key,title,path,bytes,state,created_at,episode_id, \
         episode_label,quality,cover,episode_index,segments_done,segments_total \
         ) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
        params![
            record.asset_id,
            record.series_key,
            record.title,
            record.path,
            record.bytes,
            record.state,
            record.created_at,
            record.episode_id,
            record.episode_label,
            record.quality,
            record.cover,
            record.episode_index,
            record.segments_done,
            record.segments_total,
        ],
    )?;
    Ok(())
}

/// Dart prints a whole double as `1.0`, not `1`; rate values round-trip
/// through `meta` and are shown to the user.
fn format_dart_double(value: f64) -> String {
    if value.is_finite() && value.fract() == 0.0 {
        format!("{value:.1}")
    } else {
        format!("{value}")
    }
}

// JSON helpers mirroring `_str`/`_int`/`_map`/`_list` in library_db.dart.

fn text_or(value: Option<&Value>) -> String {
    match value {
        None | Some(Value::Null) => String::new(),
        Some(Value::String(text)) => text.clone(),
        Some(other) => other.to_string(),
    }
}

fn int_or(value: Option<&Value>) -> i64 {
    match value {
        Some(Value::Number(number)) => number
            .as_i64()
            .or_else(|| number.as_f64().map(|value| value.trunc() as i64))
            .unwrap_or(0),
        Some(Value::String(text)) => text.parse().unwrap_or(0),
        _ => 0,
    }
}

fn map_or_empty(value: &Value) -> serde_json::Map<String, Value> {
    match value {
        Value::Object(map) => map.clone(),
        _ => serde_json::Map::new(),
    }
}

fn list(value: Option<&Value>) -> &[Value] {
    match value {
        Some(Value::Array(items)) => items,
        _ => &[],
    }
}

impl SeriesRecord {
    pub fn from_json(value: &Value) -> Self {
        let map = map_or_empty(value);
        Self {
            series_key: text_or(map.get("series_key")),
            title: text_or(map.get("title")),
            cover: text_or(map.get("cover")),
            source_id: text_or(map.get("source_id")),
            item_id: text_or(map.get("item_id")),
            episode_id: text_or(map.get("episode_id")),
            episode_index: int_or(map.get("episode_index")),
            position_sec: int_or(map.get("position_sec")),
            duration_sec: int_or(map.get("duration_sec")),
            updated_at: text_or(map.get("updated_at")),
            episode_count: int_or(map.get("episode_count")),
            finished: map.get("finished") == Some(&Value::Bool(true)),
            category: text_or(map.get("category")),
        }
    }
}

impl DownloadRecord {
    pub fn from_json(value: &Value) -> Self {
        let map = map_or_empty(value);
        Self {
            asset_id: text_or(map.get("asset_id")),
            series_key: text_or(map.get("series_key")),
            title: text_or(map.get("title")),
            path: text_or(map.get("path")),
            bytes: int_or(map.get("bytes")),
            state: text_or(map.get("state")),
            created_at: text_or(map.get("created_at")),
            episode_id: text_or(map.get("episode_id")),
            episode_label: text_or(map.get("episode_label")),
            quality: text_or(map.get("quality")),
            cover: text_or(map.get("cover")),
            episode_index: int_or(map.get("episode_index")),
            segments_done: int_or(map.get("segments_done")),
            segments_total: int_or(map.get("segments_total")),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    fn record(key: &str) -> SeriesRecord {
        SeriesRecord {
            series_key: key.to_string(),
            title: format!("title {key}"),
            cover: format!("cover {key}"),
            source_id: "hg".to_string(),
            item_id: key.to_string(),
            episode_id: "e1".to_string(),
            episode_index: 1,
            position_sec: 10,
            duration_sec: 100,
            updated_at: "2026-01-01T00:00:00.000".to_string(),
            episode_count: 12,
            finished: false,
            category: "短剧".to_string(),
        }
    }

    #[test]
    fn history_round_trips_newest_first() {
        let mut db = LibraryDb::open_in_memory().unwrap();
        db.record_progress(&record("a")).unwrap();
        db.record_progress(&record("b")).unwrap();
        let rows = db.history().unwrap();
        assert_eq!(rows.len(), 2);
        assert_eq!(rows[0].series_key, "b");
        assert_eq!(rows[1].series_key, "a");
        assert_eq!(rows[0].title, "title b");
        assert!(!rows[0].finished);
    }

    #[test]
    fn record_playback_writes_history_and_resume_point() {
        let mut db = LibraryDb::open_in_memory().unwrap();
        let mut row = record("a");
        row.position_sec = 42;
        db.record_playback(&row, 42, 100, false).unwrap();
        assert_eq!(db.history().unwrap()[0].position_sec, 42);
        assert_eq!(db.episode_resume("a", "e1").unwrap(), 42);
    }

    #[test]
    fn replaying_a_finished_episode_keeps_completed_state() {
        let mut db = LibraryDb::open_in_memory().unwrap();
        let mut finished = record("a");
        finished.position_sec = 100;
        finished.duration_sec = 100;
        finished.finished = true;
        db.record_playback(&finished, 100, 100, true).unwrap();
        assert_eq!(db.episode_positions("a").unwrap().get("e1"), Some(&100));
        assert_eq!(db.episode_resume("a", "e1").unwrap(), 0);

        // Replaying from the beginning updates position but never clears done.
        let mut replay = finished.clone();
        replay.position_sec = 3;
        replay.finished = false;
        replay.updated_at = "2026-01-02T00:00:00.000".to_string();
        db.record_playback(&replay, 3, 100, false).unwrap();
        assert_eq!(db.episode_positions("a").unwrap().get("e1"), Some(&100));
        assert_eq!(db.episode_resume("a", "e1").unwrap(), 0);
        let row = db.history().unwrap().remove(0);
        assert!(row.finished);
        let completed: i64 = db
            .conn
            .query_row(
                "SELECT completed FROM episode_positions WHERE series_key = 'a' AND episode_id = 'e1'",
                [],
                |row| row.get(0),
            )
            .unwrap();
        assert_eq!(completed, 1);
    }

    #[test]
    fn briefly_opening_an_episode_does_not_mark_it_done() {
        let mut db = LibraryDb::open_in_memory().unwrap();
        let mut row = record("a");
        row.position_sec = 3;
        row.finished = false;
        db.record_playback(&row, 3, 100, false).unwrap();
        assert_eq!(db.episode_positions("a").unwrap().get("e1"), Some(&3));
        assert_eq!(db.episode_resume("a", "e1").unwrap(), 3);
        assert!(!db.history().unwrap()[0].finished);
    }

    #[test]
    fn resume_edge_cases() {
        let mut db = LibraryDb::open_in_memory().unwrap();
        // No row yet.
        assert_eq!(db.episode_resume("a", "e1").unwrap(), 0);
        // Saved at the very end: restart.
        db.record_episode_position("a", "e1", 96, 100, false, "t1")
            .unwrap();
        assert_eq!(db.episode_resume("a", "e1").unwrap(), 0);
        // Completed: restart.
        db.record_episode_position("a", "e2", 30, 100, true, "t2")
            .unwrap();
        assert_eq!(db.episode_resume("a", "e2").unwrap(), 0);
        // Mid-episode: resume.
        db.record_episode_position("a", "e3", 30, 100, false, "t3")
            .unwrap();
        assert_eq!(db.episode_resume("a", "e3").unwrap(), 30);
    }

    #[test]
    fn episode_positions_marks_finished_episodes_with_their_duration() {
        let mut db = LibraryDb::open_in_memory().unwrap();
        db.record_episode_position("a", "e1", 30, 100, false, "t1")
            .unwrap();
        db.record_episode_position("a", "e2", 0, 0, true, "t2")
            .unwrap();
        db.record_episode_position("a", "e3", 0, 120, true, "t3")
            .unwrap();
        let positions = db.episode_positions("a").unwrap();
        assert_eq!(positions.get("e1"), Some(&30));
        assert_eq!(positions.get("e2"), Some(&6));
        assert_eq!(positions.get("e3"), Some(&120));
        assert_eq!(positions.len(), 3);
    }

    #[test]
    fn episode_progress_only_keeps_rows_with_both_numbers() {
        let mut db = LibraryDb::open_in_memory().unwrap();
        db.record_episode_position("a", "e1", 30, 100, false, "t1")
            .unwrap();
        db.record_episode_position("a", "e2", 0, 100, false, "t2")
            .unwrap();
        let progress = db.episode_progress().unwrap();
        assert_eq!(progress.len(), 1);
        assert_eq!(
            progress.get("a|e1"),
            Some(&EpisodeProgress {
                position: 30,
                duration: 100
            })
        );
    }

    #[test]
    fn positions_are_capped_at_300() {
        let mut db = LibraryDb::open_in_memory().unwrap();
        for i in 0..305 {
            db.record_episode_position(
                "s",
                &format!("e{i:03}"),
                1,
                100,
                false,
                &format!("t{i:03}"),
            )
            .unwrap();
        }
        let rows: i64 = db
            .conn
            .query_row("SELECT COUNT(*) FROM episode_positions", [], |row| {
                row.get(0)
            })
            .unwrap();
        assert_eq!(rows, 300);
        // The oldest five were pruned.
        assert_eq!(db.episode_resume("s", "e000").unwrap(), 0);
        assert_eq!(db.episode_resume("s", "e304").unwrap(), 1);
    }

    #[test]
    fn favorites_toggle_and_hide() {
        let mut db = LibraryDb::open_in_memory().unwrap();
        let row = record("a");
        assert!(!db.is_favorite("a").unwrap());
        db.toggle_favorite(&row).unwrap();
        assert!(db.is_favorite("a").unwrap());
        assert_eq!(db.favorites().unwrap().len(), 1);
        db.toggle_favorite(&row).unwrap();
        assert!(!db.is_favorite("a").unwrap());

        db.toggle_favorite(&row).unwrap();
        let keys: BTreeSet<String> = ["a".to_string()].into_iter().collect();
        db.remove_favorites(&keys).unwrap();
        assert!(!db.is_favorite("a").unwrap());
        assert!(db.hidden_favorites().unwrap().contains("a"));
        // Re-favoriting un-hides.
        db.toggle_favorite(&row).unwrap();
        assert!(!db.hidden_favorites().unwrap().contains("a"));
    }

    #[test]
    fn removing_history_hides_and_recording_unhides() {
        let mut db = LibraryDb::open_in_memory().unwrap();
        db.record_progress(&record("a")).unwrap();
        let keys: BTreeSet<String> = ["a".to_string()].into_iter().collect();
        db.remove_history(&keys).unwrap();
        assert!(db.history().unwrap().is_empty());
        assert!(db.hidden_history().unwrap().contains("a"));
        db.record_progress(&record("a")).unwrap();
        assert!(!db.hidden_history().unwrap().contains("a"));
    }

    #[test]
    fn playback_rate_is_validated() {
        let mut db = LibraryDb::open_in_memory().unwrap();
        assert_eq!(db.playback_rate().unwrap(), 1.0);
        db.set_playback_rate(1.5).unwrap();
        assert_eq!(db.meta("playback_rate").unwrap().as_deref(), Some("1.5"));
        assert_eq!(db.playback_rate().unwrap(), 1.5);
        db.set_playback_rate(5.0).unwrap();
        assert_eq!(db.playback_rate().unwrap(), 5.0);
        db.set_playback_rate(6.0).unwrap();
        assert_eq!(db.playback_rate().unwrap(), 1.0);
        db.set_playback_rate(0.1).unwrap();
        assert_eq!(db.playback_rate().unwrap(), 1.0);
        db.set_playback_rate(2.0).unwrap();
        assert_eq!(db.meta("playback_rate").unwrap().as_deref(), Some("2.0"));
    }

    #[test]
    fn series_playback_rate_overrides_only_that_series() {
        let mut db = LibraryDb::open_in_memory().unwrap();
        db.set_playback_rate(1.0).unwrap();
        assert_eq!(db.series_playback_rate("a").unwrap(), None);
        db.set_series_playback_rate("a", 3.0).unwrap();
        db.set_series_playback_rate("b", 5.0).unwrap();
        assert_eq!(db.series_playback_rate("a").unwrap(), Some(3.0));
        assert_eq!(db.series_playback_rate("b").unwrap(), Some(5.0));
        assert_eq!(db.series_playback_rate("c").unwrap(), None);
        assert_eq!(db.playback_rate().unwrap(), 1.0);
    }

    #[test]
    fn downloads_round_trip_and_remove() {
        let mut db = LibraryDb::open_in_memory().unwrap();
        let download = DownloadRecord {
            asset_id: "asset-1".to_string(),
            series_key: "a".to_string(),
            title: "t".to_string(),
            path: "C:/x.mp4".to_string(),
            bytes: 1024,
            state: "queued".to_string(),
            created_at: "2026-01-01T00:00:00.000".to_string(),
            episode_id: "e1".to_string(),
            episode_label: "第1集".to_string(),
            quality: "720p".to_string(),
            cover: "c".to_string(),
            episode_index: 1,
            segments_done: 2,
            segments_total: 10,
        };
        db.add_download(&download).unwrap();
        assert_eq!(db.downloads().unwrap(), vec![download]);
        db.remove_download("asset-1").unwrap();
        assert!(db.downloads().unwrap().is_empty());
    }

    #[test]
    fn imports_the_old_library_json_once() {
        let dir = tempfile::tempdir().unwrap();
        let db_path = dir.path().join("library.db");
        let json_path = dir.path().join("library.json");
        fs::write(
            &json_path,
            serde_json::to_string(&json!({
                "history": [{
                    "series_key": "a", "title": "t", "source_id": "hg",
                    "item_id": "a", "episode_id": "e2", "episode_index": 2,
                    "position_sec": 33, "duration_sec": 100,
                    "updated_at": "2026-01-01T00:00:00.000",
                    "episode_count": 9, "finished": true, "category": "短剧"
                }],
                "favorites": [{"series_key": "f", "title": "fav"}],
                "episode_positions": {
                    "a|e1": {"position_sec": 12, "duration_sec": 90,
                             "updated_at": "2026-01-01T00:00:00.000"}
                },
                "downloads": [{"asset_id": "d1", "bytes": 42, "state": "done"}],
                "hidden_favorites": ["f"],
                "hidden_history": ["x"],
                "playback_rate": 1.5
            }))
            .unwrap(),
        )
        .unwrap();

        let mut db = LibraryDb::open(&db_path).unwrap();
        assert!(db.migration_ok());
        let history = db.history().unwrap();
        assert_eq!(history.len(), 1);
        assert_eq!(history[0].episode_id, "e2");
        assert!(history[0].finished);
        assert_eq!(history[0].position_sec, 33);
        assert_eq!(db.episode_resume("a", "e1").unwrap(), 12);
        assert_eq!(db.favorites().unwrap()[0].series_key, "f");
        assert_eq!(db.downloads().unwrap()[0].bytes, 42);
        assert!(db.hidden_favorites().unwrap().contains("f"));
        assert!(db.hidden_history().unwrap().contains("x"));
        assert_eq!(db.playback_rate().unwrap(), 1.5);

        // A second run does not duplicate anything.
        assert!(db.migrate_json(&db_path));
        assert_eq!(db.history().unwrap().len(), 1);
        assert_eq!(db.meta("migrated").unwrap().as_deref(), Some("1"));
    }

    #[test]
    fn malformed_json_reports_a_failed_migration() {
        let dir = tempfile::tempdir().unwrap();
        let db_path = dir.path().join("library.db");
        fs::write(dir.path().join("library.json"), "{not json").unwrap();
        let db = LibraryDb::open(&db_path).unwrap();
        assert!(!db.migration_ok());
        assert_eq!(db.meta("migrated").unwrap(), None);
    }

    #[test]
    fn corrupt_database_is_backed_up_and_reopened() {
        let dir = tempfile::tempdir().unwrap();
        let db_path = dir.path().join("library.db");
        let garbage = vec![0x5a; 512];
        fs::write(&db_path, &garbage).unwrap();
        let db = LibraryDb::open_recovering(&db_path).unwrap();
        assert!(db.meta("migrated").unwrap().is_some());
        let backups: Vec<PathBuf> = fs::read_dir(dir.path())
            .unwrap()
            .flatten()
            .map(|entry| entry.path())
            .filter(|path| {
                path.file_name()
                    .and_then(|name| name.to_str())
                    .is_some_and(|name| name.starts_with("library.db.corrupt-"))
            })
            .collect();
        assert_eq!(backups.len(), 1);
        assert_eq!(fs::read(&backups[0]).unwrap(), garbage);
    }
}
