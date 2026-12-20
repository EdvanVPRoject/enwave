use crate::models::{LyricsResult, RecordingKind, TrackItem, TrackRegion, TrackSource};
use futures_util::future::join_all;
use reqwest::Client;
use serde_json::Value;
use std::collections::{HashMap, HashSet};
use std::sync::Arc;
use std::time::Duration;
use tokio::sync::RwLock;

#[derive(Clone)]
pub struct OnlineSearchService {
    client: Client,
    audius_host_cache: Arc<RwLock<Option<String>>>,
}

impl Default for OnlineSearchService {
    fn default() -> Self {
        Self::new()
    }
}

impl OnlineSearchService {
    pub fn new() -> Self {
        let client = Client::builder()
            .user_agent("ENWave/0.1 (Synced Hi-Fi Music App)")
            .timeout(Duration::from_secs(10))
            .build()
            .unwrap_or_else(|_| Client::new());
        Self {
            client,
            audius_host_cache: Arc::new(RwLock::new(None)),
        }
    }

    pub async fn search_all(
        &self,
        query: &str,
        source_filter: Option<&str>,
        youtube_api_key: Option<&str>,
    ) -> Vec<TrackItem> {
        self.search_all_with_quality(query, source_filter, youtube_api_key, "max")
            .await
    }

    pub async fn search_all_with_quality(
        &self,
        query: &str,
        source_filter: Option<&str>,
        youtube_api_key: Option<&str>,
        preferred_quality: &str,
    ) -> Vec<TrackItem> {
        let quality = crate::models::normalize_audio_quality(preferred_quality);
        let filter = source_filter.unwrap_or("all").to_lowercase();
        let trimmed = query.trim();
        let tokens = tokenize_query(trimmed);
        let compilation_intent = is_compilation_query(&tokens);

        let include_audius = filter == "all" || filter == "audius" || filter == "downloadable";
        let include_archive = filter == "archive_flac"
            || filter == "flac"
            || filter == "downloadable"
            || (filter == "all" && quality != "standard");
        let include_radio = filter == "all" || filter == "radio_flac" || filter == "radio";
        let include_itunes = !trimmed.is_empty()
            && (filter == "itunes_preview"
                || filter == "itunes"
                || (filter == "all" && !compilation_intent));
        let include_yt = (filter == "all" || filter == "youtube")
            && youtube_api_key.is_some_and(|k| !k.trim().is_empty());

        let (audius_res, archive_res, radio_res, itunes_res, yt_res) = tokio::join!(
            async {
                if include_audius {
                    let mut list = self.search_audius(trimmed).await.unwrap_or_default();
                    if compilation_intent && list.len() < 3 && trimmed.to_lowercase().contains("spotify") {
                        let fallback_q = trimmed
                            .to_lowercase()
                            .replace("spotify", "viral");
                        let extra = self.search_audius(&fallback_q).await.unwrap_or_default();
                        list.extend(extra);
                    }
                    list
                } else {
                    Vec::new()
                }
            },
            async {
                if include_archive {
                    self.search_archive_flac(trimmed).await.unwrap_or_default()
                } else {
                    Vec::new()
                }
            },
            async {
                if include_radio {
                    self.search_radio_flac(trimmed).await.unwrap_or_default()
                } else {
                    Vec::new()
                }
            },
            async {
                if include_itunes {
                    self.search_itunes(trimmed).await.unwrap_or_default()
                } else {
                    Vec::new()
                }
            },
            async {
                if include_yt {
                    self.search_youtube(trimmed, youtube_api_key.unwrap_or_default())
                        .await
                        .unwrap_or_default()
                } else {
                    Vec::new()
                }
            }
        );

        let mut merged = Vec::new();
        merged.extend(archive_res);
        merged.extend(audius_res);
        merged.extend(itunes_res);
        merged.extend(yt_res);
        merged.extend(radio_res);

        if filter == "downloadable" {
            merged.retain(|t| t.can_download);
        }

        if trimmed.is_empty() {
            dedup_tracks(merged)
        } else {
            rank_and_filter_tracks_with_quality(trimmed, merged, quality)
        }
    }

    async fn resolve_audius_host(&self) -> Result<String, reqwest::Error> {
        if let Some(cached) = self.audius_host_cache.read().await.clone() {
            return Ok(cached);
        }
        let resp: Value = self
            .client
            .get("https://api.audius.co")
            .send()
            .await?
            .json()
            .await?;
        let host = resp["data"]
            .as_array()
            .and_then(|arr| arr.first())
            .and_then(|v| v.as_str())
            .unwrap_or("https://discoveryprovider.audius.co")
            .trim_end_matches('/')
            .to_string();
        *self.audius_host_cache.write().await = Some(host.clone());
        Ok(host)
    }

    pub async fn search_audius_trending(
        &self,
        genre: Option<&str>,
        limit: usize,
    ) -> Result<Vec<TrackItem>, reqwest::Error> {
        let host = self
            .resolve_audius_host()
            .await
            .unwrap_or_else(|_| "https://discoveryprovider.audius.co".to_string());
        let genre_q = genre
            .filter(|g| !g.trim().is_empty())
            .map(|g| format!("&genre={}", urlencoding::encode(g)))
            .unwrap_or_default();
        let url = format!(
            "{host}/v1/tracks/trending?time=week&limit={limit}{genre_q}&app_name=ENWave"
        );
        let resp = self.client.get(&url).send().await?;
        if !resp.status().is_success() {
            *self.audius_host_cache.write().await = None;
            return Ok(Vec::new());
        }
        let json: Value = resp.json().await?;
        Ok(parse_audius_response(&json, &host))
    }

    pub async fn fetch_itunes_chart_seeds(
        &self,
        country: &str,
        limit: usize,
    ) -> Vec<(String, String, Option<String>)> {
        let url = format!(
            "https://rss.applemarketingtools.com/api/v2/{}/music/most-played/{}/songs.json",
            country.to_lowercase(),
            limit.clamp(5, 25)
        );
        let Ok(resp) = self.client.get(&url).send().await else {
            return Vec::new();
        };
        if !resp.status().is_success() {
            return Vec::new();
        }
        let Ok(json) = resp.json::<Value>().await else {
            return Vec::new();
        };
        json["feed"]["results"]
            .as_array()
            .map(|arr| {
                arr.iter()
                    .filter_map(|item| {
                        let name = item["name"].as_str()?.trim().to_string();
                        let artist = item["artistName"].as_str()?.trim().to_string();
                        let art = item["artworkUrl100"]
                            .as_str()
                            .map(|u| u.replace("100x100bb", "500x500bb"));
                        if name.is_empty() {
                            None
                        } else {
                            Some((name, artist, art))
                        }
                    })
                    .collect()
            })
            .unwrap_or_default()
    }

    pub async fn fetch_youtube_music_chart(
        &self,
        region_code: &str,
        api_key: &str,
        max_results: usize,
    ) -> Vec<TrackItem> {
        let key = api_key.trim();
        if key.is_empty() {
            return Vec::new();
        }
        let url = format!(
            "https://www.googleapis.com/youtube/v3/videos?part=snippet,contentDetails&chart=mostPopular&videoCategoryId=10&regionCode={}&maxResults={}&key={}",
            urlencoding::encode(region_code),
            max_results.clamp(5, 25),
            urlencoding::encode(key)
        );
        let Ok(resp) = self.client.get(&url).send().await else {
            return Vec::new();
        };
        if !resp.status().is_success() {
            return Vec::new();
        }
        let Ok(json) = resp.json::<Value>().await else {
            return Vec::new();
        };
        json["items"]
            .as_array()
            .map(|items| {
                items
                    .iter()
                    .filter_map(|item| {
                        let video_id = item["id"].as_str()?;
                        let snippet = &item["snippet"];
                        let raw_title = decode_html_entities(
                            snippet["title"].as_str().unwrap_or("Track"),
                        );
                        let raw_channel = decode_html_entities(
                            snippet["channelTitle"].as_str().unwrap_or("YouTube"),
                        );
                        let (title, artist) = sanitize_track_title_artist(&raw_title, &raw_channel);
                        let dur = item["contentDetails"]["duration"]
                            .as_str()
                            .and_then(parse_iso8601_duration_ms);
                        let thumb = snippet["thumbnails"]["maxres"]["url"]
                            .as_str()
                            .or_else(|| snippet["thumbnails"]["standard"]["url"].as_str())
                            .or_else(|| snippet["thumbnails"]["medium"]["url"].as_str())
                            .or_else(|| snippet["thumbnails"]["high"]["url"].as_str())
                            .map(|s| s.to_string());
                        let release_year = extract_year(snippet["publishedAt"].as_str());
                        let rec_kind = classify_recording_kind(&title, &artist, dur, false, false, None);
                        let kind = rec_kind.display_label().to_string();
                        let work_key = compute_work_key(&title, &artist);
                        Some(TrackItem {
                            id: format!("youtube:{video_id}"),
                            source: TrackSource::Youtube,
                            title,
                            artist,
                            album: None,
                            artwork_url: thumb,
                            stream_url: video_id.to_string(),
                            download_url: None,
                            can_download: false,
                            format_label: "Audio Stream".to_string(),
                            duration_ms: dur,
                            is_live: false,
                            file_ext: None,
                            category: Some(kind),
                            release_year,
                            raw_title: Some(raw_title),
                            raw_uploader: Some(raw_channel),
                            source_id: Some(video_id.to_string()),
                            recording_kind: rec_kind,
                            region: TrackRegion::Unknown,
                            work_key: (!work_key.is_empty()).then_some(work_key),
                            ..Default::default()
                        })
                    })
                    .collect()
            })
            .unwrap_or_default()
    }

    pub async fn search_audius(&self, query: &str) -> Result<Vec<TrackItem>, reqwest::Error> {
        let host = self
            .resolve_audius_host()
            .await
            .unwrap_or_else(|_| "https://discoveryprovider.audius.co".to_string());
        let url = if query.is_empty() {
            format!("{host}/v1/tracks/trending?limit=12&app_name=ENWave")
        } else {
            format!(
                "{host}/v1/tracks/search?query={}&limit=25&app_name=ENWave",
                urlencoding::encode(query)
            )
        };
        let resp = self.client.get(&url).send().await?;
        if !resp.status().is_success() {
            *self.audius_host_cache.write().await = None;
            return Ok(Vec::new());
        }
        let json: Value = resp.json().await?;
        Ok(parse_audius_response(&json, &host))
    }

    pub async fn search_archive_flac(&self, query: &str) -> Result<Vec<TrackItem>, reqwest::Error> {
        let tokens = tokenize_query(query);
        let compilation = is_compilation_query(&tokens);
        let search_expr = if tokens.is_empty() {
            "mediatype:(audio) AND format:(Flac) AND (jazz OR acoustic OR lofi)".to_string()
        } else {
            let clauses = tokens
                .iter()
                .map(|t| format!("(title:({t}) OR creator:({t}))"))
                .collect::<Vec<_>>()
                .join(" AND ");
            if compilation {
                format!("({clauses}) AND mediatype:(audio)")
            } else {
                format!("({clauses}) AND mediatype:(audio) AND format:(Flac)")
            }
        };
        let sort_param = if tokens.is_empty() {
            "downloads+desc"
        } else {
            "score+desc"
        };
        let url = format!(
            "https://archive.org/advancedsearch.php?q={}&fl[]=identifier,title,creator&sort[]={sort_param}&rows=6&page=1&output=json",
            urlencoding::encode(&search_expr)
        );
        let json: Value = self.client.get(&url).send().await?.json().await?;
        let docs = json["response"]["docs"]
            .as_array()
            .cloned()
            .unwrap_or_default();

        let query_owned = query.to_string();
        let meta_futs = docs.into_iter().take(5).map(|doc| {
            let identifier = doc["identifier"].as_str().unwrap_or_default().to_string();
            let doc_title = doc["title"].as_str().unwrap_or("Archive Audio").to_string();
            let doc_creator = doc["creator"].as_str().unwrap_or("Internet Archive").to_string();
            let client = self.client.clone();
            let q_ref = query_owned.clone();
            async move {
                if identifier.is_empty() {
                    return Vec::new();
                }
                let meta_url = format!("https://archive.org/metadata/{identifier}");
                let Ok(resp) = client.get(&meta_url).send().await else {
                    return Vec::new();
                };
                let Ok(meta) = resp.json::<Value>().await else {
                    return Vec::new();
                };
                parse_archive_metadata(&identifier, &doc_title, &doc_creator, &meta, &q_ref)
            }
        });

        let groups = join_all(meta_futs).await;
        Ok(groups.into_iter().flatten().take(12).collect())
    }

    pub async fn search_radio_flac(&self, query: &str) -> Result<Vec<TrackItem>, reqwest::Error> {
        let url = if query.is_empty() {
            "https://de1.api.radio-browser.info/json/stations/search?codec=FLAC&limit=8&hidebroken=true&order=votes&reverse=true".to_string()
        } else {
            format!(
                "https://de1.api.radio-browser.info/json/stations/search?name={}&limit=8&hidebroken=true&order=votes&reverse=true",
                urlencoding::encode(query)
            )
        };
        let resp = self.client.get(&url).send().await?;
        if !resp.status().is_success() {
            return Ok(Vec::new());
        }
        let json: Value = resp.json().await?;
        Ok(parse_radio_stations(&json))
    }

    pub async fn search_itunes(&self, query: &str) -> Result<Vec<TrackItem>, reqwest::Error> {
        if query.trim().is_empty() {
            return Ok(Vec::new());
        }
        let url = format!(
            "https://itunes.apple.com/search?term={}&country=ID&media=music&entity=song&limit=15",
            urlencoding::encode(query)
        );
        let resp = self.client.get(&url).send().await?;
        if !resp.status().is_success() {
            return Ok(Vec::new());
        }
        let json: Value = resp.json().await?;
        Ok(parse_itunes_response(&json))
    }

    pub async fn search_youtube(
        &self,
        query: &str,
        api_key: &str,
    ) -> Result<Vec<TrackItem>, reqwest::Error> {
        let key = api_key.trim();
        if query.is_empty() || key.is_empty() {
            return Ok(Vec::new());
        }
        let tokens = tokenize_query(query);
        let compilation = is_compilation_query(&tokens);
        let category_param = if compilation { "" } else { "&videoCategoryId=10" };
        let url = format!(
            "https://www.googleapis.com/youtube/v3/search?part=snippet&type=video,playlist{category_param}&maxResults=15&q={}&key={}",
            urlencoding::encode(query),
            urlencoding::encode(key)
        );
        let resp = self.client.get(&url).send().await?;
        if !resp.status().is_success() {
            return Ok(Vec::new());
        }
        let json: Value = resp.json().await?;
        let mut tracks = parse_youtube_search(&json);

        // Fetch exact video durations & release years in one batch call
        let video_ids: Vec<String> = tracks
            .iter()
            .filter(|t| !t.stream_url.starts_with("playlist:"))
            .map(|t| t.stream_url.clone())
            .collect();
        if !video_ids.is_empty() {
            let details_url = format!(
                "https://www.googleapis.com/youtube/v3/videos?part=contentDetails,snippet&id={}&key={}",
                urlencoding::encode(&video_ids.join(",")),
                urlencoding::encode(key)
            );
            if let Ok(d_resp) = self.client.get(&details_url).send().await {
                if d_resp.status().is_success() {
                    if let Ok(d_json) = d_resp.json::<Value>().await {
                        enrich_youtube_durations(&mut tracks, &d_json);
                    }
                }
            }
        }
        Ok(tracks)
    }

    pub async fn fetch_lyrics(
        &self,
        title: &str,
        artist: &str,
        duration_ms: Option<u64>,
    ) -> Option<LyricsResult> {
        let (clean_title, clean_artist) = clean_title_for_lyrics(title, artist);
        if clean_title.is_empty() {
            return None;
        }
        let target_dur_sec = duration_ms.filter(|&d| d >= 20_000).map(|d| (d / 1000) as f64);

        let get_url = if let Some(dur) = target_dur_sec {
            format!(
                "https://lrclib.net/api/get?track_name={}&artist_name={}&duration={}",
                urlencoding::encode(&clean_title),
                urlencoding::encode(&clean_artist),
                dur.round() as u64
            )
        } else {
            format!(
                "https://lrclib.net/api/get?track_name={}&artist_name={}",
                urlencoding::encode(&clean_title),
                urlencoding::encode(&clean_artist)
            )
        };

        let search_q = if clean_artist.is_empty() || is_junk_artist_name(&clean_artist) {
            clean_title.clone()
        } else {
            format!("{clean_title} {clean_artist}")
        };
        let search_url = format!(
            "https://lrclib.net/api/search?q={}",
            urlencoding::encode(&search_q)
        );

        let (get_item, search_items) = tokio::join!(
            async {
                let resp = self.client.get(&get_url).send().await.ok()?;
                if !resp.status().is_success() {
                    return None;
                }
                resp.json::<Value>().await.ok()
            },
            async {
                let resp = self.client.get(&search_url).send().await.ok()?;
                if !resp.status().is_success() {
                    return None;
                }
                match resp.json::<Value>().await.ok()? {
                    Value::Array(arr) => Some(arr),
                    _ => None,
                }
            }
        );

        let mut candidates: Vec<Value> = Vec::new();
        if let Some(arr) = search_items {
            candidates.extend(arr);
        }
        if let Some(single) = get_item {
            candidates.push(single);
        }

        if candidates.is_empty() && !clean_artist.is_empty() {
            let fallback_url = format!(
                "https://lrclib.net/api/search?q={}",
                urlencoding::encode(&clean_title)
            );
            if let Ok(resp) = self.client.get(&fallback_url).send().await {
                if resp.status().is_success() {
                    if let Ok(Value::Array(arr)) = resp.json::<Value>().await {
                        candidates.extend(arr);
                    }
                }
            }
        }

        select_best_lrclib_candidate(&candidates, &clean_title, &clean_artist, target_dur_sec)
    }

    pub async fn resolve_audio_alternative(&self, title: &str, artist: &str) -> Option<TrackItem> {
        self.resolve_audio_alternative_with_quality(title, artist, "max")
            .await
    }

    pub async fn resolve_audio_alternative_with_quality(
        &self,
        title: &str,
        artist: &str,
        preferred_quality: &str,
    ) -> Option<TrackItem> {
        let quality = crate::models::normalize_audio_quality(preferred_quality);
        let (clean_title, clean_artist) = clean_title_for_lyrics(title, artist);
        // Handle both "Artist - Song" AND "Song - Artist" formats cleanly!
        let mut candidate_queries: Vec<String> = Vec::new();
        let primary_q = if clean_artist.is_empty() || is_junk_artist_name(&clean_artist) {
            clean_title.clone()
        } else {
            format!("{clean_title} {clean_artist}")
        };
        if !primary_q.trim().is_empty() {
            candidate_queries.push(primary_q);
        }
        // Also extract the part before dash (for titles like "Nona Kaka Sayang - IKI DANO [Lyric Video]")
        let before_dash = split_dash_once(title.split('|').next().unwrap_or(title))
            .map(|(l, _)| l)
            .unwrap_or("")
            .split('(')
            .next()
            .unwrap_or("")
            .split('[')
            .next()
            .unwrap_or("")
            .trim()
            .to_string();
        if before_dash.len() >= 3
            && normalize_text(&before_dash) != normalize_text(&clean_title)
            && !candidate_queries
                .iter()
                .any(|x| normalize_text(x) == normalize_text(&before_dash))
        {
            candidate_queries.push(before_dash.clone());
        }
        if !clean_title.is_empty()
            && !candidate_queries
                .iter()
                .any(|x| normalize_text(x) == normalize_text(&clean_title))
        {
            candidate_queries.push(clean_title.clone());
        }

        if candidate_queries.is_empty() {
            return None;
        }

        let first_q = candidate_queries[0].clone();
        let alt_q = candidate_queries.get(1).cloned();

        let (audius_1, audius_2, archive_1) = tokio::join!(
            async { self.search_audius(&first_q).await.unwrap_or_default() },
            async {
                match alt_q {
                    Some(ref q2) => self.search_audius(q2).await.unwrap_or_default(),
                    None => Vec::new(),
                }
            },
            async {
                if quality == "standard" {
                    Vec::new()
                } else {
                    self.search_archive_flac(&first_q).await.unwrap_or_default()
                }
            }
        );

        let mut combined = Vec::new();
        combined.extend(archive_1);
        combined.extend(audius_1);
        combined.extend(audius_2);

        if combined.is_empty() {
            if let Some(q3) = candidate_queries.get(2) {
                combined = self.search_audius(q3).await.unwrap_or_default();
            }
        }

        let match_target = if before_dash.len() >= 3 && clean_title.len() < before_dash.len() {
            before_dash
        } else {
            clean_title
        };
        let ranked = rank_and_filter_tracks_with_quality(&match_target, combined, quality);
        ranked
            .into_iter()
            .find(|t| !t.is_live && t.source != TrackSource::ItunesPreview && t.source != TrackSource::Youtube)
    }
}

fn split_dash_once(input: &str) -> Option<(&str, &str)> {
    for sep in [" – ", " — ", " - ", " -", "- "] {
        if let Some((l, r)) = input.split_once(sep) {
            let lt = l.trim();
            let rt = r.trim();
            if !lt.is_empty() && !rt.is_empty() {
                return Some((lt, rt));
            }
        }
    }
    None
}

const KNOWN_ARTISTS: &[&str] = &[
    "fourtwnty", "hindia", "fiersa besari", "nadhif basalamah", "tulus",
    "bernadya", "sal priadi", "pamungkas", "juicy luicy", "payung teduh",
    "sheila on 7", "dewa 19", "mahalini", "lyodra", "tiara andini",
    "rizky febian", "febi putri", "feby putri", "feast", "reality club",
    "efek rumah kaca", "barasuara", "danilla", "ardhito pramono", "kunto aji",
    "raisa", "isyana", "noah", "peterpan", "yovie", "kahitna", "float",
    "budi doremi", "virgoun", "last child", "for revenge", "denny caknan",
    "guyon waton", "ndarboy", "happy asmara", "ed sheeran", "adele",
    "noah kahan", "taylor swift", "billie eilish", "coldplay", "bruno mars",
    "the weeknd", "drake", "sza", "kendrick lamar", "lana del rey",
    "arctic monkeys", "radiohead", "john mayer", "keshi", "niki", "rich brian",
];

const VERSION_SUFFIX_WORDS: &[&str] = &[
    "acoustic", "akustik", "live", "cover", "remix", "slowed", "reverb",
    "sped", "speed", "remastered", "radio", "edit", "karaoke", "instrumental",
    "unplugged", "stripped", "demo", "version", "versi", "official", "audio", "video",
];

pub fn has_token(words: &[&str], targets: &[&str]) -> bool {
    targets.iter().any(|t| words.iter().any(|w| w == t))
}

pub fn has_phrase(normalized_text: &str, phrase: &str) -> bool {
    if normalized_text.is_empty() || phrase.is_empty() {
        return false;
    }
    let h = format!(" {normalized_text} ");
    let p = format!(" {phrase} ");
    h.contains(&p)
}

pub fn split_artist_credits(artist: &str) -> Vec<String> {
    let cleaned = artist
        .replace(" - Topic", "")
        .replace("- Topic", "")
        .replace("VEVO", "")
        .trim()
        .to_string();
    if cleaned.is_empty() {
        return Vec::new();
    }
    let mut normalized_sep = cleaned;
    for sep in [
        " feat. ", " Feat. ", " FEAT. ", " feat ", " Feat ", " ft. ", " Ft. ", " FT. ",
        " ft ", " Ft ", " with ", " With ", " x ", " X ", "&", ",", ";", "/",
    ] {
        normalized_sep = normalized_sep.replace(sep, "|");
    }
    normalized_sep
        .split('|')
        .map(normalize_text)
        .filter(|s| !s.is_empty())
        .collect()
}

pub fn extract_primary_artist(artist: &str) -> String {
    split_artist_credits(artist)
        .into_iter()
        .next()
        .unwrap_or_else(|| normalize_text(artist))
}

pub fn is_known_artist(candidate: &str) -> bool {
    let credits = split_artist_credits(candidate);
    credits.iter().any(|c| KNOWN_ARTISTS.contains(&c.as_str()))
}

fn is_generic_uploader_channel(artist: &str) -> bool {
    let norm = normalize_text(artist);
    let words: Vec<&str> = norm.split_whitespace().collect();
    has_token(
        &words,
        &["official", "channel", "records", "entertainment", "tv", "uploader", "reupload"],
    ) || (has_token(&words, &["music"]) && words.len() <= 3)
}

fn strip_junk_title_prefixes(raw: &str) -> String {
    let mut s = raw.trim().to_string();
    let lower = s.to_lowercase();
    for prefix in [
        "yt5s.com - ",
        "yt5s.io - ",
        "y2mate.com - ",
        "ssstik.io - ",
        "mp3juices - ",
        "savefrom.net - ",
        "snaptik - ",
    ] {
        if lower.starts_with(prefix) {
            s = s[prefix.len()..].trim().to_string();
            break;
        }
    }
    // Strip bitrate clutter like "(128 kbps)", "[320kbps]", "(192 kbps)", "[256k]"
    for rate in ["64", "96", "128", "160", "192", "256", "320"] {
        for suffix in [" kbps", "kbps", " k", "k"] {
            for (open, close) in [('(', ')'), ('[', ']')] {
                let tag = format!("{open}{rate}{suffix}{close}");
                while let Some(idx) = s.to_lowercase().find(&tag) {
                    let mut rebuilt = String::new();
                    rebuilt.push_str(&s[..idx]);
                    rebuilt.push(' ');
                    rebuilt.push_str(&s[idx + tag.len()..]);
                    s = rebuilt.split_whitespace().collect::<Vec<_>>().join(" ");
                }
            }
        }
    }
    s
}

pub fn is_junk_artist_name(artist: &str) -> bool {
    let trimmed = artist.trim();
    if trimmed.is_empty() {
        return true;
    }
    let low = trimmed.to_lowercase();
    if low.contains('@')
        || low.contains(".com")
        || low.contains(".net")
        || low.contains(".id")
        || low == "audius artist"
        || low == "unknown"
        || low == "youtube"
        || low == "various artists"
    {
        return true;
    }
    // Raw uploader handle with many digits (e.g. "quq03954", "user92831")
    let digits = trimmed.chars().filter(|c| c.is_ascii_digit()).count();
    let letters = trimmed.chars().filter(|c| c.is_ascii_alphabetic()).count();
    digits >= 4 && !trimmed.contains(' ') && letters <= digits + 4
}

pub fn sanitize_track_title_artist(raw_title: &str, raw_artist: &str) -> (String, String) {
    sanitize_title_artist_with_hint(raw_title, raw_artist, None, false)
}

pub fn sanitize_audius_title_artist(raw_title: &str, raw_uploader: &str) -> (String, String) {
    sanitize_title_artist_with_hint(raw_title, raw_uploader, None, true)
}

pub fn sanitize_title_artist_with_hint(
    raw_title: &str,
    raw_artist: &str,
    reference_artist: Option<&str>,
    is_audius_uploader: bool,
) -> (String, String) {
    let mut title = strip_junk_title_prefixes(raw_title);
    let mut artist = raw_artist
        .replace(" - Topic", "")
        .replace("- Topic", "")
        .replace("VEVO", "")
        .trim()
        .to_string();
    let clean_ref: Option<String> = reference_artist.and_then(|r| {
        let cleaned = r
            .replace(" - Topic", "")
            .replace("- Topic", "")
            .replace("VEVO", "")
            .trim()
            .to_string();
        if cleaned.is_empty() || is_junk_artist_name(&cleaned) {
            None
        } else {
            Some(cleaned)
        }
    });

    if let Some((left, right)) = split_dash_once(&title) {
        let l = left.trim();
        let r = right.trim();
        let left_is_track_num = l.chars().all(|c| c.is_ascii_digit() || c == '.');
        if !left_is_track_num && !l.is_empty() && !r.is_empty() && l.len() <= 45 {
            let r_core = r
                .split('(')
                .next()
                .unwrap_or(r)
                .split('[')
                .next()
                .unwrap_or(r)
                .trim();
            let norm_l = normalize_text(l);
            let norm_r = normalize_text(r_core);
            let norm_a = normalize_text(&artist);
            let primary_l = extract_primary_artist(l);
            let primary_r = extract_primary_artist(r_core);
            let r_low = r.to_lowercase();
            let l_low = l.to_lowercase();
            let r_has_feat = r_low.contains("feat.") || r_low.contains("ft.");
            let l_has_feat = l_low.contains("feat.") || l_low.contains("ft.");

            let mut score_artist_left: i32 = 0;
            let mut score_artist_right: i32 = 0;

            if let Some(ref cr) = clean_ref {
                let norm_ref = normalize_text(cr);
                let primary_ref = extract_primary_artist(cr);
                if norm_l == norm_ref || primary_l == primary_ref {
                    score_artist_left += 100;
                }
                if norm_r == norm_ref || primary_r == primary_ref {
                    score_artist_right += 100;
                }
            }
            if !is_junk_artist_name(&artist) && !is_generic_uploader_channel(&artist) {
                let primary_a = extract_primary_artist(&artist);
                if norm_l == norm_a || primary_l == primary_a {
                    score_artist_left += 70;
                }
                if norm_r == norm_a || primary_r == primary_a {
                    score_artist_right += 70;
                }
            }
            if r_has_feat && !l_has_feat {
                score_artist_right += 55;
            }
            if l_has_feat && !r_has_feat {
                score_artist_left += 55;
            }

            let left_known = is_known_artist(l);
            let right_known = is_known_artist(r_core);
            if left_known && !right_known {
                score_artist_left += 45;
            }
            if right_known && !left_known {
                score_artist_right += 45;
            }

            let r_words: Vec<&str> = norm_r.split_whitespace().collect();
            let r_looks_like_version_tag = !r_words.is_empty()
                && r_words.len() <= 3
                && r_words.iter().all(|w| VERSION_SUFFIX_WORDS.contains(w));
            if r_looks_like_version_tag {
                score_artist_left = -100;
                score_artist_right = -100;
            }

            let uploader_unrelated = is_audius_uploader
                && !norm_l.is_empty()
                && !norm_a.contains(&norm_l)
                && !norm_l.contains(&norm_a);
            let can_extract_fallback = is_junk_artist_name(&artist)
                || is_generic_uploader_channel(&artist)
                || uploader_unrelated;

            if score_artist_right > score_artist_left && score_artist_right >= 40 {
                let chosen_artist = clean_ref
                    .as_ref()
                    .filter(|cr| {
                        let nr = normalize_text(cr);
                        let pr = extract_primary_artist(cr);
                        norm_r == nr || primary_r == pr
                    })
                    .cloned()
                    .unwrap_or_else(|| r_core.to_string());
                title = l.to_string();
                artist = chosen_artist;
            } else if score_artist_left > score_artist_right && score_artist_left >= 40 {
                let chosen_artist = clean_ref
                    .as_ref()
                    .filter(|cr| {
                        let nr = normalize_text(cr);
                        let pr = extract_primary_artist(cr);
                        norm_l == nr || primary_l == pr
                    })
                    .cloned()
                    .unwrap_or_else(|| l.to_string());
                artist = chosen_artist;
                title = r.to_string();
            } else if can_extract_fallback && !r_looks_like_version_tag {
                if r_has_feat && !l_has_feat {
                    let new_title = l.to_string();
                    let new_artist = r_core.to_string();
                    title = new_title;
                    artist = new_artist;
                } else {
                    let new_artist = l.to_string();
                    let new_title = r.to_string();
                    artist = new_artist;
                    title = new_title;
                }
            }
        }
    }

    if is_junk_artist_name(&artist) {
        artist = clean_ref.unwrap_or_else(|| "Artis".to_string());
    }
    (title, artist)
}

fn extract_cover_original_artist(raw_title: &str) -> Option<String> {
    // Detect "(The Goo Goo Dolls cover)", "[Coldplay Cover]", "(Cover by ...)" -> extract original artist
    let mut start_idx: Option<usize> = None;
    for (i, ch) in raw_title.char_indices() {
        if ch == '(' || ch == '[' {
            start_idx = Some(i + 1);
        } else if (ch == ')' || ch == ']') && start_idx.is_some() {
            let s = start_idx.take().unwrap();
            let inside = raw_title[s..i].trim();
            let low = inside.to_lowercase();
            if low.ends_with(" cover") {
                let candidate = inside[..inside.len() - " cover".len()].trim();
                if candidate.len() >= 2 && !candidate.to_lowercase().starts_with("by ") {
                    return Some(candidate.to_string());
                }
            }
        }
    }
    None
}

pub fn clean_title_for_lyrics(raw_title: &str, raw_artist: &str) -> (String, String) {
    // Strip junk prefixes and cut after pipe '|' (common in YouTube mix/video titles)
    let cleaned_prefix = strip_junk_title_prefixes(raw_title);
    let before_pipe = cleaned_prefix.split('|').next().unwrap_or(&cleaned_prefix).trim();
    let cover_orig_artist = extract_cover_original_artist(before_pipe);

    // Remove (...) and [...] bracketed tags
    let mut stripped = String::with_capacity(before_pipe.len());
    let mut paren_depth: i32 = 0;
    let mut bracket_depth: i32 = 0;
    for ch in before_pipe.chars() {
        match ch {
            '(' => paren_depth += 1,
            ')' => paren_depth = (paren_depth - 1).max(0),
            '[' => bracket_depth += 1,
            ']' => bracket_depth = (bracket_depth - 1).max(0),
            _ if paren_depth == 0 && bracket_depth == 0 => stripped.push(ch),
            _ => {}
        }
    }

    let mut working_title = stripped.trim().to_string();
    let mut working_artist = raw_artist
        .replace("- Topic", "")
        .replace("VEVO", "")
        .trim()
        .to_string();

    // Split "Artist - Song Title" / "Artist – Song Title" if present
    if let Some((left, right)) = split_dash_once(&working_title) {
        let l = left.trim();
        let r = right.trim();
        if !l.is_empty() && !r.is_empty() && l.len() <= 45 {
            let norm_a = normalize_text(&working_artist);
            let norm_l = normalize_text(l);
            if working_artist.is_empty()
                || is_junk_artist_name(&working_artist)
                || norm_a.contains(&norm_l)
                || (!norm_l.is_empty() && !norm_l.contains(&norm_a))
                || working_artist.to_lowercase().contains("official")
                || working_artist.to_lowercase().contains("channel")
                || working_artist.to_lowercase().contains("music")
            {
                working_artist = l.to_string();
            }
            working_title = r.to_string();
        }
    }

    const NOISE: &[&str] = &[
        "official",
        "music",
        "video",
        "mv",
        "lyric",
        "lyrics",
        "lirik",
        "terjemahan",
        "audio",
        "visualizer",
        "hd",
        "4k",
        "remastered",
    ];
    let cleaned_words: Vec<&str> = working_title
        .split_whitespace()
        .filter(|w| {
            let low = w
                .trim_matches(|c: char| !c.is_alphanumeric())
                .to_lowercase();
            !low.is_empty() && !NOISE.contains(&low.as_str())
        })
        .collect();

    let final_title = if cleaned_words.is_empty() {
        working_title
    } else {
        cleaned_words.join(" ")
    };

    let final_artist = cover_orig_artist.unwrap_or(working_artist);
    (final_title.trim().to_string(), final_artist)
}

pub fn normalize_text(input: &str) -> String {
    let mut out = String::with_capacity(input.len());
    let mut prev_space = true;
    for ch in input.chars() {
        if ch.is_alphanumeric() {
            for lc in ch.to_lowercase() {
                out.push(lc);
            }
            prev_space = false;
        } else if !prev_space {
            out.push(' ');
            prev_space = true;
        }
    }
    out.trim().to_string()
}

pub fn tokenize_query(query: &str) -> Vec<String> {
    let norm = normalize_text(query);
    let raw: Vec<String> = norm.split_whitespace().map(|s| s.to_string()).collect();
    let meaningful: Vec<String> = raw.iter().filter(|t| t.len() >= 2).cloned().collect();
    if meaningful.is_empty() {
        raw
    } else {
        meaningful
    }
}

fn is_year_token(tok: &str) -> bool {
    tok.len() == 4 && tok.starts_with("20") && tok.chars().all(|c| c.is_ascii_digit())
}

pub fn is_compilation_query(tokens: &[String]) -> bool {
    const KEYWORDS: &[&str] = &[
        "dj",
        "tiktok",
        "spotify",
        "hits",
        "viral",
        "mix",
        "megamix",
        "mashup",
        "nonstop",
        "playlist",
        "kumpulan",
        "compilation",
        "chart",
        "top",
        "terbaru",
        "full",
        "album",
        "remix",
    ];
    tokens
        .iter()
        .any(|t| KEYWORDS.contains(&t.as_str()) || is_year_token(t))
}

pub fn extract_year(raw: Option<&str>) -> Option<u16> {
    let s = raw?;
    if s.len() >= 4 {
        if let Ok(y) = s[..4].parse::<u16>() {
            if (2000..=2100).contains(&y) {
                return Some(y);
            }
        }
    }
    None
}

pub fn parse_iso8601_duration_ms(iso: &str) -> Option<u64> {
    let s = iso.strip_prefix("PT")?;
    let mut num = String::new();
    let mut total_secs: u64 = 0;
    for ch in s.chars() {
        if ch.is_ascii_digit() {
            num.push(ch);
        } else {
            let val: u64 = num.parse().ok()?;
            num.clear();
            match ch {
                'H' => total_secs += val * 3600,
                'M' => total_secs += val * 60,
                'S' => total_secs += val,
                _ => {}
            }
        }
    }
    Some(total_secs * 1000)
}

pub fn classify_recording_kind(
    title: &str,
    artist: &str,
    duration_ms: Option<u64>,
    is_playlist: bool,
    is_preview: bool,
    explicit_category: Option<&str>,
) -> RecordingKind {
    if is_playlist {
        return RecordingKind::Playlist;
    }
    if is_preview {
        return RecordingKind::Preview;
    }
    let explicit_norm = normalize_text(explicit_category.unwrap_or(""));
    match explicit_norm.as_str() {
        "playlist" => return RecordingKind::Playlist,
        "cuplikan 30 dtk" | "preview" => return RecordingKind::Preview,
        "mix panjang" | "long mix" => return RecordingKind::LongMix,
        _ => {}
    }

    let title_lc = normalize_text(title);
    let artist_lc = normalize_text(artist);
    let words: Vec<&str> = title_lc.split_whitespace().collect();
    let artist_words: Vec<&str> = artist_lc.split_whitespace().collect();

    let has_explicit_compilation = has_token(
        &words,
        &["megamix", "nonstop", "compilation", "mashup", "kumpulan", "playlist", "mixtape"],
    ) || has_phrase(&title_lc, "1 jam")
        || has_phrase(&title_lc, "1 hour")
        || has_phrase(&title_lc, "non stop")
        || has_phrase(&title_lc, "full album")
        || (has_phrase(&title_lc, "dj set") && duration_ms.map_or(true, |d| d >= 480_000))
        || (has_phrase(&title_lc, "live set") && duration_ms.map_or(true, |d| d >= 480_000));

    let has_long_mix_token_with_dur = has_token(&words, &["mix"])
        && (duration_ms.is_some_and(|d| d >= 480_000)
            || has_token(&words, &["full", "hits", "viral", "terbaru", "2025", "2026"]));

    if has_explicit_compilation || has_long_mix_token_with_dur {
        return RecordingKind::LongMix;
    }

    if matches!(explicit_norm.as_str(), "remix dj" | "remix" | "dj") {
        return RecordingKind::Remix;
    }

    if has_token(
        &words,
        &[
            "remix", "remixed", "dj", "jedag", "jedug", "breakbeat", "funkot",
            "koplo", "slowed", "reverb", "nightcore", "bootleg", "flip",
        ],
    ) || has_token(&artist_words, &["dj"])
        || has_phrase(&title_lc, "speed up")
        || has_phrase(&title_lc, "sped up")
        || has_phrase(&title_lc, "full bass")
    {
        return RecordingKind::Remix;
    }

    if has_token(&words, &["cover", "karaoke"]) {
        return RecordingKind::Cover;
    }
    if has_token(&words, &["live", "unplugged"]) {
        return RecordingKind::Live;
    }
    if has_token(&words, &["acoustic", "akustik", "instrumental"]) {
        return RecordingKind::Acoustic;
    }

    if title_lc.is_empty() && artist_lc.is_empty() {
        return RecordingKind::Unknown;
    }
    RecordingKind::Original
}

pub fn classify_track_kind(
    title: &str,
    artist: &str,
    duration_ms: Option<u64>,
    is_playlist: bool,
) -> String {
    classify_recording_kind(title, artist, duration_ms, is_playlist, false, None)
        .display_label()
        .to_string()
}

pub fn compute_work_key(title: &str, artist: &str) -> String {
    let stripped = strip_junk_title_prefixes(title);
    let before_pipe = stripped.split('|').next().unwrap_or(&stripped).trim();
    let cover_orig_artist = extract_cover_original_artist(before_pipe);

    let mut no_brackets = String::with_capacity(before_pipe.len());
    let mut p_depth: i32 = 0;
    let mut b_depth: i32 = 0;
    for ch in before_pipe.chars() {
        match ch {
            '(' => p_depth += 1,
            ')' => p_depth = (p_depth - 1).max(0),
            '[' => b_depth += 1,
            ']' => b_depth = (b_depth - 1).max(0),
            _ if p_depth == 0 && b_depth == 0 => no_brackets.push(ch),
            _ => {}
        }
    }
    let mut core = no_brackets.trim().to_string();
    if let Some((l, r)) = split_dash_once(&core) {
        let r_norm = normalize_text(r);
        let r_words: Vec<&str> = r_norm.split_whitespace().collect();
        if !r_words.is_empty() && r_words.iter().all(|w| VERSION_SUFFIX_WORDS.contains(w)) {
            core = l.trim().to_string();
        }
    }
    const NOISE: &[&str] = &[
        "official", "music", "video", "mv", "lyric", "lyrics", "lirik",
        "terjemahan", "audio", "visualizer", "hd", "4k", "remastered",
    ];
    let norm_core = normalize_text(&core);
    let all_words: Vec<&str> = norm_core.split_whitespace().collect();
    let kept: Vec<&str> = all_words
        .iter()
        .copied()
        .filter(|w| !NOISE.contains(w))
        .collect();
    let norm_title = if kept.is_empty() {
        all_words.join(" ")
    } else {
        kept.join(" ")
    };
    let primary_artist = extract_primary_artist(cover_orig_artist.as_deref().unwrap_or(artist));
    if norm_title.is_empty() {
        String::new()
    } else if primary_artist.is_empty() || primary_artist == "artis" || primary_artist == "unknown" {
        norm_title
    } else {
        format!("{norm_title}::{primary_artist}")
    }
}

pub fn compute_recording_key(track: &TrackItem) -> String {
    let (clean_t, _) = clean_title_for_lyrics(&track.title, &track.artist);
    let mut norm_title = normalize_text(&clean_t);
    if norm_title.is_empty() {
        norm_title = normalize_text(&track.title);
    }
    let primary_artist = extract_primary_artist(&track.artist);
    let kind = if track.recording_kind != RecordingKind::Unknown {
        track.recording_kind
    } else {
        classify_recording_kind(
            &track.title,
            &track.artist,
            track.duration_ms,
            track.stream_url.starts_with("playlist:"),
            track.source == TrackSource::ItunesPreview,
            track.category.as_deref(),
        )
    };
    let dur_bucket = track.duration_ms.unwrap_or(0) / 10_000;
    format!("{norm_title}::{primary_artist}::{kind:?}::{dur_bucket}")
}

fn contains_word(haystack_words: &[&str], token: &str) -> bool {
    haystack_words.iter().any(|w| *w == token)
}

fn contains_phrase_words(haystack: &str, phrase: &str) -> bool {
    let h = format!(" {haystack} ");
    let p = format!(" {phrase} ");
    h.contains(&p)
}

pub fn score_track_relevance(query: &str, track: &TrackItem) -> Option<i32> {
    score_track_relevance_with_quality(query, track, "max")
}

pub fn score_track_relevance_with_quality(
    query: &str,
    track: &TrackItem,
    preferred_quality: &str,
) -> Option<i32> {
    let quality = crate::models::normalize_audio_quality(preferred_quality);
    let tokens = tokenize_query(query);
    if tokens.is_empty() {
        return Some(1);
    }

    let compilation = is_compilation_query(&tokens);
    let norm_query = normalize_text(query);
    let title_norm = normalize_text(&track.title);
    let artist_norm = normalize_text(&track.artist);
    let album_norm = track.album.as_deref().map(normalize_text).unwrap_or_default();

    let title_words: Vec<&str> = title_norm.split_whitespace().collect();
    let artist_words: Vec<&str> = artist_norm.split_whitespace().collect();
    let album_words: Vec<&str> = album_norm.split_whitespace().collect();

    let mut score: i32 = 0;
    let mut matched_tokens: usize = 0;
    let mut matched_topic_tokens: usize = 0;

    if !norm_query.is_empty() {
        if title_norm == norm_query {
            score += 260;
        } else if contains_phrase_words(&title_norm, &norm_query) {
            score += 170;
        } else if title_norm.contains(&norm_query) {
            score += 70;
        }
        if artist_norm == norm_query {
            score += 170;
        } else if contains_phrase_words(&artist_norm, &norm_query) {
            score += 110;
        }
    }

    let topic_tokens: Vec<&String> = tokens
        .iter()
        .filter(|t| !is_year_token(t) && t.as_str() != "spotify")
        .collect();

    for tok in &tokens {
        let mut hit = false;
        if contains_word(&title_words, tok) {
            score += 55;
            hit = true;
        } else if title_norm.contains(tok) {
            score += 24;
            hit = true;
        }

        if contains_word(&artist_words, tok) {
            score += 42;
            hit = true;
        } else if artist_norm.contains(tok) {
            score += 18;
            hit = true;
        }

        if !hit && (track.source == TrackSource::RadioFlac || compilation) {
            if contains_word(&album_words, tok) || album_norm.contains(tok) {
                score += 20;
                hit = true;
            }
        }

        if hit {
            matched_tokens += 1;
            if !is_year_token(tok) {
                matched_topic_tokens += 1;
            }
        }
    }

    if compilation {
        if !topic_tokens.is_empty() && matched_topic_tokens == 0 {
            return None;
        }
        if matched_tokens == 0 {
            return None;
        }
        // Boost long mixes, playlists & matching latest years
        let kind = track.category.as_deref().unwrap_or("Original");
        match kind {
            "Playlist" => score += 160,
            "Mix Panjang" => score += 130,
            "Remix / DJ" => score += 60,
            _ => {}
        }
        if let Some(dur) = track.duration_ms {
            if dur >= 1_200_000 {
                score += 110; // 20+ mins
            } else if dur >= 480_000 {
                score += 75; // 8+ mins
            } else if dur >= 240_000 {
                score += 30;
            }
        }
        if let Some(ry) = track.release_year {
            if tokens.iter().any(|t| t == &ry.to_string()) {
                score += 150;
            } else if ry >= 2026 {
                score += 90;
            } else if ry == 2025 {
                score += 45;
            }
        }
        if track.source == TrackSource::ItunesPreview {
            score -= 80;
        }
    } else {
        let min_needed = if tokens.len() <= 1 {
            1
        } else {
            (tokens.len() + 1) / 2
        };
        if matched_tokens < min_needed {
            return None;
        }
        if matched_tokens == tokens.len() {
            score += 100;
        }

        // Explicit version searches (cover/live/acoustic/remix) surface the requested version first
        let tok_refs: Vec<&str> = tokens.iter().map(|s| s.as_str()).collect();
        let wants_cover = has_token(&tok_refs, &["cover", "karaoke"]);
        let wants_live = has_token(&tok_refs, &["live", "unplugged"]);
        let wants_acoustic = has_token(&tok_refs, &["acoustic", "akustik"]);
        let wants_remix = has_token(&tok_refs, &["remix", "dj", "slowed", "reverb", "koplo"]);
        let track_kind = if track.recording_kind != RecordingKind::Unknown {
            track.recording_kind
        } else {
            classify_recording_kind(
                &track.title,
                &track.artist,
                track.duration_ms,
                track.stream_url.starts_with("playlist:"),
                track.source == TrackSource::ItunesPreview,
                track.category.as_deref(),
            )
        };
        if wants_cover && track_kind == RecordingKind::Cover {
            score += 145;
        } else if wants_live && track_kind == RecordingKind::Live {
            score += 145;
        } else if wants_acoustic && track_kind == RecordingKind::Acoustic {
            score += 145;
        } else if wants_remix && track_kind == RecordingKind::Remix {
            score += 145;
        } else {
            let kind = track.category.as_deref().unwrap_or("Original");
            score += match kind {
                "Original" => 125,
                "Cover / Versi" => 55,
                "Remix / DJ" => 35,
                "Mix Panjang" => 15,
                "Playlist" => 20,
                "Cuplikan 30 dtk" => -20,
                _ => 0,
            };
        }

        let is_flac_file = track.file_ext.as_deref() == Some("flac")
            || track.format_label.to_lowercase().contains("flac");
        score += match quality {
            "max" => match track.source {
                TrackSource::Offline => 125,
                TrackSource::ArchiveFlac => if is_flac_file { 120 } else { 90 },
                TrackSource::Audius => 96,
                TrackSource::Youtube => 35,
                TrackSource::RadioFlac => 12,
                TrackSource::ItunesPreview => -220,
            },
            "high" => match track.source {
                TrackSource::Offline => 125,
                TrackSource::Audius => 110,
                TrackSource::ArchiveFlac => 94,
                TrackSource::Youtube => 40,
                TrackSource::RadioFlac => 8,
                TrackSource::ItunesPreview => -220,
            },
            _ => match track.source {
                TrackSource::Offline => 125,
                TrackSource::Audius => 100,
                TrackSource::ArchiveFlac => if is_flac_file { 45 } else { 85 },
                TrackSource::Youtube => 55,
                TrackSource::RadioFlac => 5,
                TrackSource::ItunesPreview => -220,
            },
        };
    }

    Some(score)
}

fn dedup_tracks(tracks: Vec<TrackItem>) -> Vec<TrackItem> {
    let mut seen = HashSet::new();
    tracks
        .into_iter()
        .filter(|t| {
            let key = format!(
                "{}::{}::{:?}",
                normalize_text(&t.title),
                normalize_text(&t.artist),
                t.source
            );
            seen.insert(key)
        })
        .collect()
}

pub fn rank_and_filter_tracks(query: &str, tracks: Vec<TrackItem>) -> Vec<TrackItem> {
    rank_and_filter_tracks_with_quality(query, tracks, "max")
}

pub fn rank_and_filter_tracks_with_quality(
    query: &str,
    tracks: Vec<TrackItem>,
    preferred_quality: &str,
) -> Vec<TrackItem> {
    let normalized: Vec<TrackItem> = tracks
        .into_iter()
        .map(|mut t| {
            if t.source == TrackSource::ItunesPreview {
                t.category = Some("Cuplikan 30 dtk".to_string());
                t.format_label = "Cuplikan 30 dtk".to_string();
                t.recording_kind = RecordingKind::Preview;
            }
            t
        })
        .collect();
    let mut scored: Vec<(i32, TrackItem)> = normalized
        .into_iter()
        .filter_map(|t| {
            score_track_relevance_with_quality(query, &t, preferred_quality).map(|s| (s, t))
        })
        .collect();
    // Full-length tracks ALWAYS rank above 30-second previews!
    scored.sort_by(|a, b| {
        let a_full = a.1.source != TrackSource::ItunesPreview && a.1.recording_kind != RecordingKind::Preview;
        let b_full = b.1.source != TrackSource::ItunesPreview && b.1.recording_kind != RecordingKind::Preview;
        b_full.cmp(&a_full).then_with(|| b.0.cmp(&a.0))
    });
    // Group duplicate uploads within each source AFTER relevance filtering
    let mut grouped: Vec<TrackItem> = Vec::new();
    let mut key_to_idx: HashMap<String, usize> = HashMap::new();
    for (_, t) in scored {
        let rec_key = format!("{}::{:?}", compute_recording_key(&t), t.source);
        if let Some(&idx) = key_to_idx.get(&rec_key) {
            if grouped[idx].id != t.id && !grouped[idx].alternate_source_ids.contains(&t.id) {
                grouped[idx].alternate_source_ids.push(t.id);
            }
        } else {
            key_to_idx.insert(rec_key, grouped.len());
            grouped.push(t);
            if grouped.len() >= 30 {
                break;
            }
        }
    }
    grouped
}

fn pick_healthy_audius_artwork(artwork_obj: &Value) -> Option<String> {
    let raw = artwork_obj["480x480"]
        .as_str()
        .or_else(|| artwork_obj["1000x1000"].as_str())
        .or_else(|| artwork_obj["150x150"].as_str())
        .filter(|s| s.starts_with("http"))?;

    // Known dead/flaky Audius creator nodes that timeout -> transparently rewrite to healthy mirror
    let is_flaky = raw.contains("theblueprint.xyz") || raw.contains("audius-content-");
    if is_flaky {
        if let Some(mirrors) = artwork_obj["mirrors"].as_array() {
            if let Some(path_idx) = raw.find("/content/") {
                let suffix = &raw[path_idx..];
                if let Some(healthy_mirror) = mirrors.iter().filter_map(|m| m.as_str()).find(|m| {
                    m.starts_with("http") && !m.contains("theblueprint.xyz")
                }) {
                    return Some(format!("{}{}", healthy_mirror.trim_end_matches('/'), suffix));
                }
            }
        }
    }
    Some(raw.to_string())
}

pub fn is_low_quality_rip(raw_title: &str, raw_uploader: &str) -> bool {
    let t_low = raw_title.to_lowercase();
    let u_low = raw_uploader.to_lowercase();
    const MARKERS: [&str; 22] = [
        "yt5s.com",
        "yt5s.io",
        "y2mate.com",
        "y2mate",
        "ssstik.io",
        "ssstik",
        "mp3juices",
        "savefrom.net",
        "snaptik",
        "x2convert",
        "flvto",
        "ytmp3",
        "128 kbps",
        "128kbps",
        "96 kbps",
        "96kbps",
        "64 kbps",
        "64kbps",
        "voice memo",
        "rekaman hp",
        "fancam",
        "live cam",
    ];
    MARKERS
        .iter()
        .any(|m| t_low.contains(m) || u_low.contains(m))
}

pub fn parse_audius_response(json: &Value, host: &str) -> Vec<TrackItem> {
    let base = host.trim_end_matches('/');
    let mut scored: Vec<(i32, TrackItem)> = json["data"]
        .as_array()
        .map(|items| {
            items
                .iter()
                .filter_map(|t| {
                    let id = t["id"].as_str()?;
                    if t["is_unlisted"].as_bool().unwrap_or(false) {
                        return None;
                    }
                    if t.get("is_streamable")
                        .and_then(|v| v.as_bool())
                        .is_some_and(|ok| !ok)
                    {
                        return None;
                    }
                    let raw_title = t["title"].as_str().unwrap_or("Untitled");
                    let raw_artist = t["user"]["name"].as_str().unwrap_or("Audius Artist");
                    if is_low_quality_rip(raw_title, raw_artist) {
                        return None;
                    }
                    let (title, artist) = sanitize_audius_title_artist(raw_title, raw_artist);
                    let duration_secs = t["duration"].as_u64();
                    if duration_secs.is_some_and(|s| s < 30) {
                        return None;
                    }
                    let duration_ms = duration_secs.map(|s| s * 1000);
                    let artwork = pick_healthy_audius_artwork(&t["artwork"]);
                    let is_downloadable = t["is_downloadable"].as_bool().unwrap_or(false)
                        || t["download"]["is_downloadable"].as_bool().unwrap_or(false);

                    // Audio & credibility quality score (0..100)
                    let is_verified = t["user"]["is_verified"].as_bool().unwrap_or(false);
                    let play_count = t["play_count"].as_i64().unwrap_or(-1);
                    let fav_count = t["favorite_count"].as_i64().unwrap_or(0);
                    let repost_count = t["repost_count"].as_i64().unwrap_or(0);
                    let follower_count = t["user"]["follower_count"].as_i64().unwrap_or(0);

                    let mut q_score: i32 = 50;
                    if is_verified {
                        q_score += 22;
                    }
                    if play_count >= 0 {
                        q_score += if play_count >= 50_000 {
                            18
                        } else if play_count >= 5_000 {
                            12
                        } else if play_count >= 500 {
                            6
                        } else if play_count >= 50 {
                            2
                        } else if play_count < 10 && !is_verified {
                            -20
                        } else {
                            -6
                        };
                    }
                    if fav_count >= 1_000 {
                        q_score += 10;
                    } else if fav_count >= 100 {
                        q_score += 6;
                    } else if fav_count >= 10 {
                        q_score += 3;
                    }
                    if repost_count >= 100 {
                        q_score += 5;
                    } else if repost_count >= 10 {
                        q_score += 2;
                    }
                    if follower_count >= 10_000 {
                        q_score += 8;
                    } else if follower_count >= 500 {
                        q_score += 4;
                    }
                    q_score += if artwork.is_some() { 6 } else { -12 };
                    if is_downloadable {
                        q_score += 4;
                    }
                    if let Some(secs) = duration_secs {
                        if (90..=480).contains(&secs) {
                            q_score += 5;
                        } else if secs < 60 {
                            q_score -= 18;
                        }
                    }
                    if is_junk_artist_name(&artist) {
                        q_score -= 24;
                    }
                    q_score = q_score.clamp(0, 100);
                    if q_score < 28 {
                        return None;
                    }

                    let stream_url = format!("{base}/v1/tracks/{id}/stream?app_name=ENWave");
                    let download_url = if is_downloadable {
                        Some(format!("{base}/v1/tracks/{id}/download?app_name=ENWave"))
                    } else {
                        None
                    };
                    let release_year = extract_year(
                        t["release_date"]
                            .as_str()
                            .or_else(|| t["created_at"].as_str()),
                    );
                    let rec_kind = classify_recording_kind(&title, &artist, duration_ms, false, false, None);
                    let kind = rec_kind.display_label().to_string();
                    let work_key = compute_work_key(&title, &artist);
                    let format_label = if rec_kind == RecordingKind::LongMix {
                        "Audius · Mix".to_string()
                    } else if is_verified {
                        "Audius · Terverifikasi".to_string()
                    } else if is_downloadable {
                        "Audius · Unduh".to_string()
                    } else {
                        "Streaming".to_string()
                    };

                    Some((
                        q_score,
                        TrackItem {
                            id: format!("audius:{id}"),
                            source: TrackSource::Audius,
                            title,
                            artist,
                            album: t["mood"].as_str().map(|m| format!("Audius • {m}")),
                            artwork_url: artwork,
                            stream_url,
                            download_url,
                            can_download: is_downloadable,
                            format_label,
                            duration_ms,
                            is_live: false,
                            file_ext: Some("mp3".to_string()),
                            category: Some(kind),
                            release_year,
                            raw_title: Some(raw_title.to_string()),
                            raw_uploader: Some(raw_artist.to_string()),
                            source_id: Some(id.to_string()),
                            recording_kind: rec_kind,
                            region: TrackRegion::Unknown,
                            work_key: (!work_key.is_empty()).then_some(work_key),
                            credibility_score: Some(q_score),
                            ..Default::default()
                        },
                    ))
                })
                .collect()
        })
        .unwrap_or_default();
    scored.sort_by(|a, b| b.0.cmp(&a.0));
    scored.into_iter().map(|(_, item)| item).collect()
}

pub fn parse_archive_metadata(
    identifier: &str,
    fallback_title: &str,
    fallback_artist: &str,
    meta: &Value,
    query: &str,
) -> Vec<TrackItem> {
    let files = match meta["files"].as_array() {
        Some(f) => f,
        None => return Vec::new(),
    };
    let artist = meta["metadata"]["creator"]
        .as_str()
        .or_else(|| meta["metadata"]["artist"].as_str())
        .unwrap_or(fallback_artist)
        .to_string();
    let album = meta["metadata"]["title"]
        .as_str()
        .unwrap_or(fallback_title)
        .to_string();
    let release_year = extract_year(meta["metadata"]["date"].as_str());
    let artwork_url = Some(format!("https://archive.org/services/img/{identifier}"));

    let mut candidates = Vec::new();
    for f in files {
        let name = match f["name"].as_str() {
            Some(n) => n,
            None => continue,
        };
        let lower = name.to_lowercase();
        let format = f["format"].as_str().unwrap_or("");
        let is_flac = lower.ends_with(".flac") || format.eq_ignore_ascii_case("Flac");
        let is_mp3 = lower.ends_with(".mp3") || format.eq_ignore_ascii_case("VBR MP3");
        if !is_flac && !(is_mp3 && !query.trim().is_empty()) {
            continue;
        }
        let bitrate_kbps = f["bitrate"]
            .as_str()
            .and_then(|s| s.parse::<f64>().ok())
            .map(|b| b as u32);
        if !is_flac && bitrate_kbps.is_some_and(|b| b > 0 && b < 160) {
            continue;
        }
        let ext = if is_flac { "flac" } else { "mp3" };
        let title = f["title"]
            .as_str()
            .filter(|s| !s.trim().is_empty())
            .map(|s| s.to_string())
            .unwrap_or_else(|| {
                name.rsplit('/')
                    .next()
                    .unwrap_or(name)
                    .trim_end_matches(".flac")
                    .trim_end_matches(".mp3")
                    .replace('_', " ")
            });
        let encoded_name = name
            .split('/')
            .map(urlencoding::encode)
            .collect::<Vec<_>>()
            .join("/");
        let direct_url = format!("https://archive.org/download/{identifier}/{encoded_name}");
        let duration_ms = f["length"]
            .as_str()
            .and_then(|s| s.parse::<f64>().ok())
            .map(|secs| (secs * 1000.0) as u64);
        let rec_kind = classify_recording_kind(&title, &artist, duration_ms, false, false, None);
        let kind = rec_kind.display_label().to_string();
        let work_key = compute_work_key(&title, &artist);

        candidates.push(TrackItem {
            id: format!("archive:{identifier}/{name}"),
            source: TrackSource::ArchiveFlac,
            title: title.clone(),
            artist: artist.clone(),
            album: Some(album.clone()),
            artwork_url: artwork_url.clone(),
            stream_url: direct_url.clone(),
            download_url: Some(direct_url),
            can_download: true,
            format_label: if is_flac {
                "FLAC Lossless".to_string()
            } else if let Some(b) = bitrate_kbps {
                format!("MP3 {b} kbps")
            } else {
                "Archive MP3".to_string()
            },
            duration_ms,
            is_live: false,
            file_ext: Some(ext.to_string()),
            category: Some(kind),
            release_year,
            raw_title: Some(title),
            raw_uploader: Some(artist.clone()),
            source_id: Some(format!("{identifier}/{name}")),
            recording_kind: rec_kind,
            region: TrackRegion::Unknown,
            work_key: (!work_key.is_empty()).then_some(work_key),
            verified_bitrate_kbps: bitrate_kbps,
            verified_codec: Some(if is_flac { "FLAC".to_string() } else { "MP3".to_string() }),
            ..Default::default()
        });
    }

    if query.trim().is_empty() {
        return candidates
            .into_iter()
            .filter(|t| t.file_ext.as_deref() == Some("flac"))
            .take(3)
            .collect();
    }

    let mut matched: Vec<(i32, TrackItem)> = candidates
        .into_iter()
        .filter_map(|t| score_track_relevance(query, &t).map(|s| (s, t)))
        .collect();
    matched.sort_by(|a, b| b.0.cmp(&a.0));
    matched.into_iter().take(3).map(|(_, t)| t).collect()
}

pub fn parse_itunes_response(json: &Value) -> Vec<TrackItem> {
    json["results"]
        .as_array()
        .map(|items| {
            items
                .iter()
                .filter_map(|t| {
                    let track_id = t["trackId"].as_u64()?;
                    let preview_url = t["previewUrl"]
                        .as_str()
                        .filter(|s| s.starts_with("http"))?
                        .to_string();
                    let title = t["trackName"].as_str().unwrap_or("Untitled").to_string();
                    let artist = t["artistName"].as_str().unwrap_or("Artist").to_string();
                    let album = t["collectionName"].as_str().map(|s| s.to_string());
                    let artwork = t["artworkUrl100"]
                        .as_str()
                        .map(|u| u.replace("100x100bb", "600x600bb"));
                    let release_year = extract_year(t["releaseDate"].as_str());
                    let work_key = compute_work_key(&title, &artist);

                    Some(TrackItem {
                        id: format!("itunes:{track_id}"),
                        source: TrackSource::ItunesPreview,
                        title: title.clone(),
                        artist: artist.clone(),
                        album,
                        artwork_url: artwork,
                        stream_url: preview_url,
                        download_url: None,
                        can_download: false,
                        format_label: "Cuplikan 30 dtk".to_string(),
                        duration_ms: Some(30_000),
                        is_live: false,
                        file_ext: Some("m4a".to_string()),
                        category: Some("Cuplikan 30 dtk".to_string()),
                        release_year,
                        raw_title: Some(title),
                        raw_uploader: Some(artist),
                        source_id: Some(track_id.to_string()),
                        recording_kind: RecordingKind::Preview,
                        region: TrackRegion::Unknown,
                        work_key: (!work_key.is_empty()).then_some(work_key),
                        ..Default::default()
                    })
                })
                .collect()
        })
        .unwrap_or_default()
}

pub fn parse_radio_stations(json: &Value) -> Vec<TrackItem> {
    json.as_array()
        .map(|stations| {
            stations
                .iter()
                .filter_map(|st| {
                    let uuid = st["stationuuid"].as_str()?;
                    let name = st["name"].as_str()?.trim();
                    let url = st["url_resolved"]
                        .as_str()
                        .filter(|s| !s.trim().is_empty())
                        .or_else(|| st["url"].as_str())?;
                    if !url.starts_with("http") {
                        return None;
                    }
                    let codec = st["codec"].as_str().unwrap_or("AUDIO").to_uppercase();
                    let bitrate = st["bitrate"].as_u64().unwrap_or(0);
                    let format_label = if codec == "FLAC" {
                        "Live FLAC Lossless".to_string()
                    } else if bitrate > 0 {
                        format!("Live {codec} {bitrate}kbps")
                    } else {
                        format!("Live {codec}")
                    };
                    let tags = st["tags"].as_str().unwrap_or("Hi-Fi Radio").to_string();
                    let favicon = st["favicon"]
                        .as_str()
                        .filter(|s| s.starts_with("http"))
                        .map(|s| s.to_string());

                    Some(TrackItem {
                        id: format!("radio:{uuid}"),
                        source: TrackSource::RadioFlac,
                        title: name.to_string(),
                        artist: st["country"].as_str().unwrap_or("Global Radio").to_string(),
                        album: Some(tags),
                        artwork_url: favicon,
                        stream_url: url.to_string(),
                        download_url: None,
                        can_download: false,
                        format_label,
                        duration_ms: None,
                        is_live: true,
                        file_ext: None,
                        category: Some("Live Radio".to_string()),
                        release_year: None,
                        source_id: Some(uuid.to_string()),
                        verified_bitrate_kbps: (bitrate > 0).then_some(bitrate as u32),
                        verified_codec: Some(codec),
                        ..Default::default()
                    })
                })
                .collect()
        })
        .unwrap_or_default()
}

fn decode_html_entities(s: &str) -> String {
    s.replace("&amp;", "&")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&apos;", "'")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
}

pub fn parse_youtube_search(json: &Value) -> Vec<TrackItem> {
    json["items"]
        .as_array()
        .map(|items| {
            items
                .iter()
                .filter_map(|item| {
                    let snippet = &item["snippet"];
                    let raw_title = decode_html_entities(
                        snippet["title"].as_str().unwrap_or("YouTube Track"),
                    );
                    let raw_channel = decode_html_entities(
                        snippet["channelTitle"].as_str().unwrap_or("YouTube"),
                    );
                    let (title, channel) = sanitize_track_title_artist(&raw_title, &raw_channel);
                    let thumb = snippet["thumbnails"]["maxres"]["url"]
                        .as_str()
                        .or_else(|| snippet["thumbnails"]["medium"]["url"].as_str())
                        .or_else(|| snippet["thumbnails"]["high"]["url"].as_str())
                        .or_else(|| snippet["thumbnails"]["default"]["url"].as_str())
                        .map(|s| s.to_string());
                    let release_year = extract_year(snippet["publishedAt"].as_str());

                    if let Some(video_id) = item["id"]["videoId"].as_str() {
                        let rec_kind = classify_recording_kind(&title, &channel, None, false, false, None);
                        let kind = rec_kind.display_label().to_string();
                        let work_key = compute_work_key(&title, &channel);
                        Some(TrackItem {
                            id: format!("youtube:{video_id}"),
                            source: TrackSource::Youtube,
                            title,
                            artist: channel,
                            album: Some("YouTube Official".to_string()),
                            artwork_url: thumb,
                            stream_url: video_id.to_string(),
                            download_url: None,
                            can_download: false,
                            format_label: "YouTube".to_string(),
                            duration_ms: None,
                            is_live: false,
                            file_ext: None,
                            category: Some(kind),
                            release_year,
                            raw_title: Some(raw_title),
                            raw_uploader: Some(raw_channel),
                            source_id: Some(video_id.to_string()),
                            recording_kind: rec_kind,
                            work_key: (!work_key.is_empty()).then_some(work_key),
                            ..Default::default()
                        })
                    } else if let Some(playlist_id) = item["id"]["playlistId"].as_str() {
                        Some(TrackItem {
                            id: format!("youtube:pl:{playlist_id}"),
                            source: TrackSource::Youtube,
                            title,
                            artist: channel,
                            album: Some("YouTube Playlist".to_string()),
                            artwork_url: thumb,
                            stream_url: format!("playlist:{playlist_id}"),
                            download_url: None,
                            can_download: false,
                            format_label: "YouTube Playlist".to_string(),
                            duration_ms: None,
                            is_live: false,
                            file_ext: None,
                            category: Some("Playlist".to_string()),
                            release_year,
                            raw_title: Some(raw_title),
                            raw_uploader: Some(raw_channel),
                            source_id: Some(playlist_id.to_string()),
                            recording_kind: RecordingKind::Playlist,
                            ..Default::default()
                        })
                    } else {
                        None
                    }
                })
                .collect()
        })
        .unwrap_or_default()
}

pub fn enrich_youtube_durations(tracks: &mut [TrackItem], videos_json: &Value) {
    let Some(items) = videos_json["items"].as_array() else {
        return;
    };
    let mut map: HashMap<String, (Option<u64>, Option<u16>, Option<String>)> = HashMap::new();
    for item in items {
        if let Some(vid) = item["id"].as_str() {
            let dur = item["contentDetails"]["duration"]
                .as_str()
                .and_then(parse_iso8601_duration_ms);
            let yr = extract_year(item["snippet"]["publishedAt"].as_str());
            let hd_thumb = item["snippet"]["thumbnails"]["maxres"]["url"]
                .as_str()
                .or_else(|| item["snippet"]["thumbnails"]["standard"]["url"].as_str())
                .or_else(|| item["snippet"]["thumbnails"]["medium"]["url"].as_str())
                .map(|s| s.to_string());
            map.insert(vid.to_string(), (dur, yr, hd_thumb));
        }
    }
    for tr in tracks.iter_mut() {
        if tr.source == TrackSource::Youtube && !tr.stream_url.starts_with("playlist:") {
            if let Some((dur, yr, hd_thumb)) = map.get(&tr.stream_url) {
                tr.duration_ms = *dur;
                if yr.is_some() {
                    tr.release_year = *yr;
                }
                if let Some(t_url) = hd_thumb {
                    tr.artwork_url = Some(t_url.clone());
                }
                let kind = classify_track_kind(&tr.title, &tr.artist, *dur, false);
                if kind == "Mix Panjang" {
                    tr.format_label = "YouTube Mix Panjang".to_string();
                }
                tr.category = Some(kind);
            }
        }
    }
}

pub fn parse_lrclib_single(json: &Value) -> Option<LyricsResult> {
    let synced = json["syncedLyrics"]
        .as_str()
        .filter(|s| !s.trim().is_empty())
        .map(|s| s.to_string());
    let plain = json["plainLyrics"]
        .as_str()
        .filter(|s| !s.trim().is_empty())
        .map(|s| s.to_string());
    if synced.is_none() && plain.is_none() {
        return None;
    }
    Some(LyricsResult {
        track_name: json["trackName"].as_str().unwrap_or_default().to_string(),
        artist_name: json["artistName"].as_str().unwrap_or_default().to_string(),
        synced_lyrics: synced,
        plain_lyrics: plain,
    })
}

fn inspect_lrc_timestamps(lrc: &str) -> (Option<u64>, usize) {
    let mut first_ms: Option<u64> = None;
    let mut non_empty_lines = 0usize;
    for raw_line in lrc.lines() {
        let trimmed = raw_line.trim();
        if !trimmed.starts_with('[') {
            continue;
        }
        let Some(close_idx) = trimmed.find(']') else {
            continue;
        };
        let tag = &trimmed[1..close_idx];
        let body = trimmed[close_idx + 1..].trim();
        let Some((mm_s, rest)) = tag.split_once(':') else {
            continue;
        };
        let Ok(mm) = mm_s.parse::<u64>() else {
            continue;
        };
        let (ss_s, frac_s) = rest.split_once('.').unwrap_or((rest, "0"));
        let Ok(ss) = ss_s.parse::<u64>() else {
            continue;
        };
        let mut frac_padded = frac_s.chars().take(3).collect::<String>();
        while frac_padded.len() < 3 {
            frac_padded.push('0');
        }
        let frac = frac_padded.parse::<u64>().unwrap_or(0);
        let ms = mm * 60_000 + ss * 1_000 + frac;
        if !body.is_empty() {
            non_empty_lines += 1;
            if first_ms.is_none() || ms < first_ms.unwrap() {
                first_ms = Some(ms);
            }
        }
    }
    (first_ms, non_empty_lines)
}

fn has_mostly_cjk_or_hangul(text: &str) -> bool {
    let mut non_ws = 0usize;
    let mut cjk = 0usize;
    for ch in text.chars() {
        if ch.is_alphabetic() {
            non_ws += 1;
            let cp = ch as u32;
            if (0x3040..=0x30FF).contains(&cp)
                || (0x4E00..=0x9FFF).contains(&cp)
                || (0xAC00..=0xD7AF).contains(&cp)
            {
                cjk += 1;
            }
        }
    }
    non_ws >= 10 && cjk * 3 >= non_ws
}

pub fn select_best_lrclib_candidate(
    candidates: &[Value],
    target_title: &str,
    target_artist: &str,
    target_dur_sec: Option<f64>,
) -> Option<LyricsResult> {
    struct ParsedCand {
        res: LyricsResult,
        dur_sec: Option<f64>,
        first_ms: Option<u64>,
        line_count: usize,
        title_match: bool,
    }

    let norm_t = normalize_text(target_title);
    let norm_a = normalize_text(target_artist);
    let artist_first = norm_a.split_whitespace().next().unwrap_or("");

    let mut parsed_list: Vec<ParsedCand> = Vec::new();
    for item in candidates {
        let Some(res) = parse_lrclib_single(item) else {
            continue;
        };
        let dur_sec = item["duration"].as_f64().filter(|&d| d > 15.0);
        let (first_ms, line_count) = res
            .synced_lyrics
            .as_deref()
            .map(inspect_lrc_timestamps)
            .unwrap_or((None, 0));
        let ct = normalize_text(&res.track_name);
        let title_match = !norm_t.is_empty()
            && (ct == norm_t || ct.contains(&norm_t) || norm_t.contains(&ct));
        parsed_list.push(ParsedCand {
            res,
            dur_sec,
            first_ms,
            line_count,
            title_match,
        });
    }

    if parsed_list.is_empty() {
        return None;
    }

    // Compute median first-lyric timestamp across title-matching synced candidates
    // so shifted outlier LRC uploads (e.g. +16s wrong intro offset) are automatically rejected!
    let mut start_samples: Vec<u64> = parsed_list
        .iter()
        .filter(|c| c.title_match && c.line_count >= 6)
        .filter_map(|c| c.first_ms)
        .collect();
    start_samples.sort_unstable();
    let median_start_ms = if start_samples.len() >= 2 {
        Some(start_samples[start_samples.len() / 2])
    } else {
        None
    };

    let mut best_idx: Option<usize> = None;
    let mut best_score: i32 = i32::MIN;

    for (idx, c) in parsed_list.iter().enumerate() {
        let mut score: i32 = 0;
        let ct = normalize_text(&c.res.track_name);
        let ca = normalize_text(&c.res.artist_name);

        if ct == norm_t {
            score += 130;
        } else if c.title_match {
            score += 75;
        } else {
            score -= 140;
        }

        if !norm_a.is_empty() && !is_junk_artist_name(target_artist) {
            if ca == norm_a || ca.contains(&norm_a) || norm_a.contains(&ca) {
                score += 95;
            } else if artist_first.len() >= 3 && ca.contains(artist_first) {
                score += 65;
            } else {
                score -= 55;
            }
        }

        // Prevent ASCII/Latin songs (e.g. "Iris") from accidentally matching unrelated Japanese/Korean/Chinese songs
        let target_is_latin = target_title.chars().all(|c| c.is_ascii() || c.is_whitespace())
            && target_artist.chars().all(|c| c.is_ascii() || c.is_whitespace());
        if target_is_latin {
            let sample_body = c
                .res
                .synced_lyrics
                .as_deref()
                .or(c.res.plain_lyrics.as_deref())
                .unwrap_or("");
            if has_mostly_cjk_or_hangul(sample_body) || has_mostly_cjk_or_hangul(&c.res.artist_name) {
                score -= 260;
            }
        }

        if c.res.synced_lyrics.is_some() {
            score += 120;
            if c.line_count >= 10 {
                score += 30;
            } else if c.line_count < 4 {
                score -= 90;
            }
        }

        if let (Some(td), Some(cd)) = (target_dur_sec, c.dur_sec) {
            let diff = (td - cd).abs();
            if diff <= 2.5 {
                score += 115;
            } else if diff <= 6.0 {
                score += 80;
            } else if diff <= 12.0 {
                score += 35;
            } else if diff <= 20.0 {
                score -= 25;
            } else {
                score -= 95;
            }
        }

        if let (Some(med), Some(first)) = (median_start_ms, c.first_ms) {
            let delta = first.abs_diff(med);
            if delta <= 3_500 {
                score += 80;
            } else if delta >= 7_000 {
                score -= 120;
            }
        }

        if score > best_score {
            best_score = score;
            best_idx = Some(idx);
        }
    }

    best_idx.map(|i| parsed_list.swap_remove(i).res)
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn song_mode_puts_original_first_and_remixes_below() {
        let remix = TrackItem {
            id: "1".into(),
            source: TrackSource::ItunesPreview,
            title: "MANGU".into(),
            artist: "DJ MANGUSKI".into(),
            album: None,
            artwork_url: None,
            stream_url: "https://ex/1".into(),
            download_url: None,
            can_download: false,
            format_label: "Preview".into(),
            duration_ms: Some(30_000),
            is_live: false,
            file_ext: None,
            category: Some(classify_track_kind("MANGU", "DJ MANGUSKI", Some(30_000), false)),
            release_year: Some(2025),
            ..Default::default()
        };
        let original = TrackItem {
            id: "2".into(),
            source: TrackSource::Audius,
            title: "Mangu".into(),
            artist: "fourtwnty".into(),
            album: None,
            artwork_url: None,
            stream_url: "https://ex/2".into(),
            download_url: None,
            can_download: false,
            format_label: "Audius Full".into(),
            duration_ms: Some(262_000),
            is_live: false,
            file_ext: None,
            category: Some(classify_track_kind("Mangu", "fourtwnty", Some(262_000), false)),
            release_year: Some(2025),
            ..Default::default()
        };
        let remix_explicit = TrackItem {
            id: "3".into(),
            source: TrackSource::Audius,
            title: "Mangu (Slowed Remix)".into(),
            artist: "Remixer".into(),
            album: None,
            artwork_url: None,
            stream_url: "https://ex/3".into(),
            download_url: None,
            can_download: false,
            format_label: "Audius Full".into(),
            duration_ms: Some(210_000),
            is_live: false,
            file_ext: None,
            category: Some(classify_track_kind("Mangu (Slowed Remix)", "Remixer", Some(210_000), false)),
            release_year: Some(2025),
            ..Default::default()
        };

        let ranked = rank_and_filter_tracks("Mangu", vec![remix, remix_explicit, original]);
        assert_eq!(ranked.len(), 3);
        assert_eq!(ranked[0].id, "2");
        assert_eq!(ranked[0].category.as_deref(), Some("Original"));
    }

    #[test]
    fn compilation_mode_prioritizes_long_latest_2026_mixes() {
        let old_short = TrackItem {
            id: "old".into(),
            source: TrackSource::Audius,
            title: "DJ Viral TikTok 2021".into(),
            artist: "OldDJ".into(),
            album: None,
            artwork_url: None,
            stream_url: "https://ex/old".into(),
            download_url: None,
            can_download: false,
            format_label: "Audius".into(),
            duration_ms: Some(190_000),
            is_live: false,
            file_ext: None,
            category: Some(classify_track_kind("DJ Viral TikTok 2021", "OldDJ", Some(190_000), false)),
            release_year: Some(2021),
            ..Default::default()
        };
        let long_2026 = TrackItem {
            id: "mix2026".into(),
            source: TrackSource::Audius,
            title: "DJ TikTok Viral Remix 2026 Nonstop".into(),
            artist: "DJ Mix".into(),
            album: None,
            artwork_url: None,
            stream_url: "https://ex/new".into(),
            download_url: None,
            can_download: false,
            format_label: "Audius Mix Panjang".into(),
            duration_ms: Some(1_760_000),
            is_live: false,
            file_ext: None,
            category: Some(classify_track_kind("DJ TikTok Viral Remix 2026 Nonstop", "DJ Mix", Some(1_760_000), false)),
            release_year: Some(2026),
            ..Default::default()
        };
        let ranked = rank_and_filter_tracks("dj tiktok 2026", vec![old_short, long_2026]);
        assert_eq!(ranked[0].id, "mix2026");
    }

    #[test]
    fn parses_youtube_video_and_playlist_and_iso_duration() {
        assert_eq!(parse_iso8601_duration_ms("PT1H2M10S"), Some(3_730_000));
        assert_eq!(parse_iso8601_duration_ms("PT24M5S"), Some(1_445_000));

        let yt = json!({
            "items": [
                {
                    "id": { "videoId": "vid123" },
                    "snippet": {
                        "title": "Spotify Hits 2026 Full Mix",
                        "channelTitle": "Hits Channel",
                        "publishedAt": "2026-10-01T00:00:00Z"
                    }
                },
                {
                    "id": { "playlistId": "PL999" },
                    "snippet": {
                        "title": "Spotify Viral Hits 2026 Playlist",
                        "channelTitle": "Curator",
                        "publishedAt": "2026-11-01T00:00:00Z"
                    }
                }
            ]
        });
        let parsed = parse_youtube_search(&yt);
        assert_eq!(parsed.len(), 2);
        assert_eq!(parsed[1].stream_url, "playlist:PL999");
        assert_eq!(parsed[1].category.as_deref(), Some("Playlist"));
    }

    #[test]
    fn filters_archive_album_to_matching_track_only() {
        let meta = json!({
            "metadata": {
                "title": "Album Kompilasi",
                "creator": "Various Artists"
            },
            "files": [
                { "name": "01_winter_solstice.flac", "format": "Flac", "title": "Winter Solstice", "length": "200" },
                { "name": "02_senja.flac", "format": "Flac", "title": "Senja Di Pelabuhan", "length": "142.5" }
            ]
        });

        let tracks = parse_archive_metadata("comp-1", "Fallback", "Artist", &meta, "senja");
        assert_eq!(tracks.len(), 1);
        assert_eq!(tracks[0].title, "Senja Di Pelabuhan");
    }

    #[test]
    fn cleans_youtube_titles_for_lyrics_and_audio_matching() {
        let (t1, a1) = clean_title_for_lyrics(
            "Fourtwnty - Mangu (Official Music Video) [Lyrics] | Lagu Terbaru",
            "Fourtwnty Official",
        );
        assert_eq!(t1, "Mangu");
        assert_eq!(a1, "Fourtwnty");

        let (t2, a2) = clean_title_for_lyrics("Evaluasi (Official Lyric Video) HD", "Hindia - Topic");
        assert_eq!(t2, "Evaluasi");
        assert_eq!(a2, "Hindia");

        let (t3, a3) = sanitize_audius_title_artist(
            "Fiersa Besari – iris (THE GOO GOO DOLLS cover)",
            "lanmun",
        );
        assert_eq!(a3, "Fiersa Besari");
        assert!(t3.to_lowercase().starts_with("iris"));

        let (t4, a4) = sanitize_audius_title_artist(
            "yt5s.com - hindia -evakuasi (128 kbps)",
            "Khaeripo",
        );
        assert_eq!(a4, "hindia");
        assert_eq!(t4, "evakuasi");
    }

    #[test]
    fn lrclib_consensus_rejects_16s_shifted_outlier_and_picks_synced_match() {
        let outlier_lrc = "[00:32.16] Pagi ke pagi\n[00:40.16] Seperti orang\n[00:47.94] Rasa bosan\n[00:55.00] Keluarlah\n[01:02.00] Sembilu\n[01:10.00] Biarlah";
        let accurate_lrc = "[00:16.34] Pagi ke pagi\n[00:24.11] Seperti orang\n[00:31.96] Rasa bosan\n[00:40.29] Keluarlah\n[00:48.00] Sembilu\n[00:56.00] Biarlah";
        let cands = vec![
            json!({
                "trackName": "Zona Nyaman",
                "artistName": "Fourtwnty",
                "duration": 260.0,
                "syncedLyrics": outlier_lrc
            }),
            json!({
                "trackName": "Zona Nyaman",
                "artistName": "Fourtwnty",
                "duration": 260.0,
                "syncedLyrics": accurate_lrc
            }),
            json!({
                "trackName": "Zona Nyaman",
                "artistName": "Fourtwnty",
                "duration": 255.0,
                "syncedLyrics": accurate_lrc
            }),
        ];
        let best = select_best_lrclib_candidate(&cands, "Zona Nyaman", "Fourtwnty", Some(260.0))
            .expect("should pick consensus candidate");
        assert!(best.synced_lyrics.unwrap().starts_with("[00:16.34]"));
    }

    #[test]
    fn rewrites_flaky_audius_blueprint_artwork_to_healthy_mirror() {
        let art = json!({
            "480x480": "https://audius-creator-10.theblueprint.xyz/content/QmTestHash/480x480.jpg",
            "mirrors": [
                "https://audius-04.staked.cloud",
                "https://audius-creator-16.theblueprint.xyz"
            ]
        });
        let url = pick_healthy_audius_artwork(&art).expect("mirror url");
        assert_eq!(url, "https://audius-04.staked.cloud/content/QmTestHash/480x480.jpg");
    }
}
