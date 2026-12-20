use crate::models::{
    RecommendationMode, RecordingKind, TasteProfile, TrackGenre, TrackItem, TrackRegion,
    TrackSource,
};
use crate::online_search::{
    classify_recording_kind, clean_title_for_lyrics, compute_recording_key, compute_work_key,
    extract_primary_artist, has_phrase, has_token, normalize_text, split_artist_credits,
    OnlineSearchService,
};
use futures_util::future::join_all;
use serde::{Deserialize, Serialize};
use std::collections::{HashMap, HashSet};
use std::sync::Arc;
use std::time::{Duration, Instant};
use tokio::sync::RwLock;

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CatalogDetail {
    pub slug: String,
    pub title: String,
    pub subtitle: String,
    pub cover_url: Option<String>,
    pub tracks: Vec<TrackItem>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum TrackVibe {
    IndieId,
    PopId,
    DjRemix,
    LongMix,
    JazzAcoustic,
    LofiChill,
    RockAlt,
    RnbHipHop,
    PopGlobal,
    Electronic,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum CandidateOrigin {
    RelatedArtist,
    LocalLibrary,
    SessionContext,
    Exploration,
    Fallback,
}

#[derive(Debug, Clone)]
pub struct RecommendationCandidate {
    pub track: TrackItem,
    pub source_pool: CandidateOrigin,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RankedRecommendation {
    pub track: TrackItem,
    pub score: f64,
    pub reason: String,
    pub is_new_artist: bool,
    pub source_pool: CandidateOrigin,
}
#[derive(Debug, Clone)]
pub struct RecommendationSeed {
    pub track_id: String,
    pub title: String,
    pub artist: String,
    pub category: Option<String>,
    pub duration_ms: Option<u64>,
}

#[derive(Clone)]
pub struct CatalogAndRecsService {
    cache: Arc<RwLock<HashMap<String, (Instant, CatalogDetail)>>>,
}

impl Default for CatalogAndRecsService {
    fn default() -> Self {
        Self::new()
    }
}

impl CatalogAndRecsService {
    pub fn new() -> Self {
        Self {
            cache: Arc::new(RwLock::new(HashMap::new())),
        }
    }

    pub async fn clear_cache(&self) {
        self.cache.write().await.clear();
    }

    pub async fn get_catalog(
        &self,
        slug: &str,
        search: &OnlineSearchService,
        youtube_api_key: Option<&str>,
    ) -> CatalogDetail {
        self.get_catalog_with_quality(slug, search, youtube_api_key, "max")
            .await
    }

    pub async fn get_catalog_with_quality(
        &self,
        slug: &str,
        search: &OnlineSearchService,
        youtube_api_key: Option<&str>,
        preferred_quality: &str,
    ) -> CatalogDetail {
        let quality = crate::models::normalize_audio_quality(preferred_quality);
        let slug_key = slug.trim().to_lowercase();
        let cache_key = format!("{slug_key}:{quality}");
        {
            let guard = self.cache.read().await;
            if let Some((ts, cached)) = guard.get(&cache_key) {
                if ts.elapsed() < Duration::from_secs(900) && !cached.tracks.is_empty() {
                    return cached.clone();
                }
            }
        }

        let built = self.build_catalog(&slug_key, search, youtube_api_key, quality).await;
        if !built.tracks.is_empty() {
            let mut guard = self.cache.write().await;
            guard.insert(cache_key, (Instant::now(), built.clone()));
        }
        built
    }

    async fn resolve_chart_seeds_to_tracks(
        &self,
        seeds: Vec<(String, String, Option<String>)>,
        search: &OnlineSearchService,
        youtube_api_key: Option<&str>,
        max_tracks: usize,
    ) -> Vec<TrackItem> {
        let futs = seeds.into_iter().take(12).map(|(title, artist, chart_art)| async move {
            let clean_q = format!("{title} {artist}");
            let norm_t = normalize_text(&title);
            let norm_a = normalize_text(&artist);
            let artist_first = norm_a.split_whitespace().next().unwrap_or("");
            // 1. Prefer direct full-length audio via Audius ONLY when BOTH title & artist match cleanly
            if let Ok(audius_hits) = search.search_audius(&clean_q).await {
                if let Some(mut matched) = audius_hits.into_iter().find(|c| {
                    let ct = normalize_text(&c.title);
                    let ca = normalize_text(&c.artist);
                    let is_noise = is_remix_or_cover_noise(&c.title, &c.artist)
                        && !is_remix_or_cover_noise(&title, &artist);
                    let title_ok = !norm_t.is_empty() && (ct.contains(&norm_t) || norm_t.contains(&ct));
                    let artist_ok = artist_first.len() >= 3
                        && (ca.contains(artist_first) || ct.contains(artist_first));
                    !is_noise && title_ok && artist_ok
                }) {
                    if matched.artwork_url.is_none() {
                        matched.artwork_url = chart_art;
                    }
                    return Some(matched);
                }
            }
            // 2. Fallback to official YouTube track when API key is configured
            if let Some(yt_key) = youtube_api_key.filter(|k| !k.trim().is_empty()) {
                if let Ok(yt_hits) = search.search_youtube(&clean_q, yt_key).await {
                    if let Some(mut first) = yt_hits.into_iter().find(|t| {
                        let ct = normalize_text(&t.title);
                        let ca = normalize_text(&t.artist);
                        let is_noise = is_remix_or_cover_noise(&t.title, &t.artist)
                            && !is_remix_or_cover_noise(&title, &artist);
                        let title_ok = !norm_t.is_empty() && ct.contains(&norm_t);
                        let artist_ok = artist_first.len() < 3
                            || ca.contains(artist_first)
                            || ct.contains(artist_first);
                        !is_noise
                            && title_ok
                            && artist_ok
                            && !t.stream_url.starts_with("playlist:")
                            && t.duration_ms.unwrap_or(200_000) < 600_000
                    }) {
                        if let Some(art) = chart_art {
                            first.artwork_url = Some(art);
                        }
                        return Some(first);
                    }
                }
            }
            None
        });

        let resolved: Vec<TrackItem> = join_all(futs).await.into_iter().flatten().collect();
        dedup_by_normalized_title(resolved)
            .into_iter()
            .take(max_tracks)
            .collect()
    }

    async fn build_catalog(
        &self,
        slug: &str,
        search: &OnlineSearchService,
        youtube_api_key: Option<&str>,
        quality: &str,
    ) -> CatalogDetail {
        let prefer_flac = quality == "max";
        match slug {
            "viral-id" => {
                // Prioritize genuine native background-playable full audio streams first!
                let id_audio_queries = [
                    "fourtwnty mangu",
                    "fourtwnty zona nyaman",
                    "fourtwnty aku tenang",
                    "hindia evaluasi",
                    "nadhif basalamah penjaga hati",
                    "fiersa besari runtuh",
                    "bernadya",
                    "juicy luicy",
                    "tulus",
                    "payung teduh akad",
                ];
                let (itunes_seeds, audius_id_groups, yt_chart) = tokio::join!(
                    search.fetch_itunes_chart_seeds("id", 12),
                    join_all(id_audio_queries.iter().map(|q| async move {
                        let q_norm = normalize_text(q);
                        let q_first = q_norm.split_whitespace().next().unwrap_or("");
                        search
                            .search_audius(q)
                            .await
                            .unwrap_or_default()
                            .into_iter()
                            .filter(|t| {
                                let hay = format!("{} {}", normalize_text(&t.title), normalize_text(&t.artist));
                                !is_remix_or_cover_noise(&t.title, &t.artist)
                                    && t.duration_ms.unwrap_or(200_000) < 540_000
                                    && (q_first.len() < 3 || hay.contains(q_first))
                            })
                            .take(2)
                            .collect::<Vec<_>>()
                    })),
                    async {
                        match youtube_api_key {
                            Some(k) if !k.trim().is_empty() => {
                                search.fetch_youtube_music_chart("ID", k, 10).await
                            }
                            _ => Vec::new(),
                        }
                    }
                );

                let chart_resolved = self
                    .resolve_chart_seeds_to_tracks(itunes_seeds, search, youtube_api_key, 10)
                    .await;

                let mut native_audio = Vec::new();
                let mut yt_fallback = Vec::new();
                for t in chart_resolved {
                    if t.source == TrackSource::Youtube {
                        yt_fallback.push(t);
                    } else {
                        native_audio.push(t);
                    }
                }
                for grp in audius_id_groups {
                    native_audio.extend(grp);
                }
                yt_fallback.extend(yt_chart);

                // Always place native background-capable full audio tracks FIRST!
                native_audio.extend(yt_fallback);
                let final_tracks = dedup_by_normalized_title(native_audio)
                    .into_iter()
                    .take(24)
                    .collect();
                CatalogDetail {
                    slug: "viral-id".to_string(),
                    title: "Viral Indonesia".to_string(),
                    subtitle: "Lagu populer & viral di Indonesia saat ini".to_string(),
                    cover_url: Some("/covers/spotify-2026.jpg".to_string()),
                    tracks: final_tracks,
                }
            }
            "viral-global" => {
                let (itunes_seeds, audius_trending, yt_chart) = tokio::join!(
                    search.fetch_itunes_chart_seeds("us", 12),
                    async { search.search_audius_trending(None, 16).await.unwrap_or_default() },
                    async {
                        match youtube_api_key {
                            Some(k) if !k.trim().is_empty() => {
                                search.fetch_youtube_music_chart("US", k, 10).await
                            }
                            _ => Vec::new(),
                        }
                    }
                );
                let chart_resolved = self
                    .resolve_chart_seeds_to_tracks(itunes_seeds, search, youtube_api_key, 10)
                    .await;
                let mut native_audio = Vec::new();
                let mut yt_fallback = Vec::new();
                for t in chart_resolved {
                    if t.source == TrackSource::Youtube {
                        yt_fallback.push(t);
                    } else {
                        native_audio.push(t);
                    }
                }
                native_audio.extend(audius_trending);
                yt_fallback.extend(yt_chart);
                native_audio.extend(yt_fallback);
                let final_tracks = dedup_by_normalized_title(native_audio)
                    .into_iter()
                    .take(24)
                    .collect();
                CatalogDetail {
                    slug: "viral-global".to_string(),
                    title: "Viral Global".to_string(),
                    subtitle: "Tangga lagu internasional yang paling banyak diputar".to_string(),
                    cover_url: Some("/covers/flac-jazz.jpg".to_string()),
                    tracks: final_tracks,
                }
            }
            "viral-social" => {
                let (audius_electronic, audius_pop, audius_viral, yt_id_chart) = tokio::join!(
                    async { search.search_audius("viral tiktok").await.unwrap_or_default() },
                    async { search.search_audius_trending(Some("Pop"), 12).await.unwrap_or_default() },
                    async { search.search_audius_trending(Some("Electronic"), 10).await.unwrap_or_default() },
                    async {
                        match youtube_api_key {
                            Some(k) if !k.trim().is_empty() => {
                                search.fetch_youtube_music_chart("ID", k, 8).await
                            }
                            _ => Vec::new(),
                        }
                    }
                );
                let mut tracks = Vec::new();
                tracks.extend(audius_pop.into_iter().take(10));
                tracks.extend(audius_electronic.into_iter().take(8));
                tracks.extend(audius_viral.into_iter().take(8));
                tracks.extend(yt_id_chart.into_iter().take(6));
                let final_tracks = dedup_by_normalized_title(tracks).into_iter().take(24).collect();
                CatalogDetail {
                    slug: "viral-social".to_string(),
                    title: "Trending TikTok & YouTube".to_string(),
                    subtitle: "Lagu yang sedang ramai di TikTok, YouTube & media sosial".to_string(),
                    cover_url: Some("/covers/dj-tiktok.jpg".to_string()),
                    tracks: final_tracks,
                }
            }
            "indie-id" => {
                let queries = [
                    "fourtwnty",
                    "hindia",
                    "fiersa besari",
                    "payung teduh",
                    "nadhif basalamah",
                    "pamungkas",
                    "tulus",
                    "sal priadi",
                ];
                let futs = queries.iter().map(|q| async move {
                    let mut list = search.search_audius(q).await.unwrap_or_default();
                    if list.is_empty() {
                        if let Some(k) = youtube_api_key.filter(|k| !k.trim().is_empty()) {
                            list = search.search_youtube(q, k).await.unwrap_or_default();
                        }
                    }
                    list.into_iter()
                        .filter(|t| {
                            !t.stream_url.starts_with("playlist:")
                                && !is_remix_or_cover_noise(&t.title, &t.artist)
                                && t.duration_ms.unwrap_or(240_000) < 540_000
                        })
                        .take(3)
                        .collect::<Vec<_>>()
                });
                let merged: Vec<TrackItem> = join_all(futs).await.into_iter().flatten().collect();
                let final_tracks = dedup_by_normalized_title(merged).into_iter().take(24).collect();
                CatalogDetail {
                    slug: "indie-id".to_string(),
                    title: "Indie Indonesia".to_string(),
                    subtitle: "Fourtwnty, Hindia, Fiersa Besari, Tulus & lainnya".to_string(),
                    cover_url: Some("/covers/indie-id.jpg".to_string()),
                    tracks: final_tracks,
                }
            }
            _ => {
                let (archive, audius_chill) = tokio::join!(
                    async {
                        if quality == "standard" {
                            Vec::new()
                        } else {
                            search.search_archive_flac("acoustic jazz").await.unwrap_or_default()
                        }
                    },
                    async { search.search_audius("lofi acoustic chill").await.unwrap_or_default() }
                );
                let mut merged = Vec::new();
                if prefer_flac {
                    merged.extend(archive);
                    merged.extend(audius_chill);
                } else {
                    merged.extend(audius_chill);
                    merged.extend(archive);
                }
                let final_tracks = dedup_by_normalized_title(merged).into_iter().take(20).collect();
                CatalogDetail {
                    slug: "acoustic-chill".to_string(),
                    title: "Acoustic & Chill".to_string(),
                    subtitle: "Akustik, jazz lembut & instrumental santai".to_string(),
                    cover_url: Some("/covers/flac-jazz.jpg".to_string()),
                    tracks: final_tracks,
                }
            }
        }
    }

    pub async fn recommend_next_tracks_with_profile(
        &self,
        seed: &RecommendationSeed,
        excluded_ids: &HashSet<String>,
        excluded_norm_titles: &HashSet<String>,
        excluded_work_keys: &HashSet<String>,
        local_library: Vec<TrackItem>,
        taste_profile: &TasteProfile,
        mode: RecommendationMode,
        search: &OnlineSearchService,
        youtube_api_key: Option<&str>,
        limit: usize,
        hour_of_day: u32,
    ) -> Vec<RankedRecommendation> {
        let vibe = classify_track_vibe(
            &seed.title,
            &seed.artist,
            seed.category.as_deref(),
            seed.duration_ms,
        );
        let queries = build_continuity_queries(seed, vibe);
        let exploration_q = exploration_query_for(vibe, seed);

        let futs = queries.into_iter().take(3).map(|q| async move {
            let q_norm = normalize_text(&q);
            let q_tokens: Vec<String> = q_norm
                .split_whitespace()
                .filter(|w| w.len() >= 3)
                .map(|w| w.to_string())
                .collect();

            let matches_query = |t: &TrackItem| -> bool {
                if q_tokens.is_empty() {
                    return true;
                }
                let hay = format!("{} {}", normalize_text(&t.title), normalize_text(&t.artist));
                let hay_words: Vec<&str> = hay.split_whitespace().collect();
                hay.contains(&q_norm)
                    || q_tokens.iter().all(|tok| hay_words.iter().any(|w| w == tok))
            };

            let mut results: Vec<TrackItem> = search
                .search_audius(&q)
                .await
                .unwrap_or_default()
                .into_iter()
                .filter(|t| matches_query(t))
                .collect();

            if matches!(vibe, TrackVibe::JazzAcoustic | TrackVibe::LofiChill) && results.len() < 4 {
                let flac = search.search_archive_flac(&q).await.unwrap_or_default();
                results.extend(flac);
            }
            if results.len() < 3 {
                if let Some(k) = youtube_api_key.filter(|k| !k.trim().is_empty()) {
                    let yt: Vec<TrackItem> = search
                        .search_youtube(&q, k)
                        .await
                        .unwrap_or_default()
                        .into_iter()
                        .filter(|t| matches_query(t))
                        .collect();
                    results.extend(yt);
                }
            }
            results
        });

        let (related_groups, explore_hits, session_hits) = tokio::join!(
            join_all(futs),
            async {
                if !exploration_q.is_empty() {
                    search.search_audius(&exploration_q).await.unwrap_or_default()
                } else {
                    Vec::new()
                }
            },
            async {
                if let Some(recent_artist) = taste_profile
                    .recent_session_artists
                    .iter()
                    .find(|a| *a != &extract_primary_artist(&seed.artist))
                {
                    search.search_audius(recent_artist).await.unwrap_or_default()
                } else {
                    Vec::new()
                }
            }
        );

        let mut pool: Vec<RecommendationCandidate> = Vec::new();
        for t in related_groups.into_iter().flatten() {
            pool.push(RecommendationCandidate {
                track: t,
                source_pool: CandidateOrigin::RelatedArtist,
            });
        }
        for t in local_library {
            pool.push(RecommendationCandidate {
                track: t,
                source_pool: CandidateOrigin::LocalLibrary,
            });
        }
        for t in session_hits {
            pool.push(RecommendationCandidate {
                track: t,
                source_pool: CandidateOrigin::SessionContext,
            });
        }
        for t in explore_hits {
            pool.push(RecommendationCandidate {
                track: t,
                source_pool: CandidateOrigin::Exploration,
            });
        }

        let mut ranked = rank_recommendations_detailed(
            seed,
            vibe,
            pool,
            excluded_ids,
            excluded_norm_titles,
            excluded_work_keys,
            limit,
            taste_profile,
            mode,
            hour_of_day,
        );

        // Fallback path uses the EXACT SAME filtering & ranking checks!
        if ranked.len() < limit.min(3) {
            let fallback_slug = if is_indonesian_track(&seed.title, &seed.artist) {
                "viral-id"
            } else {
                "viral-global"
            };
            let cat = self.get_catalog(fallback_slug, search, youtube_api_key).await;
            let mut combined_excl = excluded_ids.clone();
            let mut combined_works = excluded_work_keys.clone();
            for r in &ranked {
                combined_excl.insert(r.track.id.clone());
                combined_works.insert(compute_work_key(&r.track.title, &r.track.artist));
            }
            let fb_pool: Vec<RecommendationCandidate> = cat
                .tracks
                .into_iter()
                .map(|t| RecommendationCandidate {
                    track: t,
                    source_pool: CandidateOrigin::Fallback,
                })
                .collect();
            let extra = rank_recommendations_detailed(
                seed,
                vibe,
                fb_pool,
                &combined_excl,
                excluded_norm_titles,
                &combined_works,
                limit.saturating_sub(ranked.len()),
                taste_profile,
                mode,
                hour_of_day,
            );
            ranked.extend(extra);
        }
        ranked
    }

    pub async fn recommend_next_tracks(
        &self,
        seed: &RecommendationSeed,
        excluded_ids: &HashSet<String>,
        excluded_norm_titles: &HashSet<String>,
        search: &OnlineSearchService,
        youtube_api_key: Option<&str>,
        limit: usize,
    ) -> Vec<TrackItem> {
        self.recommend_next_tracks_with_profile(
            seed,
            excluded_ids,
            excluded_norm_titles,
            &HashSet::new(),
            Vec::new(),
            &TasteProfile::default(),
            RecommendationMode::Balanced,
            search,
            youtube_api_key,
            limit,
            12,
        )
        .await
        .into_iter()
        .map(|r| r.track)
        .collect()
    }
}

pub fn is_remix_or_cover_noise(title: &str, artist: &str) -> bool {
    let kind = classify_recording_kind(title, artist, None, false, false, None);
    matches!(kind, RecordingKind::Remix | RecordingKind::LongMix)
}

const ID_ARTISTS: &[&str] = &[
    "fourtwnty", "hindia", "fiersa besari", "nadhif basalamah", "tulus",
    "bernadya", "sal priadi", "pamungkas", "juicy luicy", "payung teduh",
    "sheila on 7", "dewa 19", "mahalini", "lyodra", "tiara andini",
    "rizky febian", "febi putri", "feby putri", "feast", "reality club",
    "efek rumah kaca", "barasuara", "danilla", "ardhito pramono", "kunto aji", "nadin amizah",
    "raisya", "raisa", "isyana", "noah", "peterpan", "yovie", "kahitna", "float",
    "budi doremi", "virgoun", "last child", "for revenge", "denny caknan",
    "guyon waton", "ndarboy", "happy asmara",
];

const ID_WORDS: &[&str] = &[
    "hati", "cinta", "rindu", "senja", "hujan", "malam", "tentang", "aku", "kamu", "kita",
    "untuk", "bersama", "pulang", "hilang", "luka", "bahagia", "selamanya", "doa", "bukan",
    "mangu", "runtuh", "nyaman", "evaluasi", "lantas", "sial", "komang", "jiwa", "lagu",
    "indonesia", "rehat", "sementara",
];

const INDIE_ID_ARTISTS: &[&str] = &[
    "fourtwnty", "hindia", "fiersa besari", "payung teduh", "nadhif basalamah",
    "sal priadi", "pamungkas", "kunto aji", "nadin amizah", "danilla", "feast", "float",
    "efek rumah kaca", "reality club", "barasuara", "febi putri", "feby putri",
    "bernadya", "juicy luicy", "tulus",
];

const INDIE_ID_TITLES: &[&str] = &[
    "mangu", "runtuh", "zona nyaman", "evaluasi", "secukupnya", "rehat", "sementara", "bertaut",
];

const ELECTRONIC_ARTISTS: &[&str] = &[
    "martin garrix", "calvin harris", "alan walker", "avicii", "marshmello",
    "kygo", "skrillex", "tiesto", "david guetta", "zedd", "alesso", "illenium",
];

const RNB_HIPHOP_ARTISTS: &[&str] = &[
    "drake", "the weeknd", "weeknd", "sza", "kendrick lamar", "travis scott",
    "frank ocean", "j cole", "post malone", "kanye west", "tyler the creator",
];

pub fn detect_region(title: &str, artist: &str) -> TrackRegion {
    let artist_credits = split_artist_credits(artist);
    if artist_credits
        .iter()
        .any(|c| ID_ARTISTS.contains(&c.as_str()))
    {
        return TrackRegion::Indonesia;
    }
    let title_norm = normalize_text(title);
    let title_words: Vec<&str> = title_norm.split_whitespace().collect();
    if title_words.iter().any(|w| ID_WORDS.contains(w)) {
        return TrackRegion::Indonesia;
    }
    let artist_norm = normalize_text(artist);
    if ID_ARTISTS
        .iter()
        .any(|a| a.contains(' ') && has_phrase(&artist_norm, a))
    {
        return TrackRegion::Indonesia;
    }
    if !artist_credits.is_empty() || !title_words.is_empty() {
        return TrackRegion::Global;
    }
    TrackRegion::Unknown
}

pub fn is_indonesian_track(title: &str, artist: &str) -> bool {
    detect_region(title, artist) == TrackRegion::Indonesia
}

pub fn detect_genre(title: &str, artist: &str) -> TrackGenre {
    let title_norm = normalize_text(title);
    let artist_norm = normalize_text(artist);
    let combined = format!("{title_norm} {artist_norm}");
    let words: Vec<&str> = combined.split_whitespace().collect();
    let artist_credits = split_artist_credits(artist);

    if has_token(&words, &["lofi", "chillhop", "study"])
        || has_phrase(&combined, "lo fi")
        || has_phrase(&combined, "chill beats")
    {
        return TrackGenre::LofiChill;
    }
    if has_token(&words, &["jazz", "acoustic", "akustik", "bossa", "piano"]) {
        return TrackGenre::JazzAcoustic;
    }
    if has_token(&words, &["rock", "metal", "punk", "grunge"])
        || artist_credits
            .iter()
            .any(|c| matches!(c.as_str(), "for revenge" | "arctic monkeys" | "radiohead"))
    {
        return TrackGenre::RockAlt;
    }
    if artist_credits
        .iter()
        .any(|c| INDIE_ID_ARTISTS.contains(&c.as_str()))
        || INDIE_ID_TITLES
            .iter()
            .any(|m| title_norm == *m || has_phrase(&title_norm, m))
        || has_token(&words, &["indie"])
    {
        return TrackGenre::Indie;
    }
    // Whole-token matching only: never match "rap" inside "Photograph"
    if has_token(&words, &["rap", "hiphop", "rnb", "trap"])
        || has_phrase(&combined, "hip hop")
        || artist_credits
            .iter()
            .any(|c| RNB_HIPHOP_ARTISTS.contains(&c.as_str()))
    {
        return TrackGenre::RnbHipHop;
    }
    if has_token(&words, &["edm", "house", "techno", "synth", "synthwave", "electronic"])
        || artist_credits
            .iter()
            .any(|c| ELECTRONIC_ARTISTS.contains(&c.as_str()))
    {
        return TrackGenre::Electronic;
    }
    if detect_region(title, artist) == TrackRegion::Indonesia || has_token(&words, &["pop"]) {
        return TrackGenre::Pop;
    }
    TrackGenre::Unknown
}

pub fn vibe_code(v: TrackVibe) -> &'static str {
    match v {
        TrackVibe::IndieId => "INDIE_ID",
        TrackVibe::PopId => "POP_ID",
        TrackVibe::DjRemix => "DJ_REMIX",
        TrackVibe::LongMix => "LONG_MIX",
        TrackVibe::JazzAcoustic => "JAZZ_ACOUSTIC",
        TrackVibe::LofiChill => "LOFI_CHILL",
        TrackVibe::RockAlt => "ROCK_ALT",
        TrackVibe::RnbHipHop => "RNB_HIPHOP",
        TrackVibe::PopGlobal => "POP_GLOBAL",
        TrackVibe::Electronic => "ELECTRONIC",
    }
}

pub fn classify_track_vibe(
    title: &str,
    artist: &str,
    category: Option<&str>,
    duration_ms: Option<u64>,
) -> TrackVibe {
    let kind = classify_recording_kind(title, artist, duration_ms, false, false, category);
    if matches!(kind, RecordingKind::LongMix | RecordingKind::Playlist) {
        return TrackVibe::LongMix;
    }
    if kind == RecordingKind::Remix {
        return TrackVibe::DjRemix;
    }
    let region = detect_region(title, artist);
    match detect_genre(title, artist) {
        TrackGenre::LofiChill => TrackVibe::LofiChill,
        TrackGenre::JazzAcoustic => TrackVibe::JazzAcoustic,
        TrackGenre::RockAlt => TrackVibe::RockAlt,
        TrackGenre::Indie => {
            if region == TrackRegion::Indonesia {
                TrackVibe::IndieId
            } else {
                TrackVibe::PopGlobal
            }
        }
        TrackGenre::RnbHipHop => TrackVibe::RnbHipHop,
        TrackGenre::Electronic => TrackVibe::Electronic,
        TrackGenre::Pop | TrackGenre::Unknown => {
            if region == TrackRegion::Indonesia {
                TrackVibe::PopId
            } else {
                TrackVibe::PopGlobal
            }
        }
    }
}

fn build_continuity_queries(seed: &RecommendationSeed, vibe: TrackVibe) -> Vec<String> {
    let (_, clean_artist) = clean_title_for_lyrics(&seed.title, &seed.artist);
    let artist_norm = normalize_text(&clean_artist);
    let mut queries = Vec::new();

    if !clean_artist.is_empty() && artist_norm != "artis" && artist_norm != "unknown" {
        queries.push(clean_artist.clone());
    }

    let peers: &[&str] = match vibe {
        TrackVibe::IndieId => &[
            "fourtwnty",
            "hindia",
            "fiersa besari",
            "payung teduh",
            "nadhif basalamah",
            "sal priadi",
            "pamungkas",
            "tulus",
            "juicy luicy",
            "bernadya",
        ],
        TrackVibe::PopId => &[
            "tulus",
            "bernadya",
            "mahalini",
            "juicy luicy",
            "rizky febian",
            "sheila on 7",
            "raisa",
            "lyodra",
        ],
        TrackVibe::DjRemix => &[
            "dj tiktok viral remix",
            "dj full bass remix",
            "breakbeat remix indonesia",
        ],
        TrackVibe::LongMix => &[
            "nonstop mix playlist 1 jam",
            "compilation mix terbaru",
        ],
        TrackVibe::JazzAcoustic => &[
            "acoustic jazz chill",
            "bossa nova guitar",
            "indie acoustic",
        ],
        TrackVibe::LofiChill => &[
            "lofi hip hop chill",
            "chillhop instrumental",
            "ambient study beats",
        ],
        TrackVibe::RockAlt => &[
            "alternative rock indie",
            "pop punk rock",
            "indie rock band",
        ],
        TrackVibe::RnbHipHop => &[
            "rnb chill soul",
            "modern rnb hip hop",
            "melodic rap rnb",
        ],
        TrackVibe::Electronic => &[
            "melodic house electronic",
            "chill electronic synthwave",
            "indie electronic",
        ],
        TrackVibe::PopGlobal => &[
            "indie pop hits",
            "chill pop vocal",
            "acoustic pop",
        ],
    };

    // Pick deterministic-yet-varied peer queries excluding the exact same artist
    let seed_hash = seed.title.bytes().fold(0usize, |acc, b| acc.wrapping_add(b as usize));
    let mut added = 0usize;
    for i in 0..peers.len() {
        let p = peers[(seed_hash + i) % peers.len()];
        if !artist_norm.contains(p) && !p.contains(&artist_norm) {
            queries.push(p.to_string());
            added += 1;
            if added >= 3 {
                break;
            }
        }
    }

    queries
}

pub fn group_alternate_sources(tracks: Vec<TrackItem>) -> Vec<TrackItem> {
    let mut order: Vec<String> = Vec::new();
    let mut buckets: HashMap<String, Vec<TrackItem>> = HashMap::new();
    for t in tracks {
        let mut key = compute_recording_key(&t);
        if key.is_empty() {
            key = t.id.clone();
        }
        if !buckets.contains_key(&key) {
            order.push(key.clone());
        }
        buckets.entry(key).or_default().push(t);
    }

    let mut out = Vec::with_capacity(order.len());
    for key in order {
        if let Some(mut group) = buckets.remove(&key) {
            if group.len() == 1 {
                out.push(group.remove(0));
            } else {
                group.sort_by(|a, b| {
                    let a_full = a.source != TrackSource::ItunesPreview;
                    let b_full = b.source != TrackSource::ItunesPreview;
                    let a_off = a.source == TrackSource::Offline;
                    let b_off = b.source == TrackSource::Offline;
                    let a_flac = a.source == TrackSource::ArchiveFlac;
                    let b_flac = b.source == TrackSource::ArchiveFlac;
                    b_full
                        .cmp(&a_full)
                        .then_with(|| b_off.cmp(&a_off))
                        .then_with(|| b_flac.cmp(&a_flac))
                        .then_with(|| {
                            b.credibility_score
                                .unwrap_or(50)
                                .cmp(&a.credibility_score.unwrap_or(50))
                        })
                });
                let mut best = group.remove(0);
                for alt in group {
                    if alt.id != best.id && !best.alternate_source_ids.contains(&alt.id) {
                        best.alternate_source_ids.push(alt.id);
                    }
                }
                out.push(best);
            }
        }
    }
    out
}

fn exploration_query_for(vibe: TrackVibe, seed: &RecommendationSeed) -> String {
    let options: &[&str] = match vibe {
        TrackVibe::IndieId => &["kunto aji", "float", "danilla", "reality club", "barasuara"],
        TrackVibe::PopId => &["ardhito pramono", "raisa", "isyana", "kahitna", "sal priadi"],
        TrackVibe::DjRemix => &["house remix", "electronic remix", "indonesian remix"],
        TrackVibe::LongMix => &["chill mixtape", "nonstop lounge mix"],
        TrackVibe::JazzAcoustic => &["bossa nova acoustic", "indie folk acoustic", "neo soul jazz"],
        TrackVibe::LofiChill => &["chillhop beats", "ambient instrumental", "jazzhop lofi"],
        TrackVibe::RockAlt => &["dream pop rock", "shoegaze indie", "modern alt rock"],
        TrackVibe::RnbHipHop => &["neo soul rnb", "alternative rnb", "chill hip hop"],
        TrackVibe::Electronic => &["melodic downtempo", "synthpop indie", "deep house melodic"],
        TrackVibe::PopGlobal => &["indie pop bedroom", "alt pop vocal", "singer songwriter pop"],
    };
    let hash = seed
        .title
        .bytes()
        .fold(0usize, |acc, b| acc.wrapping_add(b as usize));
    options[hash % options.len()].to_string()
}

fn is_adjacent_vibe(a: TrackVibe, b: TrackVibe) -> bool {
    matches!(
        (a, b),
        (TrackVibe::IndieId, TrackVibe::PopId)
            | (TrackVibe::PopId, TrackVibe::IndieId)
            | (TrackVibe::IndieId, TrackVibe::JazzAcoustic)
            | (TrackVibe::JazzAcoustic, TrackVibe::IndieId)
            | (TrackVibe::JazzAcoustic, TrackVibe::LofiChill)
            | (TrackVibe::LofiChill, TrackVibe::JazzAcoustic)
            | (TrackVibe::PopGlobal, TrackVibe::RnbHipHop)
            | (TrackVibe::RnbHipHop, TrackVibe::PopGlobal)
            | (TrackVibe::PopGlobal, TrackVibe::RockAlt)
            | (TrackVibe::RockAlt, TrackVibe::PopGlobal)
            | (TrackVibe::Electronic, TrackVibe::PopGlobal)
            | (TrackVibe::PopGlobal, TrackVibe::Electronic)
            | (TrackVibe::Electronic, TrackVibe::DjRemix)
            | (TrackVibe::DjRemix, TrackVibe::Electronic)
    )
}

pub const SESSION_INACTIVITY_BOUNDARY_MS: i64 = 30 * 60 * 1000;
pub const MAX_SESSION_CONTEXT_TRACKS: usize = 10;
pub const EVALUATION_WINDOW_VALID_AUTOPLAY: usize = 10;
pub const MAX_DELTA_PER_EVALUATION: i32 = 1;
pub const MIN_NEW_ARTIST_SAMPLES: usize = 2;
pub const DECREASE_REJECT_RATE: f64 = 0.60;
pub const INCREASE_POSITIVE_RATE: f64 = 0.70;
pub const SOFT_PENALTY_HALF_LIFE_DAYS: f64 = 14.0;
pub const CROSS_BATCH_ARTIST_WINDOW: usize = 10;
pub const CROSS_BATCH_WORK_WINDOW: usize = 20;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct ExplorationModeBounds {
    pub min_per_10: i32,
    pub base_per_10: i32,
    pub max_per_10: i32,
}

pub fn exploration_bounds_for(mode: RecommendationMode) -> ExplorationModeBounds {
    match mode {
        RecommendationMode::Similar => ExplorationModeBounds {
            min_per_10: 0,
            base_per_10: 1,
            max_per_10: 2,
        },
        RecommendationMode::Balanced => ExplorationModeBounds {
            min_per_10: 1,
            base_per_10: 2,
            max_per_10: 3,
        },
        RecommendationMode::Explore => ExplorationModeBounds {
            min_per_10: 2,
            base_per_10: 4,
            max_per_10: 5,
        },
    }
}

pub fn clamp_exploration_offset(mode: RecommendationMode, offset: i32) -> i32 {
    let b = exploration_bounds_for(mode);
    offset.clamp(b.min_per_10 - b.base_per_10, b.max_per_10 - b.base_per_10)
}

pub fn effective_exploration_target_per_10(mode: RecommendationMode, offset: i32) -> usize {
    let b = exploration_bounds_for(mode);
    (b.base_per_10 + clamp_exploration_offset(mode, offset)).clamp(b.min_per_10, b.max_per_10) as usize
}

#[derive(Debug, Clone, Copy)]
pub struct AutoPlayOutcome {
    pub is_new_artist: bool,
    pub satisfied: bool,
    pub rejected: bool,
    pub failed: bool,
}

pub fn evaluate_adaptive_exploration_offset(
    mode: RecommendationMode,
    current_offset: i32,
    outcomes: &[AutoPlayOutcome],
) -> i32 {
    let valid: Vec<&AutoPlayOutcome> = outcomes.iter().filter(|o| !o.failed).collect();
    if valid.len() < EVALUATION_WINDOW_VALID_AUTOPLAY {
        return clamp_exploration_offset(mode, current_offset);
    }
    let window = &valid[..EVALUATION_WINDOW_VALID_AUTOPLAY];
    let new_items: Vec<&&AutoPlayOutcome> = window.iter().filter(|o| o.is_new_artist).collect();
    if new_items.len() < MIN_NEW_ARTIST_SAMPLES {
        return clamp_exploration_offset(mode, current_offset);
    }
    let rejected_count = new_items.iter().filter(|o| o.rejected).count();
    let positive_count = new_items
        .iter()
        .filter(|o| o.satisfied && !o.rejected)
        .count();
    let reject_rate = rejected_count as f64 / new_items.len() as f64;
    let positive_rate = positive_count as f64 / new_items.len() as f64;

    let delta = if rejected_count >= MIN_NEW_ARTIST_SAMPLES && reject_rate >= DECREASE_REJECT_RATE {
        -MAX_DELTA_PER_EVALUATION
    } else if positive_count >= MIN_NEW_ARTIST_SAMPLES
        && rejected_count == 0
        && positive_rate >= INCREASE_POSITIVE_RATE
    {
        MAX_DELTA_PER_EVALUATION
    } else {
        0
    };
    clamp_exploration_offset(mode, current_offset + delta)
}

pub fn apply_soft_penalty_decay(penalty: f64, updated_at_ms: i64, now_ms: i64) -> f32 {
    if penalty == 0.0 {
        return 0.0;
    }
    let age_days = (now_ms - updated_at_ms).max(0) as f64 / 86_400_000.0;
    (penalty * 0.5_f64.powf(age_days / SOFT_PENALTY_HALF_LIFE_DAYS)) as f32
}

#[derive(Debug, Clone)]
pub struct SessionRecordSample {
    pub track_id: String,
    pub artist: String,
    pub vibe: String,
    pub work_key: Option<String>,
    pub origin: crate::models::QueueOrigin,
    pub active_played_ms: u64,
    pub duration_ms: u64,
    pub end_reason: crate::models::SessionEndReason,
    pub ended_at_ms: i64,
}

#[derive(Debug, Clone, Default)]
pub struct ActiveSessionContext {
    pub artists: Vec<String>,
    pub vibes: Vec<String>,
    pub work_keys: Vec<String>,
    pub artist_weights: HashMap<String, f32>,
    pub vibe_weights: HashMap<String, f32>,
}

pub fn extract_active_session_context(
    sessions_desc: &[SessionRecordSample],
    now_ms: i64,
) -> ActiveSessionContext {
    let mut ctx = ActiveSessionContext::default();
    let mut anchor_time_ms = now_ms;
    let mut collected = 0usize;

    for s in sessions_desc {
        if collected >= MAX_SESSION_CONTEXT_TRACKS {
            break;
        }
        if s.end_reason == crate::models::SessionEndReason::Failed {
            continue;
        }
        if anchor_time_ms > 0
            && s.ended_at_ms > 0
            && (anchor_time_ms - s.ended_at_ms) > SESSION_INACTIVITY_BOUNDARY_MS
        {
            break;
        }
        let ratio = if s.duration_ms > 0 {
            s.active_played_ms as f64 / s.duration_ms as f64
        } else {
            0.0
        };
        let genuinely_listened = s.active_played_ms >= 20_000
            || (s.duration_ms > 0 && s.duration_ms < 20_000 && ratio >= 0.70);
        let explicit_pick =
            s.origin == crate::models::QueueOrigin::Manual && s.active_played_ms >= 8_000;
        if !genuinely_listened && !explicit_pick {
            continue;
        }
        if s.ended_at_ms > 0 {
            anchor_time_ms = s.ended_at_ms;
        }
        let origin_mult = match s.origin {
            crate::models::QueueOrigin::Manual => 1.60_f32,
            crate::models::QueueOrigin::Collection => 1.15_f32,
            crate::models::QueueOrigin::Autoplay => 0.85_f32,
        };
        let listen_mult = if genuinely_listened && (ratio >= 0.70 || s.active_played_ms >= 45_000) {
            1.35_f32
        } else {
            0.85_f32
        };
        let recency_mult = 0.92_f32.powi(collected as i32);
        let weight = origin_mult * listen_mult * recency_mult;

        let a_norm = extract_primary_artist(&s.artist);
        if !a_norm.is_empty() {
            ctx.artists.push(a_norm.clone());
            *ctx.artist_weights.entry(a_norm).or_insert(0.0) += weight;
        }
        if !s.vibe.trim().is_empty() {
            let v_key = normalize_vibe_wire_key(&s.vibe);
            ctx.vibes.push(v_key.clone());
            *ctx.vibe_weights.entry(v_key).or_insert(0.0) += weight;
        }
        if let Some(ref wk) = s.work_key {
            if !wk.trim().is_empty() {
                ctx.work_keys.push(wk.clone());
            }
        }
        collected += 1;
    }
    ctx
}

fn normalize_vibe_wire_key(raw: &str) -> String {
    raw.chars()
        .filter(|c| c.is_ascii_alphanumeric())
        .collect::<String>()
        .to_lowercase()
}

pub fn related_artists_for(artist_norm: &str) -> Vec<&'static str> {
    let norm = extract_primary_artist(artist_norm);
    let indie_id = [
        "fourtwnty", "hindia", "fiersa besari", "payung teduh", "nadhif basalamah",
        "sal priadi", "pamungkas", "kunto aji", "danilla", "float", "nadin amizah", "reality club",
    ];
    let pop_id = [
        "tulus", "bernadya", "mahalini", "juicy luicy", "rizky febian",
        "sheila on 7", "raisa", "lyodra", "tiara andini", "fabio asher", "yura yunita",
    ];
    let global_pop = [
        "the weeknd", "sza", "billie eilish", "bruno mars", "coldplay", "ed sheeran", "taylor swift", "dua lipa",
    ];
    if indie_id.contains(&norm.as_str()) {
        indie_id.into_iter().filter(|a| *a != norm.as_str()).collect()
    } else if pop_id.contains(&norm.as_str()) {
        pop_id.into_iter().filter(|a| *a != norm.as_str()).collect()
    } else if global_pop.contains(&norm.as_str()) {
        global_pop.into_iter().filter(|a| *a != norm.as_str()).collect()
    } else {
        Vec::new()
    }
}

fn vibe_reason_label(vibe: TrackVibe) -> &'static str {
    match vibe {
        TrackVibe::IndieId => "Indie Indonesia senada",
        TrackVibe::PopId => "Pop Indonesia senada",
        TrackVibe::DjRemix => "Remix senada",
        TrackVibe::LongMix => "Mix panjang senada",
        TrackVibe::JazzAcoustic => "Nuansa akustik & jazz",
        TrackVibe::LofiChill => "Nuansa santai & lofi",
        TrackVibe::RockAlt => "Rock & alternatif senada",
        TrackVibe::RnbHipHop => "R&B & hip-hop senada",
        TrackVibe::Electronic => "Elektronik senada",
        TrackVibe::PopGlobal => "Pop global senada",
    }
}

pub fn rank_recommendations_detailed(
    seed: &RecommendationSeed,
    seed_vibe: TrackVibe,
    candidates: Vec<RecommendationCandidate>,
    excluded_ids: &HashSet<String>,
    excluded_norm_titles: &HashSet<String>,
    excluded_work_keys: &HashSet<String>,
    limit: usize,
    taste_profile: &TasteProfile,
    mode: RecommendationMode,
    hour_of_day: u32,
) -> Vec<RankedRecommendation> {
    if limit == 0 {
        return Vec::new();
    }
    let seed_work_key = compute_work_key(&seed.title, &seed.artist);
    let seed_norm_title = normalize_text(&clean_title_for_lyrics(&seed.title, &seed.artist).0);
    let seed_norm_artist = extract_primary_artist(&seed.artist);
    let seed_region = detect_region(&seed.title, &seed.artist);
    let seed_is_remix_or_mix = matches!(seed_vibe, TrackVibe::DjRemix | TrackVibe::LongMix);

    // 1. Uniform filtering BEFORE dedup & quota caps (same checks apply to primary and fallback)
    let per_source_cap = limit.max(6) * 2;
    let mut source_counts: HashMap<CandidateOrigin, usize> = HashMap::new();
    let mut origin_map: HashMap<String, CandidateOrigin> = HashMap::new();
    let mut eligible_tracks: Vec<TrackItem> = Vec::new();

    for cand in candidates {
        let t = cand.track;
        if t.id == seed.track_id
            || excluded_ids.contains(&t.id)
            || taste_profile.explicitly_blocked_track_ids.contains(&t.id)
            || taste_profile.cooling_down_track_ids.contains(&t.id)
        {
            continue;
        }
        if t.is_live
            || t.source == TrackSource::ItunesPreview
            || t.recording_kind == RecordingKind::Preview
            || t.stream_url.starts_with("playlist:")
        {
            continue;
        }
        if t.credibility_score.is_some_and(|q| q < 28) {
            continue;
        }
        let cand_work = t
            .work_key
            .as_deref()
            .filter(|w| !w.is_empty())
            .map(|w| w.to_string())
            .unwrap_or_else(|| compute_work_key(&t.title, &t.artist));
        if !cand_work.is_empty()
            && (cand_work == seed_work_key
                || excluded_work_keys.contains(&cand_work)
                || taste_profile.explicitly_blocked_work_keys.contains(&cand_work))
        {
            continue;
        }
        let (clean_ct, _) = clean_title_for_lyrics(&t.title, &t.artist);
        let cand_norm_title = normalize_text(&clean_ct);
        if cand_norm_title.is_empty() {
            continue;
        }
        if cand_norm_title == seed_norm_title
            && extract_primary_artist(&t.artist) == seed_norm_artist
        {
            continue;
        }
        if excluded_norm_titles.contains(&cand_norm_title) {
            continue;
        }

        let sc = source_counts.entry(cand.source_pool).or_insert(0);
        if *sc >= per_source_cap {
            continue;
        }
        *sc += 1;
        origin_map.entry(t.id.clone()).or_insert(cand.source_pool);
        eligible_tracks.push(t);
    }

    // 2. Group alternate sources of the same recording AFTER filtering
    let grouped = group_alternate_sources(eligible_tracks);

    let has_taste_history = taste_profile.has_history
        || !taste_profile.artist_scores.is_empty()
        || !taste_profile.vibe_scores.is_empty();
    let effective_session_artist_weights: HashMap<String, f32> =
        if !taste_profile.recent_session_artist_weights.is_empty() {
            taste_profile.recent_session_artist_weights.clone()
        } else {
            let mut m = HashMap::new();
            for (idx, a) in taste_profile.recent_session_artists.iter().enumerate() {
                let norm = extract_primary_artist(a);
                if !norm.is_empty() {
                    *m.entry(norm).or_insert(0.0) += 0.92_f32.powi(idx as i32);
                }
            }
            m
        };
    let effective_session_vibe_weights: HashMap<String, f32> =
        if !taste_profile.recent_session_vibe_weights.is_empty() {
            taste_profile
                .recent_session_vibe_weights
                .iter()
                .map(|(k, v)| (normalize_vibe_wire_key(k), *v))
                .collect()
        } else {
            let mut m = HashMap::new();
            for (idx, v) in taste_profile.recent_session_vibes.iter().enumerate() {
                let k = normalize_vibe_wire_key(v);
                if !k.is_empty() {
                    *m.entry(k).or_insert(0.0) += 0.92_f32.powi(idx as i32);
                }
            }
            m
        };
    let has_session_context =
        !effective_session_artist_weights.is_empty() || !effective_session_vibe_weights.is_empty();
    let max_session_artist_w = effective_session_artist_weights
        .values()
        .copied()
        .fold(1.0_f32, f32::max);
    let max_session_vibe_w = effective_session_vibe_weights
        .values()
        .copied()
        .fold(1.0_f32, f32::max);
    let session_total_signal: f32 = effective_session_artist_weights.values().sum::<f32>()
        + effective_session_vibe_weights.values().sum::<f32>();
    let session_related_artists: HashSet<String> = effective_session_artist_weights
        .keys()
        .flat_map(|a| related_artists_for(a))
        .map(|s| s.to_string())
        .collect();
    let onboarding_artists_norm: HashSet<String> = taste_profile
        .onboarding_artists
        .iter()
        .map(|a| extract_primary_artist(a))
        .collect();

    struct ScoredCand {
        track: TrackItem,
        score: f64,
        music_sim: f64,
        vibe: TrackVibe,
        is_new_artist: bool,
        reason: String,
        source_pool: CandidateOrigin,
    }

    let mut scored: Vec<ScoredCand> = grouped
        .into_iter()
        .filter_map(|cand| {
            let source_pool = origin_map
                .get(&cand.id)
                .copied()
                .unwrap_or(CandidateOrigin::RelatedArtist);
            let cand_vibe = classify_track_vibe(
                &cand.title,
                &cand.artist,
                cand.category.as_deref(),
                cand.duration_ms,
            );
            let cand_region = detect_region(&cand.title, &cand.artist);
            let cand_kind = if cand.recording_kind != RecordingKind::Unknown {
                cand.recording_kind
            } else {
                classify_recording_kind(
                    &cand.title,
                    &cand.artist,
                    cand.duration_ms,
                    false,
                    false,
                    cand.category.as_deref(),
                )
            };
            let cand_is_noise = matches!(cand_kind, RecordingKind::Remix | RecordingKind::LongMix);

            // Hard anti-jump guard: studio song never jumps to DJ remix or 1-hour nonstop mix!
            if !seed_is_remix_or_mix
                && (cand_is_noise
                    || cand_vibe == TrackVibe::DjRemix
                    || cand_vibe == TrackVibe::LongMix
                    || cand.duration_ms.is_some_and(|d| d >= 600_000))
            {
                return None;
            }
            if seed_vibe == TrackVibe::DjRemix && cand_vibe != TrackVibe::DjRemix {
                return None;
            }

            let cand_artist = extract_primary_artist(&cand.artist);
            let is_new_artist = !cand_artist.is_empty()
                && cand_artist != seed_norm_artist
                && !taste_profile.known_heard_artists.contains(&cand_artist)
                && !taste_profile.artist_scores.contains_key(&cand_artist)
                && !effective_session_artist_weights.contains_key(&cand_artist);

            // Signal 1: Music similarity (weight 0.30) — NO fabricated BPM/energy!
            let mut music_sim: f64 = if cand_vibe == seed_vibe {
                0.78
            } else if is_adjacent_vibe(seed_vibe, cand_vibe) {
                0.56
            } else {
                0.22
            };
            if seed_region == cand_region && seed_region != TrackRegion::Unknown {
                music_sim += 0.12;
            } else if seed_region != TrackRegion::Unknown && cand_region != TrackRegion::Unknown {
                music_sim -= 0.14;
            }
            if !seed_is_remix_or_mix {
                if let Some(dur) = cand.duration_ms {
                    if (120_000..=450_000).contains(&dur) {
                        music_sim += 0.06;
                    } else if dur < 60_000 {
                        music_sim -= 0.35;
                    }
                }
            }
            if cand_kind == RecordingKind::Original {
                music_sim += 0.05;
            }
            if let Some(cred) = cand.credibility_score {
                music_sim += ((cred - 50) as f64) * 0.002;
            }
            music_sim = music_sim.clamp(0.0, 1.0);

            // Signal 2: Long-term taste (weight 0.25, active uniformly when history or onboarding exists)
            let has_long_term_signal = has_taste_history || !onboarding_artists_norm.is_empty();
            let artist_score = taste_profile.artist_scores.get(&cand_artist).copied();
            let cand_vibe_key = normalize_vibe_wire_key(&format!("{cand_vibe:?}"));
            let vibe_score = taste_profile
                .vibe_scores
                .iter()
                .find(|(k, _)| normalize_vibe_wire_key(k) == cand_vibe_key)
                .map(|(_, &v)| v);
            let is_onboarding_artist = onboarding_artists_norm.contains(&cand_artist);
            let taste_sig: Option<f64> = if has_long_term_signal {
                if has_taste_history && (artist_score.is_some() || vibe_score.is_some()) {
                    let a_norm = ((artist_score.unwrap_or(0.0) as f64 + 8.0) / 16.0).clamp(0.0, 1.0);
                    let v_norm = ((vibe_score.unwrap_or(0.0) as f64 + 6.0) / 12.0).clamp(0.0, 1.0);
                    let base = (0.68 * a_norm + 0.32 * v_norm).clamp(0.0, 1.0);
                    Some(if is_onboarding_artist { base.max(0.92) } else { base })
                } else if is_onboarding_artist {
                    Some(0.96)
                } else {
                    Some(0.45)
                }
            } else {
                None
            };

            // Signal 3: Weighted short-term 5–10 track session context (30-min boundary)
            let session_sig: Option<f64> = if has_session_context {
                let a_w = effective_session_artist_weights
                    .get(&cand_artist)
                    .copied()
                    .unwrap_or(0.0);
                let v_w = effective_session_vibe_weights
                    .get(&cand_vibe_key)
                    .copied()
                    .unwrap_or(0.0);
                let is_related =
                    !cand_artist.is_empty() && session_related_artists.contains(&cand_artist);
                let val = if a_w > 0.0 && v_w > 0.0 {
                    (0.88 + 0.12 * (a_w / max_session_artist_w) as f64).min(1.0)
                } else if a_w > 0.0 {
                    (0.82 + 0.12 * (a_w / max_session_artist_w) as f64).min(0.96)
                } else if v_w > 0.0 && is_related {
                    (0.84 + 0.10 * (v_w / max_session_vibe_w) as f64).min(0.95)
                } else if v_w > 0.0 {
                    (0.76 + 0.12 * (v_w / max_session_vibe_w) as f64).min(0.90)
                } else if is_related {
                    0.72
                } else {
                    0.18
                };
                Some(val)
            } else {
                None
            };

            // Signal 4: Artist affinity (weight 0.10, active uniformly when history or onboarding exists)
            let affinity_sig: Option<f64> = if has_long_term_signal {
                if let Some(asc) = artist_score {
                    Some(((asc as f64 + 6.0) / 14.0).clamp(0.0, 1.0))
                } else if is_onboarding_artist {
                    Some(0.96)
                } else if source_pool == CandidateOrigin::RelatedArtist
                    || source_pool == CandidateOrigin::LocalLibrary
                {
                    Some(0.58)
                } else {
                    Some(0.45)
                }
            } else {
                None
            };

            // Signal 5: Discovery / exploration (weight 0.10, active ONLY once history exists)
            let discovery_sig: Option<f64> = if has_taste_history {
                let val = match mode {
                    RecommendationMode::Similar => {
                        if is_new_artist { 0.20 } else { 0.88 }
                    }
                    RecommendationMode::Balanced => {
                        if is_new_artist { 0.65 } else { 0.58 }
                    }
                    RecommendationMode::Explore => {
                        if is_new_artist && music_sim >= 0.45 {
                            0.98
                        } else if is_new_artist {
                            0.40
                        } else {
                            0.30
                        }
                    }
                };
                Some(val)
            } else {
                None
            };

            // Signal 6: Time-of-day mood context (weight 0.05)
            let is_late_night = hour_of_day >= 22 || hour_of_day <= 5;
            let time_sig = if is_late_night
                && matches!(
                    cand_vibe,
                    TrackVibe::LofiChill | TrackVibe::JazzAcoustic | TrackVibe::IndieId
                )
            {
                0.85
            } else if !is_late_night
                && (7..=17).contains(&hour_of_day)
                && matches!(
                    cand_vibe,
                    TrackVibe::PopId | TrackVibe::PopGlobal | TrackVibe::Electronic
                )
            {
                0.80
            } else {
                0.50
            };

            // Renormalize weights over available signals only!
            let dynamic_session_weight = if has_session_context && session_total_signal >= 3.0 {
                0.38
            } else {
                0.20
            };
            let mut weighted_sum = 0.30 * music_sim + 0.05 * time_sig;
            let mut total_weight = 0.35;
            if let Some(s) = taste_sig {
                weighted_sum += 0.25 * s;
                total_weight += 0.25;
            }
            if let Some(s) = session_sig {
                weighted_sum += dynamic_session_weight * s;
                total_weight += dynamic_session_weight;
            }
            if let Some(s) = affinity_sig {
                weighted_sum += 0.10 * s;
                total_weight += 0.10;
            }
            if let Some(s) = discovery_sig {
                weighted_sum += 0.10 * s;
                total_weight += 0.10;
            }
            let mut final_score = weighted_sum / total_weight;

            // Slight native stream tie-breaker
            if matches!(
                cand.source,
                TrackSource::Offline | TrackSource::ArchiveFlac | TrackSource::Audius
            ) {
                final_score += 0.03;
            }

            // A5 Soft decaying penalties ("Kurangi lagu seperti ini" / "Kurangi artis ini") — NEVER hard block!
            let cand_wk = cand
                .work_key
                .as_deref()
                .filter(|w| !w.is_empty())
                .map(|w| w.to_string())
                .unwrap_or_else(|| compute_work_key(&cand.title, &cand.artist));
            if let Some(&sp) = taste_profile.soft_penalized_work_keys.get(&cand_wk) {
                if sp < 0.0 {
                    final_score += ((sp as f64) * 0.08).max(-0.35);
                }
            }
            if let Some(&sp) = taste_profile.soft_penalized_artists.get(&cand_artist) {
                if sp < 0.0 {
                    final_score += ((sp as f64) * 0.07).max(-0.32);
                }
            }

            // Explainable reason grounded strictly in actual evidence
            let detected_genre = detect_genre(&cand.title, &cand.artist);
            let matched_session = has_session_context
                && (effective_session_artist_weights
                    .get(&cand_artist)
                    .copied()
                    .unwrap_or(0.0)
                    > 0.0
                    || effective_session_vibe_weights
                        .get(&cand_vibe_key)
                        .copied()
                        .unwrap_or(0.0)
                        > 0.0);
            let reason = if matched_session && session_total_signal >= 2.0 {
                "Cocok dengan sesi terakhirmu".to_string()
            } else if has_taste_history && artist_score.unwrap_or(0.0) >= 2.0 {
                "Artis yang sering kamu putar".to_string()
            } else if onboarding_artists_norm.contains(&cand_artist) {
                "Sesuai artis pilihanmu".to_string()
            } else if is_new_artist && has_taste_history {
                "Artis baru untukmu".to_string()
            } else if source_pool == CandidateOrigin::LocalLibrary {
                "Dari pustakamu yang senada".to_string()
            } else if matched_session {
                "Cocok dengan sesi terakhirmu".to_string()
            } else if detected_genre != TrackGenre::Unknown {
                vibe_reason_label(cand_vibe).to_string()
            } else if !cand_artist.is_empty() && cand_artist == seed_norm_artist {
                "Dari artis yang sama".to_string()
            } else {
                "Sesuai lagu sebelumnya".to_string()
            };

            Some(ScoredCand {
                track: cand,
                score: final_score,
                music_sim,
                vibe: cand_vibe,
                is_new_artist,
                reason,
                source_pool,
            })
        })
        .collect();

    scored.sort_by(|a, b| {
        b.score
            .partial_cmp(&a.score)
            .unwrap_or(std::cmp::Ordering::Equal)
    });

    // 3. Diversity, cross-batch sliding window (max 2/artist in 10, max 1/work in 20) & adaptive quota
    let effective_per_10 =
        effective_exploration_target_per_10(mode, taste_profile.exploration_slot_offset);
    let (target_new, max_new) = if !has_taste_history {
        (0usize, limit)
    } else {
        let scaled = (((limit * effective_per_10) as f64) / 10.0)
            .round()
            .clamp(0.0, limit as f64) as usize;
        match mode {
            RecommendationMode::Similar => {
                let cap = (((limit * effective_per_10) as f64) / 10.0).ceil() as usize;
                (0usize, cap.min(limit))
            }
            RecommendationMode::Balanced => {
                let t = if effective_per_10 > 0 { scaled.max(1) } else { 0 };
                (t, (t + 1).min(limit))
            }
            RecommendationMode::Explore => {
                let min_t = if effective_per_10 >= 2 { 2 } else { effective_per_10 };
                let t = scaled.max(min_t).min(limit);
                (t, limit)
            }
        }
    };

    let mut chosen: Vec<RankedRecommendation> = Vec::with_capacity(limit);
    let mut used_ids: HashSet<String> = HashSet::new();
    let mut seen_works: HashSet<String> = excluded_work_keys.clone();
    for wk in taste_profile
        .recent_auto_play_work_keys
        .iter()
        .take(CROSS_BATCH_WORK_WINDOW)
    {
        if !wk.is_empty() {
            seen_works.insert(wk.clone());
        }
    }
    let mut artist_counts: HashMap<String, usize> = HashMap::new();
    let carry = CROSS_BATCH_ARTIST_WINDOW.saturating_sub(limit);
    let recent_len = taste_profile.recent_auto_play_artists.len();
    for a in taste_profile
        .recent_auto_play_artists
        .iter()
        .skip(recent_len.saturating_sub(carry))
    {
        let norm = extract_primary_artist(a);
        if !norm.is_empty() {
            *artist_counts.entry(norm).or_insert(0) += 1;
        }
    }
    let mut new_artist_count = 0usize;
    let mut last_artist = taste_profile
        .recent_auto_play_artists
        .last()
        .map(|a| extract_primary_artist(a))
        .filter(|a| !a.is_empty())
        .unwrap_or_else(|| seed_norm_artist.clone());

    let try_pick = |cand: &ScoredCand,
                        allow_back_to_back: bool,
                        max_per_artist: usize,
                        allow_distant_genre: bool,
                        enforce_new_cap: bool,
                        require_new_only: bool,
                        chosen: &mut Vec<RankedRecommendation>,
                        used_ids: &mut HashSet<String>,
                        seen_works: &mut HashSet<String>,
                        artist_counts: &mut HashMap<String, usize>,
                        new_artist_count: &mut usize,
                        last_artist: &mut String|
     -> bool {
        if chosen.len() >= limit || used_ids.contains(&cand.track.id) {
            return false;
        }
        if !allow_distant_genre
            && cand.vibe != seed_vibe
            && !is_adjacent_vibe(seed_vibe, cand.vibe)
            && effective_session_vibe_weights
                .get(&normalize_vibe_wire_key(&format!("{:?}", cand.vibe)))
                .copied()
                .unwrap_or(0.0)
                <= 0.0
        {
            return false;
        }
        if require_new_only && (!cand.is_new_artist || cand.music_sim < 0.45) {
            return false;
        }
        if enforce_new_cap && cand.is_new_artist && *new_artist_count >= max_new {
            return false;
        }
        let wkey = cand
            .track
            .work_key
            .as_deref()
            .filter(|w| !w.is_empty())
            .map(|w| w.to_string())
            .unwrap_or_else(|| compute_work_key(&cand.track.title, &cand.track.artist));
        if !wkey.is_empty() && seen_works.contains(&wkey) {
            return false;
        }
        let akey = extract_primary_artist(&cand.track.artist);
        let cnt = artist_counts.get(&akey).copied().unwrap_or(0);
        if cnt >= max_per_artist {
            return false;
        }
        if !allow_back_to_back && !akey.is_empty() && akey == *last_artist {
            return false;
        }
        used_ids.insert(cand.track.id.clone());
        if !wkey.is_empty() {
            seen_works.insert(wkey);
        }
        *artist_counts.entry(akey.clone()).or_insert(0) += 1;
        if cand.is_new_artist {
            *new_artist_count += 1;
        }
        *last_artist = akey;
        chosen.push(RankedRecommendation {
            track: cand.track.clone(),
            score: cand.score,
            reason: cand.reason.clone(),
            is_new_artist: cand.is_new_artist,
            source_pool: cand.source_pool,
        });
        true
    };

    // Pass 1: Reserve target_new discovery slots interleaved naturally (when Balanced or Explore)
    if target_new > 0 {
        let mut familiar_iter = scored.iter().filter(|c| !c.is_new_artist).peekable();
        let mut new_iter = scored
            .iter()
            .filter(|c| c.is_new_artist && c.music_sim >= 0.45)
            .peekable();
        let stride = (limit / target_new.max(1)).max(2);
        let mut slot = 0usize;
        while chosen.len() < limit && (familiar_iter.peek().is_some() || new_iter.peek().is_some()) {
            let pick_new_turn =
                new_artist_count < target_new && ((slot + 1) % stride == 0 || familiar_iter.peek().is_none());
            if pick_new_turn {
                let mut picked = false;
                for c in new_iter.by_ref() {
                    if try_pick(
                        c, false, 2, false, true, true, &mut chosen, &mut used_ids,
                        &mut seen_works, &mut artist_counts, &mut new_artist_count, &mut last_artist,
                    ) {
                        picked = true;
                        break;
                    }
                }
                if !picked {
                    for c in familiar_iter.by_ref() {
                        if try_pick(
                            c, false, 2, false, true, false, &mut chosen, &mut used_ids,
                            &mut seen_works, &mut artist_counts, &mut new_artist_count, &mut last_artist,
                        ) {
                            break;
                        }
                    }
                }
            } else {
                let mut picked = false;
                for c in familiar_iter.by_ref() {
                    if try_pick(
                        c, false, 2, false, true, false, &mut chosen, &mut used_ids,
                        &mut seen_works, &mut artist_counts, &mut new_artist_count, &mut last_artist,
                    ) {
                        picked = true;
                        break;
                    }
                }
                if !picked {
                    for c in new_iter.by_ref() {
                        if try_pick(
                            c, false, 2, false, true, true, &mut chosen, &mut used_ids,
                            &mut seen_works, &mut artist_counts, &mut new_artist_count, &mut last_artist,
                        ) {
                            break;
                        }
                    }
                }
            }
            slot += 1;
            if slot > limit * 4 {
                break;
            }
        }
    } else {
        // Pass 1 for Similar / no-history: highest-scoring respecting max_new and max 2/artist
        for c in &scored {
            try_pick(
                c, false, 2, false, true, false, &mut chosen, &mut used_ids,
                &mut seen_works, &mut artist_counts, &mut new_artist_count, &mut last_artist,
            );
            if chosen.len() >= limit {
                break;
            }
        }
    }

    // Pass 2 (sparse fallback): relax back-to-back & adjacent genre while keeping max 2/artist & new cap
    if chosen.len() < limit {
        for c in &scored {
            try_pick(
                c, true, 2, true, true, false, &mut chosen, &mut used_ids,
                &mut seen_works, &mut artist_counts, &mut new_artist_count, &mut last_artist,
            );
            if chosen.len() >= limit {
                break;
            }
        }
    }

    // Pass 2b: relax new-artist cap BEFORE relaxing max 2/artist across the 10-track sliding window!
    if chosen.len() < limit {
        for c in &scored {
            try_pick(
                c, true, 2, true, false, false, &mut chosen, &mut used_ids,
                &mut seen_works, &mut artist_counts, &mut new_artist_count, &mut last_artist,
            );
            if chosen.len() >= limit {
                break;
            }
        }
    }

    // Pass 3 (very sparse fallback): relax artist cap & new cap, STILL respecting explicit blocklist & 1-work uniqueness!
    if chosen.len() < limit {
        for c in &scored {
            try_pick(
                c, true, limit, true, false, false, &mut chosen, &mut used_ids,
                &mut seen_works, &mut artist_counts, &mut new_artist_count, &mut last_artist,
            );
            if chosen.len() >= limit {
                break;
            }
        }
    }

    chosen
}

pub fn rank_recommendations(
    seed: &RecommendationSeed,
    seed_vibe: TrackVibe,
    candidates: Vec<TrackItem>,
    excluded_ids: &HashSet<String>,
    excluded_norm_titles: &HashSet<String>,
    limit: usize,
) -> Vec<TrackItem> {
    let wrapped: Vec<RecommendationCandidate> = candidates
        .into_iter()
        .map(|t| RecommendationCandidate {
            track: t,
            source_pool: CandidateOrigin::RelatedArtist,
        })
        .collect();
    rank_recommendations_detailed(
        seed,
        seed_vibe,
        wrapped,
        excluded_ids,
        excluded_norm_titles,
        &HashSet::new(),
        limit,
        &TasteProfile::default(),
        RecommendationMode::Balanced,
        12,
    )
    .into_iter()
    .map(|r| r.track)
    .collect()
}

fn dedup_by_normalized_title(tracks: Vec<TrackItem>) -> Vec<TrackItem> {
    group_alternate_sources(tracks)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::online_search::sanitize_track_title_artist;

    fn sample_track(id: &str, title: &str, artist: &str, dur_ms: u64, src: TrackSource) -> TrackItem {
        TrackItem {
            id: id.into(),
            source: src,
            title: title.into(),
            artist: artist.into(),
            album: None,
            artwork_url: None,
            stream_url: format!("https://example.com/{id}"),
            download_url: None,
            can_download: false,
            format_label: "Audio".into(),
            duration_ms: Some(dur_ms),
            is_live: false,
            file_ext: Some("mp3".into()),
            category: None,
            release_year: Some(2025),
            ..Default::default()
        }
    }

    fn kind_code(k: RecordingKind) -> &'static str {
        match k {
            RecordingKind::Original => "ORIGINAL",
            RecordingKind::Remix => "REMIX",
            RecordingKind::Cover => "COVER",
            RecordingKind::Live => "LIVE",
            RecordingKind::Acoustic => "ACOUSTIC",
            RecordingKind::LongMix => "LONG_MIX",
            RecordingKind::Playlist => "PLAYLIST",
            RecordingKind::Preview => "PREVIEW",
            RecordingKind::Unknown => "UNKNOWN",
        }
    }

    fn region_code(r: TrackRegion) -> &'static str {
        match r {
            TrackRegion::Indonesia => "INDONESIA",
            TrackRegion::Global => "GLOBAL",
            TrackRegion::Unknown => "UNKNOWN",
        }
    }

    #[test]
    fn shared_a2_json_regression_cases_pass_in_rust() {
        let raw = include_str!("../../../tests/fixtures/a2_regression_cases.json");
        let root: serde_json::Value = serde_json::from_str(raw).expect("valid A2 fixture JSON");

        // 1. Dual-order title/artist disambiguation
        for c in root["titleArtistDisambiguation"].as_array().unwrap() {
            let name = c["name"].as_str().unwrap();
            let raw_title = c["rawTitle"].as_str().unwrap();
            let raw_uploader = c["rawUploader"].as_str().unwrap();
            let ref_artist = c["referenceArtist"].as_str();
            let (t, a) = crate::online_search::sanitize_title_artist_with_hint(
                raw_title,
                raw_uploader,
                ref_artist,
                ref_artist.is_none(),
            );
            assert_eq!(t, c["expectedTitle"].as_str().unwrap(), "[{name}] title");
            assert_eq!(a, c["expectedArtist"].as_str().unwrap(), "[{name}] artist");
        }

        // 2. Classification without substring false positives
        for c in root["classification"].as_array().unwrap() {
            let name = c["name"].as_str().unwrap();
            let title = c["title"].as_str().unwrap();
            let artist = c["artist"].as_str().unwrap();
            let category = c["category"].as_str();
            let dur = c["durationMs"].as_u64();

            let vibe = vibe_code(classify_track_vibe(title, artist, category, dur));
            let region = region_code(detect_region(title, artist));
            let kind = kind_code(classify_recording_kind(title, artist, dur, false, false, category));

            if let Some(exp_vibe) = c["expectedVibe"].as_str() {
                assert_eq!(vibe, exp_vibe, "[{name}] expected vibe");
            }
            if let Some(exp_kind) = c["expectedRecordingKind"].as_str() {
                assert_eq!(kind, exp_kind, "[{name}] expected recording kind");
            }
            if let Some(forb) = c["forbiddenVibes"].as_array() {
                for f in forb {
                    assert_ne!(vibe, f.as_str().unwrap(), "[{name}] forbidden vibe");
                }
            }
            if let Some(forb) = c["forbiddenRegions"].as_array() {
                for f in forb {
                    assert_ne!(region, f.as_str().unwrap(), "[{name}] forbidden region");
                }
            }
        }

        // 3. Filter ineligible BEFORE dedup regardless of order
        let fbd = &root["filterBeforeDedup"];
        let seed_obj = &fbd["seed"];
        let seed = RecommendationSeed {
            track_id: seed_obj["id"].as_str().unwrap().into(),
            title: seed_obj["title"].as_str().unwrap().into(),
            artist: seed_obj["artist"].as_str().unwrap().into(),
            category: seed_obj["category"].as_str().map(|s| s.to_string()),
            duration_ms: seed_obj["durationMs"].as_u64(),
        };
        let excluded_ids: HashSet<String> = fbd["excludedIds"]
            .as_array()
            .unwrap()
            .iter()
            .map(|v| v.as_str().unwrap().to_string())
            .collect();
        let cands: Vec<TrackItem> = fbd["candidates"]
            .as_array()
            .unwrap()
            .iter()
            .map(|o| {
                sample_track(
                    o["id"].as_str().unwrap(),
                    o["title"].as_str().unwrap(),
                    o["artist"].as_str().unwrap(),
                    o["durationMs"].as_u64().unwrap(),
                    TrackSource::Audius,
                )
            })
            .collect();
        let expected_id = fbd["expectedSurvivingId"].as_str().unwrap();
        let seed_vibe = classify_track_vibe(&seed.title, &seed.artist, seed.category.as_deref(), seed.duration_ms);

        let forward = rank_recommendations(&seed, seed_vibe, cands.clone(), &excluded_ids, &HashSet::new(), 5);
        assert!(forward.iter().any(|t| t.id == expected_id), "forward must keep {expected_id}");
        let mut rev_cands = cands;
        rev_cands.reverse();
        let reverse = rank_recommendations(&seed, seed_vibe, rev_cands, &excluded_ids, &HashSet::new(), 5);
        assert!(reverse.iter().any(|t| t.id == expected_id), "reverse must keep {expected_id}");

        // 4. Multiple uploads of same work -> max 1 in initial autoplay
        let swd = &root["sameWorkDedup"];
        let sw_cands: Vec<TrackItem> = swd["candidates"]
            .as_array()
            .unwrap()
            .iter()
            .map(|o| {
                let mut t = sample_track(
                    o["id"].as_str().unwrap(),
                    o["title"].as_str().unwrap(),
                    o["artist"].as_str().unwrap(),
                    o["durationMs"].as_u64().unwrap(),
                    TrackSource::Audius,
                );
                t.category = o["category"].as_str().map(|s| s.to_string());
                t.work_key = Some(compute_work_key(&t.title, &t.artist));
                t
            })
            .collect();
        let sw_ranked = rank_recommendations(&seed, seed_vibe, sw_cands, &HashSet::new(), &HashSet::new(), 6);
        let work_title = swd["workTitle"].as_str().unwrap();
        let max_allowed = swd["maxAllowedForWork"].as_u64().unwrap() as usize;
        let same_work_count = sw_ranked
            .iter()
            .filter(|t| normalize_text(&t.title).contains(work_title))
            .count();
        assert!(same_work_count <= max_allowed);
        assert_eq!(sw_ranked.len(), 2);
    }

    #[test]
    fn b2_modes_control_exploration_diversity_explicit_blocks_and_honest_reasons() {
        let seed = RecommendationSeed {
            track_id: "seed:eval".into(),
            title: "Evaluasi".into(),
            artist: "Hindia".into(),
            category: Some("Original".into()),
            duration_ms: Some(194_000),
        };
        let mut taste = TasteProfile::default();
        taste.has_history = true;
        for a in ["hindia", "fourtwnty", "tulus", "bernadya", "fiersa besari"] {
            taste.known_heard_artists.insert(a.to_string());
            taste.artist_scores.insert(a.to_string(), 3.5);
        }
        taste.explicitly_blocked_track_ids.insert("blocked_1".into());
        taste.recent_session_vibes.push("IndieId".into());

        // Rich candidate pool: 10 familiar tracks (multiple per artist) + 6 new artists + 1 blocked
        let pool_raw = vec![
            ("f1", "Mangu", "Fourtwnty", CandidateOrigin::RelatedArtist),
            ("f2", "Zona Nyaman", "Fourtwnty", CandidateOrigin::RelatedArtist),
            ("f3", "Aku Tenang", "Fourtwnty", CandidateOrigin::RelatedArtist),
            ("f4", "Hati-Hati di Jalan", "Tulus", CandidateOrigin::LocalLibrary),
            ("f5", "Monokrom", "Tulus", CandidateOrigin::LocalLibrary),
            ("f6", "Satu Bulan", "Bernadya", CandidateOrigin::SessionContext),
            ("f7", "Kata Mereka Ini Berlebihan", "Bernadya", CandidateOrigin::SessionContext),
            ("f8", "Runtuh", "Fiersa Besari", CandidateOrigin::RelatedArtist),
            ("f9", "Celengan Rindu", "Fiersa Besari", CandidateOrigin::RelatedArtist),
            ("f10", "Secukupnya", "Hindia", CandidateOrigin::LocalLibrary),
            ("n1", "Rehat", "Kunto Aji", CandidateOrigin::Exploration),
            ("n2", "Sementara", "Float", CandidateOrigin::Exploration),
            ("n3", "Berdistraksi", "Danilla", CandidateOrigin::Exploration),
            ("n4", "Gala Bunga Matahari", "Sal Priadi", CandidateOrigin::Exploration),
            ("n5", "Alexandra", "Reality Club", CandidateOrigin::Exploration),
            ("n6", "Bahas Bahasa", "Barasuara", CandidateOrigin::Exploration),
            ("blocked_1", "Rumah ke Rumah", "Hindia", CandidateOrigin::RelatedArtist),
        ];
        let pool: Vec<RecommendationCandidate> = pool_raw
            .into_iter()
            .map(|(id, title, artist, src)| RecommendationCandidate {
                track: sample_track(id, title, artist, 220_000, TrackSource::Audius),
                source_pool: src,
            })
            .collect();

        let sim = rank_recommendations_detailed(
            &seed, TrackVibe::IndieId, pool.clone(), &HashSet::new(), &HashSet::new(),
            &HashSet::new(), 10, &taste, RecommendationMode::Similar, 22,
        );
        let bal = rank_recommendations_detailed(
            &seed, TrackVibe::IndieId, pool.clone(), &HashSet::new(), &HashSet::new(),
            &HashSet::new(), 10, &taste, RecommendationMode::Balanced, 22,
        );
        let exp = rank_recommendations_detailed(
            &seed, TrackVibe::IndieId, pool.clone(), &HashSet::new(), &HashSet::new(),
            &HashSet::new(), 10, &taste, RecommendationMode::Explore, 22,
        );

        let sim_new = sim.iter().filter(|r| r.is_new_artist).count();
        let bal_new = bal.iter().filter(|r| r.is_new_artist).count();
        let exp_new = exp.iter().filter(|r| r.is_new_artist).count();

        assert!(sim_new <= 1, "Senada must have <= 1 new artist in 10, got {sim_new}");
        assert!((1..=3).contains(&bal_new), "Seimbang should target ~2 new artists in 10, got {bal_new}");
        assert!(exp_new >= 4, "Eksplorasi should surface >= 4 new artists in 10, got {exp_new}");
        assert!(sim_new <= bal_new && bal_new <= exp_new);

        // Max 2 tracks per artist in 10 & blocked track NEVER appears
        for list in [&sim, &bal, &exp] {
            assert!(!list.iter().any(|r| r.track.id == "blocked_1"));
            let mut per_artist: HashMap<String, usize> = HashMap::new();
            for item in list {
                *per_artist.entry(extract_primary_artist(&item.track.artist)).or_insert(0) += 1;
            }
            assert!(per_artist.values().all(|&c| c <= 2));
            assert!(list.iter().all(|r| !r.reason.is_empty()));
        }

        // New user without history must NEVER be shown "Artis yang sering kamu putar"
        let empty_taste = TasteProfile::default();
        let new_user_recs = rank_recommendations_detailed(
            &seed, TrackVibe::IndieId, pool, &HashSet::new(), &HashSet::new(),
            &HashSet::new(), 6, &empty_taste, RecommendationMode::Balanced, 14,
        );
        assert!(new_user_recs
            .iter()
            .all(|r| r.reason != "Artis yang sering kamu putar"));
    }

    #[test]
    fn cleans_email_uploader_artists_from_audius() {
        let (t, a) = sanitize_track_title_artist("Fourtwnty - Aku Bukan Binatang", "quq03954@uooos.com");
        assert_eq!(t, "Aku Bukan Binatang");
        assert_eq!(a, "Fourtwnty");
    }

    #[test]
    fn classifies_vibes_accurately() {
        assert_eq!(
            classify_track_vibe("Mangu", "fourtwnty", None, Some(262_000)),
            TrackVibe::IndieId
        );
        assert_eq!(
            classify_track_vibe("DJ Mangu Full Bass TikTok Remix", "DJ Viral", None, Some(220_000)),
            TrackVibe::DjRemix
        );
        assert_eq!(
            classify_track_vibe("Top Hits 2026 Nonstop", "Mix", None, Some(3_600_000)),
            TrackVibe::LongMix
        );
        assert_eq!(
            classify_track_vibe("Autumn Leaves Acoustic Jazz", "Quartet", None, Some(240_000)),
            TrackVibe::JazzAcoustic
        );
    }

    #[test]
    fn indie_id_autoplay_never_jumps_to_dj_remix_or_history() {
        let seed = RecommendationSeed {
            track_id: "audius:mangu".into(),
            title: "Mangu".into(),
            artist: "fourtwnty".into(),
            category: Some("Original".into()),
            duration_ms: Some(262_000),
        };
        let candidates = vec![
            sample_track("c1", "DJ Mangu Jedag Jedug Full Bass", "DJ Remix", 240_000, TrackSource::Audius),
            sample_track("c2", "Playlist Indo 1 Jam Nonstop", "Channel", 3_600_000, TrackSource::Youtube),
            sample_track("c3", "Evaluasi", "Hindia", 194_000, TrackSource::Audius),
            sample_track("c4", "Runtuh", "Fiersa Besari", 223_000, TrackSource::Audius),
            sample_track("c5", "Zona Nyaman", "Fourtwnty", 260_000, TrackSource::Audius),
        ];

        let mut excluded_ids = HashSet::new();
        excluded_ids.insert("c4".to_string()); // Recently played
        let excluded_titles = HashSet::new();

        let ranked = rank_recommendations(
            &seed,
            TrackVibe::IndieId,
            candidates,
            &excluded_ids,
            &excluded_titles,
            5,
        );

        assert_eq!(ranked.len(), 2);
        assert!(ranked.iter().all(|t| t.id == "c3" || t.id == "c5"));
        assert!(!ranked.iter().any(|t| t.id == "c1" || t.id == "c2" || t.id == "c4"));
    }

    #[test]
    fn a5_shared_personalization_fixture_passes_in_rust() {
        let fixture_path = std::path::Path::new(env!("CARGO_MANIFEST_DIR"))
            .join("../../tests/fixtures/a5_personalization_cases.json");
        let raw = std::fs::read_to_string(&fixture_path)
            .expect("tests/fixtures/a5_personalization_cases.json must exist");
        let root: serde_json::Value = serde_json::from_str(&raw).unwrap();
        let scenarios = &root["scenarios"];

        let parse_seed = |v: &serde_json::Value| RecommendationSeed {
            track_id: v["id"].as_str().unwrap().into(),
            title: v["title"].as_str().unwrap().into(),
            artist: v["artist"].as_str().unwrap().into(),
            category: v["category"].as_str().map(|s| s.to_string()),
            duration_ms: v["durationMs"].as_u64(),
        };
        let parse_cands = |arr: &serde_json::Value| -> Vec<RecommendationCandidate> {
            arr.as_array()
                .unwrap()
                .iter()
                .map(|o| {
                    let src = match o["source"].as_str().unwrap_or("audius") {
                        "itunes_preview" => TrackSource::ItunesPreview,
                        "radio_flac" => TrackSource::RadioFlac,
                        "archive_flac" => TrackSource::ArchiveFlac,
                        "offline" => TrackSource::Offline,
                        _ => TrackSource::Audius,
                    };
                    let title = o["title"].as_str().unwrap().to_string();
                    let artist = o["artist"].as_str().unwrap().to_string();
                    let wk = compute_work_key(&title, &artist);
                    RecommendationCandidate {
                        track: TrackItem {
                            id: o["id"].as_str().unwrap().into(),
                            source: src,
                            title,
                            artist,
                            stream_url: format!("https://example.com/{}.mp3", o["id"].as_str().unwrap()),
                            duration_ms: o["durationMs"].as_u64(),
                            is_live: o["isLive"].as_bool().unwrap_or(false),
                            category: o["category"].as_str().map(|s| s.to_string()),
                            credibility_score: o["qualityScore"].as_i64().map(|n| n as i32),
                            work_key: Some(wk),
                            ..Default::default()
                        },
                        source_pool: CandidateOrigin::RelatedArtist,
                    }
                })
                .collect()
        };

        // 1. Empty profile: evidence-grounded reasons only
        let ep = &scenarios["empty_profile"];
        let ep_seed = parse_seed(&ep["seed"]);
        let ep_vibe = classify_track_vibe(&ep_seed.title, &ep_seed.artist, ep_seed.category.as_deref(), ep_seed.duration_ms);
        let ep_res = rank_recommendations_detailed(
            &ep_seed, ep_vibe, parse_cands(&ep["candidates"]),
            &HashSet::new(), &HashSet::new(), &HashSet::new(),
            3, &TasteProfile::default(), RecommendationMode::Balanced, 14,
        );
        assert_eq!(ep_res.len(), 3);
        assert!(ep_res.iter().all(|r| !r.reason.to_lowercase().contains("sering kamu putar")));
        assert!(ep_res.iter().all(|r| !r.reason.to_lowercase().contains("bpm") && !r.reason.to_lowercase().contains("tempo")));
        let c3 = ep_res.iter().find(|r| r.track.id == "c3").unwrap();
        assert_eq!(c3.reason, "Sesuai lagu sebelumnya");

        // 2. Mood shift (EDM long-term -> Hindia, Kunto Aji, Nadin Amizah recent session with 30-min boundary)
        let ms = &scenarios["mood_shift_edm_to_indie"];
        let now_ms = ms["nowMs"].as_i64().unwrap();
        let samples: Vec<SessionRecordSample> = ms["sessionsDesc"]
            .as_array()
            .unwrap()
            .iter()
            .map(|s| SessionRecordSample {
                track_id: s["trackId"].as_str().unwrap().into(),
                artist: s["artist"].as_str().unwrap().into(),
                vibe: s["vibe"].as_str().unwrap().into(),
                work_key: None,
                origin: match s["origin"].as_str().unwrap() {
                    "manual" => crate::models::QueueOrigin::Manual,
                    "autoplay" => crate::models::QueueOrigin::Autoplay,
                    _ => crate::models::QueueOrigin::Collection,
                },
                active_played_ms: s["activePlayedMs"].as_u64().unwrap(),
                duration_ms: s["durationMs"].as_u64().unwrap(),
                end_reason: crate::models::SessionEndReason::Completed,
                ended_at_ms: s["endedAtMs"].as_i64().unwrap(),
            })
            .collect();
        let active_ctx = extract_active_session_context(&samples, now_ms);
        assert_eq!(active_ctx.artists.len(), 3);
        assert!(!active_ctx.artists.contains(&"martin garrix".to_string()));

        let mut profile = TasteProfile::default();
        profile.artist_scores.insert("martin garrix".into(), 8.0);
        profile.artist_scores.insert("calvin harris".into(), 7.5);
        profile.artist_scores.insert("alan walker".into(), 6.5);
        profile.vibe_scores.insert("ELECTRONIC".into(), 6.0);
        profile.recent_session_artists = active_ctx.artists.clone();
        profile.recent_session_vibes = active_ctx.vibes.clone();
        profile.recent_session_artist_weights = active_ctx.artist_weights;
        profile.recent_session_vibe_weights = active_ctx.vibe_weights;
        profile.has_history = true;

        let ms_seed = parse_seed(&ms["seed"]);
        let ms_vibe = classify_track_vibe(&ms_seed.title, &ms_seed.artist, ms_seed.category.as_deref(), ms_seed.duration_ms);
        let ms_res = rank_recommendations_detailed(
            &ms_seed, ms_vibe, parse_cands(&ms["candidates"]),
            &HashSet::new(), &HashSet::new(), &HashSet::new(),
            5, &profile, RecommendationMode::Balanced, 20,
        );
        assert!(ms_res.iter().take(3).all(|r| r.track.id.starts_with("indie")));
        assert!((profile.artist_scores["martin garrix"] - 8.0).abs() < 0.001);

        // 3. Cross-batch repetition (max 2/artist in 10, max 1/work in 20)
        let cb = &scenarios["cross_batch_repetition"];
        let cb_seed = parse_seed(&cb["seed"]);
        let cb_vibe = classify_track_vibe(&cb_seed.title, &cb_seed.artist, cb_seed.category.as_deref(), cb_seed.duration_ms);
        let b1 = rank_recommendations_detailed(
            &cb_seed, cb_vibe, parse_cands(&cb["candidates"]),
            &HashSet::new(), &HashSet::new(), &HashSet::new(),
            5, &TasteProfile::default(), RecommendationMode::Balanced, 15,
        );
        let mut p2 = TasteProfile::default();
        p2.has_history = true;
        p2.recent_auto_play_artists = b1.iter().map(|r| extract_primary_artist(&r.track.artist)).collect();
        p2.recent_auto_play_work_keys = b1.iter().filter_map(|r| r.track.work_key.clone()).collect();
        let b2 = rank_recommendations_detailed(
            &cb_seed, cb_vibe, parse_cands(&cb["candidates"]),
            &HashSet::new(), &HashSet::new(), &HashSet::new(),
            5, &p2, RecommendationMode::Balanced, 15,
        );
        let mut combined = b1;
        combined.extend(b2);
        assert_eq!(combined.len(), 10);
        let works: HashSet<String> = combined.iter().filter_map(|r| r.track.work_key.clone()).collect();
        assert_eq!(works.len(), 10);
        let mut counts: HashMap<String, usize> = HashMap::new();
        for r in &combined {
            *counts.entry(extract_primary_artist(&r.track.artist)).or_insert(0) += 1;
        }
        assert!(counts.values().all(|&c| c <= 2));

        // 4. Sparse catalog + block reversal
        let sp = &scenarios["sparse_catalog"];
        let sp_seed = parse_seed(&sp["seed"]);
        let sp_vibe = classify_track_vibe(&sp_seed.title, &sp_seed.artist, sp_seed.category.as_deref(), sp_seed.duration_ms);
        let mut sp_prof = TasteProfile::default();
        sp_prof.explicitly_blocked_track_ids.insert(sp["blockedTrackId"].as_str().unwrap().into());
        sp_prof.cooling_down_track_ids.insert(sp["coolingDownTrackId"].as_str().unwrap().into());
        sp_prof.has_history = true;
        let sp_res = rank_recommendations_detailed(
            &sp_seed, sp_vibe, parse_cands(&sp["candidates"]),
            &HashSet::new(), &HashSet::new(), &HashSet::new(),
            6, &sp_prof, RecommendationMode::Balanced, 14,
        );
        let sp_ids: HashSet<String> = sp_res.iter().map(|r| r.track.id.clone()).collect();
        assert_eq!(sp_ids, ["sp1", "sp2", "sp3", "sp4"].iter().map(|s| s.to_string()).collect());

        sp_prof.explicitly_blocked_track_ids.clear();
        let unblocked = rank_recommendations_detailed(
            &sp_seed, sp_vibe, parse_cands(&sp["candidates"]),
            &HashSet::new(), &HashSet::new(), &HashSet::new(),
            6, &sp_prof, RecommendationMode::Balanced, 14,
        );
        assert!(unblocked.iter().any(|r| r.track.id == "sp_blocked"));

        // 5. Lookalike artist names ("Noah" vs "Noah Kahan")
        let la = &scenarios["lookalike_artist_names"];
        let la_seed = parse_seed(&la["seed"]);
        let la_vibe = classify_track_vibe(&la_seed.title, &la_seed.artist, la_seed.category.as_deref(), la_seed.duration_ms);
        let mut la_prof = TasteProfile::default();
        la_prof.artist_scores.insert("noah".into(), 4.0);
        la_prof.soft_penalized_artists.insert("noah kahan".into(), -4.5);
        la_prof.known_heard_artists.insert("noah".into());
        la_prof.has_history = true;
        let la_res = rank_recommendations_detailed(
            &la_seed, la_vibe, parse_cands(&la["candidates"]),
            &HashSet::new(), &HashSet::new(), &HashSet::new(),
            2, &la_prof, RecommendationMode::Balanced, 14,
        );
        assert_eq!(la_res[0].track.id, "noah_id");
        assert!(la_res.iter().any(|r| r.track.id == "noah_kahan"));

        // 6. Adaptive exploration bounds & soft penalty decay
        let fb = &scenarios["feedback_and_adaptive"];
        let parse_outcomes = |v: &serde_json::Value| -> Vec<AutoPlayOutcome> {
            v.as_array()
                .unwrap()
                .iter()
                .map(|o| AutoPlayOutcome {
                    is_new_artist: o["isNewArtist"].as_bool().unwrap(),
                    satisfied: o["satisfied"].as_bool().unwrap(),
                    rejected: o["rejected"].as_bool().unwrap(),
                    failed: o["failed"].as_bool().unwrap(),
                })
                .collect()
        };
        assert_eq!(effective_exploration_target_per_10(RecommendationMode::Similar, 0), 1);
        assert_eq!(effective_exploration_target_per_10(RecommendationMode::Balanced, 0), 2);
        assert_eq!(effective_exploration_target_per_10(RecommendationMode::Explore, 0), 4);
        assert_eq!(
            evaluate_adaptive_exploration_offset(RecommendationMode::Balanced, 0, &parse_outcomes(&fb["repeatedRejectsWindow"])),
            -1
        );
        assert_eq!(
            evaluate_adaptive_exploration_offset(RecommendationMode::Balanced, 0, &parse_outcomes(&fb["positiveNewArtistsWindow"])),
            1
        );
        assert_eq!(
            evaluate_adaptive_exploration_offset(RecommendationMode::Balanced, 0, &parse_outcomes(&fb["networkFailuresWindow"])),
            0
        );
        let t0: i64 = 1_750_000_000_000;
        let after_14d = apply_soft_penalty_decay(-4.5, t0, t0 + 14 * 86_400_000);
        assert!((after_14d - (-2.25)).abs() < 0.05);
    }
}
