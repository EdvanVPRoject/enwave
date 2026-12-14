use crate::models::{TrackItem, TrackSource};
use crate::online_search::{clean_title_for_lyrics, normalize_text, OnlineSearchService};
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

    pub async fn recommend_next_tracks(
        &self,
        seed: &RecommendationSeed,
        excluded_ids: &HashSet<String>,
        excluded_norm_titles: &HashSet<String>,
        search: &OnlineSearchService,
        youtube_api_key: Option<&str>,
        limit: usize,
    ) -> Vec<TrackItem> {
        let vibe = classify_track_vibe(
            &seed.title,
            &seed.artist,
            seed.category.as_deref(),
            seed.duration_ms,
        );
        let queries = build_continuity_queries(seed, vibe);

        let futs = queries.into_iter().take(4).map(|q| async move {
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
                // Require at least one exact whole-word match (or full phrase match) to kill Audius fuzzy noise!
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

        let pool: Vec<TrackItem> = join_all(futs).await.into_iter().flatten().collect();
        rank_recommendations(seed, vibe, pool, excluded_ids, excluded_norm_titles, limit)
    }
}

pub fn is_remix_or_cover_noise(title: &str, artist: &str) -> bool {
    let text = format!("{} {}", normalize_text(title), normalize_text(artist));
    let words: Vec<&str> = text.split_whitespace().collect();
    words.iter().any(|w| {
        matches!(
            *w,
            "dj" | "remix"
                | "jedag"
                | "jedug"
                | "koplo"
                | "breakbeat"
                | "funkot"
                | "slowed"
                | "reverb"
                | "nightcore"
                | "karaoke"
                | "nonstop"
                | "megamix"
                | "mashup"
                | "bootleg"
                | "flip"
        )
    }) || text.contains("sped up")
        || text.contains("speed up")
        || text.contains("1 jam")
        || text.contains("1 hour")
        || text.contains("full bass")
}

pub fn is_indonesian_track(title: &str, artist: &str) -> bool {
    let combined = format!("{} {}", normalize_text(title), normalize_text(artist));
    const ID_ARTISTS: &[&str] = &[
        "fourtwnty",
        "hindia",
        "fiersa besari",
        "nadhif basalamah",
        "tulus",
        "bernadya",
        "sal priadi",
        "pamungkas",
        "juicy luicy",
        "payung teduh",
        "sheila on 7",
        "dewa 19",
        "mahalini",
        "lyodra",
        "tiara andini",
        "rizky febian",
        "febi putri",
        "feast",
        "reality club",
        "efek rumah kaca",
        "barasuara",
        "danilla",
        "ardhito pramono",
        "kunto aji",
        "raisya",
        "raisa",
        "isyana",
        "noah",
        "peterpan",
        "yovie",
        "kahitna",
        "budi doremi",
        "virgoun",
        "last child",
        "for revenge",
        "denny caknan",
        "guyon waton",
        "ndarboy",
        "happy asmara",
    ];
    if ID_ARTISTS.iter().any(|a| combined.contains(a)) {
        return true;
    }
    const ID_WORDS: &[&str] = &[
        "hati", "cinta", "rindu", "senja", "hujan", "malam", "tentang", "aku", "kamu", "kita",
        "untuk", "bersama", "pulang", "hilang", "luka", "bahagia", "selamanya", "doa", "bukan",
        "mangu", "runtuh", "nyaman", "evaluasi", "lantas", "sial", "komang", "jiwa", "lagu",
        "indonesia",
    ];
    let words: Vec<&str> = combined.split_whitespace().collect();
    let hits = words.iter().filter(|w| ID_WORDS.contains(w)).count();
    hits >= 1
}

pub fn classify_track_vibe(
    title: &str,
    artist: &str,
    category: Option<&str>,
    duration_ms: Option<u64>,
) -> TrackVibe {
    let combined = format!("{} {}", normalize_text(title), normalize_text(artist));
    let cat_low = category.unwrap_or("").to_lowercase();

    if duration_ms.is_some_and(|d| d >= 15 * 60 * 1000) || cat_low.contains("mix") {
        return TrackVibe::LongMix;
    }
    if is_remix_or_cover_noise(title, artist) || cat_low.contains("remix") || cat_low.contains("dj") {
        return TrackVibe::DjRemix;
    }
    if combined.contains("lofi") || combined.contains("lo fi") || combined.contains("chill beats") || combined.contains("study") {
        return TrackVibe::LofiChill;
    }
    if combined.contains("jazz") || combined.contains("acoustic") || combined.contains("akustik") || combined.contains("bossa") || combined.contains("piano") {
        return TrackVibe::JazzAcoustic;
    }
    if combined.contains("rock") || combined.contains("metal") || combined.contains("punk") || combined.contains("grunge") || combined.contains("for revenge") {
        return TrackVibe::RockAlt;
    }

    const INDIE_ID_MARKERS: &[&str] = &[
        "fourtwnty",
        "hindia",
        "fiersa besari",
        "payung teduh",
        "nadhif basalamah",
        "sal priadi",
        "pamungkas",
        "kunto aji",
        "danilla",
        "feast",
        "efek rumah kaca",
        "reality club",
        "barasuara",
        "febi putri",
        "bernadya",
        "juicy luicy",
        "tulus",
        "mangu",
        "runtuh",
        "zona nyaman",
        "evaluasi",
        "secukupnya",
    ];
    if INDIE_ID_MARKERS.iter().any(|m| combined.contains(m)) {
        return TrackVibe::IndieId;
    }

    if is_indonesian_track(title, artist) {
        return TrackVibe::PopId;
    }

    if combined.contains("rap") || combined.contains("hip hop") || combined.contains("hiphop") || combined.contains("rnb") || combined.contains("trap") || combined.contains("drake") || combined.contains("weeknd") || combined.contains("sza") {
        return TrackVibe::RnbHipHop;
    }
    if combined.contains("edm") || combined.contains("house") || combined.contains("techno") || combined.contains("synth") || combined.contains("electronic") {
        return TrackVibe::Electronic;
    }

    TrackVibe::PopGlobal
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

pub fn rank_recommendations(
    seed: &RecommendationSeed,
    seed_vibe: TrackVibe,
    candidates: Vec<TrackItem>,
    excluded_ids: &HashSet<String>,
    excluded_norm_titles: &HashSet<String>,
    limit: usize,
) -> Vec<TrackItem> {
    let seed_norm_title = normalize_text(&clean_title_for_lyrics(&seed.title, &seed.artist).0);
    let seed_norm_artist = normalize_text(&seed.artist);
    let seed_is_id = is_indonesian_track(&seed.title, &seed.artist);
    let seed_is_remix_or_mix = matches!(seed_vibe, TrackVibe::DjRemix | TrackVibe::LongMix);

    let mut scored: Vec<(i32, TrackItem)> = dedup_by_normalized_title(candidates)
        .into_iter()
        .filter_map(|cand| {
            if cand.id == seed.track_id || excluded_ids.contains(&cand.id) {
                return None;
            }
            if cand.is_live || cand.source == TrackSource::ItunesPreview || cand.stream_url.starts_with("playlist:") {
                return None;
            }
            let (clean_ct, _) = clean_title_for_lyrics(&cand.title, &cand.artist);
            let cand_norm_title = normalize_text(&clean_ct);
            if cand_norm_title.is_empty()
                || cand_norm_title == seed_norm_title
                || excluded_norm_titles.contains(&cand_norm_title)
            {
                return None;
            }

            let cand_vibe = classify_track_vibe(
                &cand.title,
                &cand.artist,
                cand.category.as_deref(),
                cand.duration_ms,
            );
            let cand_is_id = is_indonesian_track(&cand.title, &cand.artist);
            let cand_is_noise = is_remix_or_cover_noise(&cand.title, &cand.artist);

            let mut score: i32 = 10;

            // 1. Strict anti-jump filter: normal studio song NEVER jumps to DJ/remix/1-hour mix!
            if !seed_is_remix_or_mix {
                if cand_is_noise || cand_vibe == TrackVibe::DjRemix {
                    score -= 90;
                }
                if cand_vibe == TrackVibe::LongMix || cand.duration_ms.is_some_and(|d| d >= 600_000) {
                    score -= 80;
                }
            } else if seed_vibe == TrackVibe::DjRemix && cand_vibe != TrackVibe::DjRemix {
                score -= 45;
            }

            // 2. Genre / Vibe cohesion
            if cand_vibe == seed_vibe {
                score += 42;
            } else if matches!(
                (seed_vibe, cand_vibe),
                (TrackVibe::IndieId, TrackVibe::PopId)
                    | (TrackVibe::PopId, TrackVibe::IndieId)
                    | (TrackVibe::JazzAcoustic, TrackVibe::LofiChill)
                    | (TrackVibe::LofiChill, TrackVibe::JazzAcoustic)
                    | (TrackVibe::PopGlobal, TrackVibe::RnbHipHop)
                    | (TrackVibe::RnbHipHop, TrackVibe::PopGlobal)
            ) {
                score += 18;
            } else {
                score -= 25;
            }

            // 3. Language / regional continuity
            if seed_is_id == cand_is_id {
                score += 24;
            } else {
                score -= 18;
            }

            // 4. Compatible duration band (2m - 7m for standard tracks)
            if !seed_is_remix_or_mix {
                if let Some(dur) = cand.duration_ms {
                    if (120_000..=450_000).contains(&dur) {
                        score += 16;
                    } else if dur < 60_000 {
                        score -= 50;
                    }
                }
            }

            // 5. Prefer direct native audio streams for smooth background & Origin Island playback
            match cand.source {
                TrackSource::Audius | TrackSource::ArchiveFlac | TrackSource::Offline => score += 20,
                TrackSource::Youtube => score += 4,
                _ => {}
            }

            // 6. Gentle artist variety bonus (peer artists slightly preferred over repeating same artist endlessly)
            let cand_norm_artist = normalize_text(&cand.artist);
            if !seed_norm_artist.is_empty() && cand_norm_artist != seed_norm_artist {
                score += 8;
            }

            if score < 0 {
                return None;
            }
            Some((score, cand))
        })
        .collect();

    scored.sort_by(|a, b| b.0.cmp(&a.0));

    // Enforce artist diversity in final list (max 2 songs per artist in top 5)
    let mut final_list = Vec::new();
    let mut artist_counts: HashMap<String, usize> = HashMap::new();
    for (_, track) in scored {
        let akey = normalize_text(&track.artist);
        let cnt = artist_counts.entry(akey).or_insert(0);
        if *cnt >= 2 {
            continue;
        }
        *cnt += 1;
        final_list.push(track);
        if final_list.len() >= limit {
            break;
        }
    }
    final_list
}

fn dedup_by_normalized_title(tracks: Vec<TrackItem>) -> Vec<TrackItem> {
    let mut seen = HashSet::new();
    tracks
        .into_iter()
        .filter(|t| {
            let (clean_t, _) = clean_title_for_lyrics(&t.title, &t.artist);
            let key = normalize_text(&clean_t);
            if key.is_empty() {
                return true;
            }
            seen.insert(key)
        })
        .collect()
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
        }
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
}
