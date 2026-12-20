use chrono::{Datelike, FixedOffset, TimeZone};
use serde::{Deserialize, Serialize};
use std::collections::HashMap;

#[derive(Debug, Clone, Copy, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "snake_case")]
pub enum RecallWindow {
    Days7,
    Days30,
    Month,
}

impl RecallWindow {
    pub fn from_wire(raw: &str) -> Self {
        match raw.trim().to_lowercase().as_str() {
            "7d" | "days7" | "7" => Self::Days7,
            "30d" | "days30" | "30" => Self::Days30,
            _ => Self::Month,
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RecallSessionRow {
    pub id: i64,
    pub track_id: String,
    pub work_key: String,
    pub title: String,
    pub artist: String,
    pub artist_norm: String,
    pub genre_raw: Option<String>,
    pub active_played_ms: u64,
    pub duration_ms: u64,
    pub end_reason: String,
    pub ended_at_epoch_ms: i64,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct RecallArtistStat {
    pub artist: String,
    pub valid_plays: u32,
    pub active_ms: u64,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct RecallTrackReplayStat {
    pub work_key: String,
    pub track_id: String,
    pub title: String,
    pub artist: String,
    pub valid_plays: u32,
    pub replays: u32,
    pub active_ms: u64,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct RecallGenreStat {
    pub genre: String,
    pub valid_plays: u32,
    pub active_ms: u64,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct RecallSummary {
    pub window: RecallWindow,
    pub recording_enabled: bool,
    pub total_active_ms: u64,
    pub total_valid_plays: u32,
    pub total_replays: u32,
    pub top_artists: Vec<RecallArtistStat>,
    pub most_replayed_tracks: Vec<RecallTrackReplayStat>,
    pub known_genres: Vec<RecallGenreStat>,
    pub hourly_active_ms: Vec<u64>, // 24 buckets in local timezone (0..23)
    pub month_over_month_delta_pct: Option<f64>,
    pub previous_month_active_ms: u64,
    pub verified_since_epoch_ms: Option<i64>,
    pub has_legacy_aggregate_only_history: bool,
}

pub fn is_valid_recall_play(active_played_ms: u64, duration_ms: u64, end_reason: &str) -> bool {
    if active_played_ms == 0 || end_reason.eq_ignore_ascii_case("failed") {
        return false;
    }
    if duration_ms > 0 && duration_ms < 20_000 {
        let threshold = ((duration_ms as f64) * 0.70).ceil() as u64;
        active_played_ms >= threshold.max(1)
    } else {
        active_played_ms >= 20_000
    }
}

pub fn map_known_genre_label(raw: Option<&str>) -> Option<&'static str> {
    let v = raw?.trim().to_uppercase();
    if v.is_empty() || v == "UNKNOWN" || v == "TIDAK DIKETAHUI" {
        return None;
    }
    match v.as_str() {
        "INDIE_ID" | "INDIE" => Some("Indie"),
        "POP_ID" | "POP_GLOBAL" | "POP" => Some("Pop"),
        "ACOUSTIC_CHILL" | "JAZZ_ACOUSTIC" | "ACOUSTIC" => Some("Akustik & Chill"),
        "LOFI_CHILL" | "LOFI" => Some("Lo-Fi"),
        "ROCK_ALT" | "ROCK" => Some("Rock & Alt"),
        "RNB_HIPHOP" | "RNB" | "HIPHOP" => Some("R&B & Hip-Hop"),
        "UPBEAT_ELECTRONIC" | "ELECTRONIC" | "EDM" => Some("Elektronik"),
        _ => None,
    }
}

/// Deduplicates duplicate handoff session echoes (same workKey/trackId within 3s window and ~equal active ms).
pub fn deduplicate_handoff_sessions(mut rows: Vec<RecallSessionRow>) -> Vec<RecallSessionRow> {
    rows.sort_by_key(|r| (r.ended_at_epoch_ms, r.id));
    let mut out: Vec<RecallSessionRow> = Vec::with_capacity(rows.len());
    for row in rows {
        if row.end_reason.eq_ignore_ascii_case("failed") || row.active_played_ms == 0 {
            continue;
        }
        let key = if !row.work_key.trim().is_empty() {
            row.work_key.trim().to_lowercase()
        } else {
            row.track_id.trim().to_lowercase()
        };
        let mut merged = false;
        for prev in out.iter_mut().rev() {
            if (row.ended_at_epoch_ms - prev.ended_at_epoch_ms).abs() > 3_000 {
                break;
            }
            let prev_key = if !prev.work_key.trim().is_empty() {
                prev.work_key.trim().to_lowercase()
            } else {
                prev.track_id.trim().to_lowercase()
            };
            if prev_key == key
                && (row.active_played_ms as i64 - prev.active_played_ms as i64).abs() <= 3_000
            {
                if row.active_played_ms > prev.active_played_ms {
                    *prev = row.clone();
                }
                merged = true;
                break;
            }
        }
        if !merged {
            out.push(row);
        }
    }
    out
}

fn window_bounds_local(
    window: RecallWindow,
    now_epoch_ms: i64,
    tz_offset_secs: i32,
) -> (i64, i64, Option<(i64, i64)>) {
    let offset = FixedOffset::east_opt(tz_offset_secs)
        .unwrap_or_else(|| FixedOffset::east_opt(0).unwrap());
    let now_dt = offset
        .timestamp_millis_opt(now_epoch_ms)
        .single()
        .unwrap_or_else(|| offset.timestamp_millis_opt(0).unwrap());
    let day_ms = 86_400_000i64;
    let start_of_today = offset
        .with_ymd_and_hms(now_dt.year(), now_dt.month(), now_dt.day(), 0, 0, 0)
        .single()
        .map(|d| d.timestamp_millis())
        .unwrap_or(now_epoch_ms);

    match window {
        RecallWindow::Days7 => (start_of_today - 6 * day_ms, now_epoch_ms, None),
        RecallWindow::Days30 => (start_of_today - 29 * day_ms, now_epoch_ms, None),
        RecallWindow::Month => {
            let month_start = offset
                .with_ymd_and_hms(now_dt.year(), now_dt.month(), 1, 0, 0, 0)
                .single()
                .map(|d| d.timestamp_millis())
                .unwrap_or(start_of_today);
            let (prev_y, prev_m) = if now_dt.month() == 1 {
                (now_dt.year() - 1, 12)
            } else {
                (now_dt.year(), now_dt.month() - 1)
            };
            let prev_month_start = offset
                .with_ymd_and_hms(prev_y, prev_m, 1, 0, 0, 0)
                .single()
                .map(|d| d.timestamp_millis())
                .unwrap_or(month_start - 30 * day_ms);
            (month_start, now_epoch_ms, Some((prev_month_start, month_start)))
        }
    }
}

fn distribute_interval_by_local_hour(
    start_ms: i64,
    end_ms: i64,
    tz_offset_secs: i32,
    hourly_ms: &mut [u64; 24],
) {
    if end_ms <= start_ms {
        return;
    }
    let offset_ms = tz_offset_secs as i64 * 1000;
    let hour_ms = 3_600_000i64;
    let mut cur = start_ms;
    while cur < end_ms {
        let local_ms = cur + offset_ms;
        let hour_idx = local_ms.div_euclid(hour_ms);
        let next_hour_local = (hour_idx + 1) * hour_ms;
        let next_boundary_utc = next_hour_local - offset_ms;
        let slice_end = end_ms.min(next_boundary_utc);
        let bucket = hour_idx.rem_euclid(24) as usize;
        hourly_ms[bucket] += (slice_end - cur) as u64;
        cur = slice_end;
    }
}

/// Pure, deterministic B4 EnWave Recall aggregator.
/// - Splits intervals crossing midnight and month boundaries accurately in local timezone.
/// - Uses valid play threshold (20s active or 70% for tracks < 20s).
/// - Counts replays as 2nd+ valid sessions for the same work within window.
/// - Excludes unknown genres and hides month-over-month delta when previous month has 0 active time.
pub fn aggregate_recall(
    raw_rows: Vec<RecallSessionRow>,
    window: RecallWindow,
    now_epoch_ms: i64,
    tz_offset_secs: i32,
    recording_enabled: bool,
    oldest_legacy_history_ms: Option<i64>,
) -> RecallSummary {
    let rows = deduplicate_handoff_sessions(raw_rows);
    let verified_since_epoch_ms = rows
        .iter()
        .map(|r| (r.ended_at_epoch_ms - r.active_played_ms as i64).max(0))
        .min();

    let has_legacy_aggregate_only_history = match (oldest_legacy_history_ms, verified_since_epoch_ms) {
        (Some(legacy), Some(verified)) => legacy < verified - 60_000,
        (Some(_), None) => true,
        _ => false,
    };

    let (win_start, win_end, prev_month_bounds) =
        window_bounds_local(window, now_epoch_ms, tz_offset_secs);

    let mut total_active_ms = 0u64;
    let mut total_valid_plays = 0u32;
    let mut hourly_ms = [0u64; 24];
    let mut prev_month_active_ms = 0u64;

    let mut artist_map: HashMap<String, (String, u32, u64)> = HashMap::new();
    let mut work_map: HashMap<String, (String, String, String, u32, u64)> = HashMap::new();
    let mut genre_map: HashMap<String, (u32, u64)> = HashMap::new();

    for row in &rows {
        let sess_end = row.ended_at_epoch_ms;
        let sess_start = (sess_end - row.active_played_ms as i64).max(0);

        if let Some((pm_start, pm_end)) = prev_month_bounds {
            let cs = sess_start.max(pm_start);
            let ce = sess_end.min(pm_end);
            if ce > cs {
                prev_month_active_ms += (ce - cs) as u64;
            }
        }

        let clip_start = sess_start.max(win_start);
        let clip_end = sess_end.min(win_end);
        if clip_end <= clip_start {
            continue;
        }
        let clipped_ms = (clip_end - clip_start) as u64;
        total_active_ms += clipped_ms;
        distribute_interval_by_local_hour(clip_start, clip_end, tz_offset_secs, &mut hourly_ms);

        // Count play in window if session ended inside [win_start, win_end] and meets valid play threshold
        let valid_play = sess_end >= win_start
            && sess_end <= win_end
            && is_valid_recall_play(row.active_played_ms, row.duration_ms, &row.end_reason);
        if valid_play {
            total_valid_plays += 1;
        }

        if !row.artist_norm.trim().is_empty() {
            let entry = artist_map.entry(row.artist_norm.clone()).or_insert_with(|| {
                let disp = if !row.artist.trim().is_empty() {
                    row.artist.clone()
                } else {
                    row.artist_norm.clone()
                };
                (disp, 0, 0)
            });
            if valid_play {
                entry.1 += 1;
            }
            entry.2 += clipped_ms;
        }

        let wk = if !row.work_key.trim().is_empty() {
            row.work_key.clone()
        } else {
            row.track_id.clone()
        };
        let w_entry = work_map.entry(wk).or_insert_with(|| {
            (
                row.track_id.clone(),
                row.title.clone(),
                row.artist.clone(),
                0,
                0,
            )
        });
        if valid_play {
            w_entry.3 += 1;
        }
        w_entry.4 += clipped_ms;

        if let Some(genre_lbl) = map_known_genre_label(row.genre_raw.as_deref()) {
            let g_entry = genre_map.entry(genre_lbl.to_string()).or_insert((0, 0));
            if valid_play {
                g_entry.0 += 1;
            }
            g_entry.1 += clipped_ms;
        }
    }

    let mut top_artists: Vec<RecallArtistStat> = artist_map
        .into_values()
        .filter(|(_, plays, ms)| *plays > 0 || *ms > 0)
        .map(|(artist, valid_plays, active_ms)| RecallArtistStat {
            artist,
            valid_plays,
            active_ms,
        })
        .collect();
    top_artists.sort_by(|a, b| b.active_ms.cmp(&a.active_ms).then(b.valid_plays.cmp(&a.valid_plays)));
    top_artists.truncate(8);

    let mut total_replays = 0u32;
    let mut most_replayed_tracks: Vec<RecallTrackReplayStat> = work_map
        .into_iter()
        .filter_map(|(work_key, (track_id, title, artist, valid_plays, active_ms))| {
            let replays = valid_plays.saturating_sub(1);
            total_replays += replays;
            if replays >= 1 {
                Some(RecallTrackReplayStat {
                    work_key,
                    track_id,
                    title,
                    artist,
                    valid_plays,
                    replays,
                    active_ms,
                })
            } else {
                None
            }
        })
        .collect();
    most_replayed_tracks.sort_by(|a, b| b.replays.cmp(&a.replays).then(b.active_ms.cmp(&a.active_ms)));
    most_replayed_tracks.truncate(8);

    let mut known_genres: Vec<RecallGenreStat> = genre_map
        .into_iter()
        .map(|(genre, (valid_plays, active_ms))| RecallGenreStat {
            genre,
            valid_plays,
            active_ms,
        })
        .collect();
    known_genres.sort_by(|a, b| b.active_ms.cmp(&a.active_ms));

    let month_over_month_delta_pct = if window == RecallWindow::Month && prev_month_active_ms > 0 {
        let pct = ((total_active_ms as f64 - prev_month_active_ms as f64)
            / prev_month_active_ms as f64)
            * 100.0;
        Some((pct * 10.0).round() / 10.0)
    } else {
        None
    };

    RecallSummary {
        window,
        recording_enabled,
        total_active_ms,
        total_valid_plays,
        total_replays,
        top_artists,
        most_replayed_tracks,
        known_genres,
        hourly_active_ms: hourly_ms.to_vec(),
        month_over_month_delta_pct,
        previous_month_active_ms: prev_month_active_ms,
        verified_since_epoch_ms,
        has_legacy_aggregate_only_history,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn mk_row(
        id: i64,
        work_key: &str,
        artist: &str,
        genre: Option<&str>,
        active_ms: u64,
        dur_ms: u64,
        ended_at_ms: i64,
        end_reason: &str,
    ) -> RecallSessionRow {
        RecallSessionRow {
            id,
            track_id: format!("t-{id}"),
            work_key: work_key.to_string(),
            title: format!("Title {work_key}"),
            artist: artist.to_string(),
            artist_norm: artist.to_lowercase(),
            genre_raw: genre.map(|s| s.to_string()),
            active_played_ms: active_ms,
            duration_ms: dur_ms,
            end_reason: end_reason.to_string(),
            ended_at_epoch_ms: ended_at_ms,
        }
    }

    #[test]
    fn b4_recall_empty_midnight_month_boundary_handoff_dedup_unknown_genre_and_no_div_zero() {
        let tz = 7 * 3600; // Asia/Jakarta UTC+7
        let offset = FixedOffset::east_opt(tz).unwrap();
        let now = offset
            .with_ymd_and_hms(2026, 12, 15, 14, 0, 0)
            .unwrap()
            .timestamp_millis();

        // 1) Empty data -> zero active, zero plays, hidden month-over-month delta (no div-by-zero!)
        let empty = aggregate_recall(vec![], RecallWindow::Month, now, tz, true, None);
        assert_eq!(empty.total_active_ms, 0);
        assert_eq!(empty.total_valid_plays, 0);
        assert_eq!(empty.month_over_month_delta_pct, None);
        assert!(empty.known_genres.is_empty());

        // 2) Midnight & month boundary crossing: Nov 30 23:55 -> Dec 1 00:05 (10 min = 600_000 ms)
        //    Exact hand-calculated expectation: 300_000 ms in Nov (prev month), 300_000 ms in Dec hour 0!
        let dec1_0005 = offset
            .with_ymd_and_hms(2026, 12, 1, 0, 5, 0)
            .unwrap()
            .timestamp_millis();
        let dec10_1400 = offset
            .with_ymd_and_hms(2026, 12, 10, 14, 0, 0)
            .unwrap()
            .timestamp_millis();

        let rows = vec![
            // Midnight + month boundary session (valid play, 600_000 ms active)
            mk_row(1, "hindia::evaluasi", "Hindia", Some("INDIE_ID"), 600_000, 210_000, dec1_0005, "completed"),
            // Duplicate handoff echo 1.2s later -> MUST be deduplicated!
            mk_row(2, "hindia::evaluasi", "Hindia", Some("INDIE_ID"), 600_000, 210_000, dec1_0005 + 1_200, "completed"),
            // Second play of same work on Dec 10 (180_000 ms) -> counts as 1 replay!
            mk_row(3, "hindia::evaluasi", "Hindia", Some("INDIE_ID"), 180_000, 210_000, dec10_1400, "completed"),
            // Short 15s interlude played 11s (73.3% >= 70%) -> VALID play, unknown genre excluded!
            mk_row(4, "interlude::short", "Unknown Artist", Some("UNKNOWN"), 11_000, 15_000, dec10_1400 + 60_000, "completed"),
            // Short skip (12s of 200s song) -> contributes 12s active time, NOT a valid play!
            mk_row(5, "skip::quick", "Tulus", None, 12_000, 200_000, dec10_1400 + 120_000, "skipped"),
            // Technical failure -> excluded completely!
            mk_row(6, "fail::err", "Failed", Some("POP_ID"), 45_000, 200_000, dec10_1400 + 180_000, "failed"),
        ];

        let summary = aggregate_recall(rows, RecallWindow::Month, now, tz, true, None);
        // December active time = 300_000 (Dec 1 00:00..00:05) + 180_000 + 11_000 + 12_000 = 503_000 ms
        assert_eq!(summary.total_active_ms, 503_000);
        // Previous month (Nov) active time = 300_000 ms (Nov 30 23:55..24:00)
        assert_eq!(summary.previous_month_active_ms, 300_000);
        // Month-over-month delta = ((503_000 - 300_000) / 300_000) * 100 = +67.7%
        assert_eq!(summary.month_over_month_delta_pct, Some(67.7));
        // Valid plays in Dec: row 1 (deduped with row 2), row 3, row 4 => 3 valid plays; replays = 1
        assert_eq!(summary.total_valid_plays, 3);
        assert_eq!(summary.total_replays, 1);
        assert_eq!(summary.most_replayed_tracks.len(), 1);
        assert_eq!(summary.most_replayed_tracks[0].work_key, "hindia::evaluasi");
        assert_eq!(summary.most_replayed_tracks[0].replays, 1);
        // Hour 0 gets exactly 300_000 ms from midnight crossing
        assert_eq!(summary.hourly_active_ms[0], 300_000);
        // Known genres ONLY has "Indie" — UNKNOWN and None excluded!
        assert_eq!(summary.known_genres.len(), 1);
        assert_eq!(summary.known_genres[0].genre, "Indie");
    }
}
