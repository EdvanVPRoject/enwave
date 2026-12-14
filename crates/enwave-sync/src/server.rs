use crate::ws_sync::{ClientWsCommand, ServerWsEvent, SyncRoom};
use axum::body::Body;
use axum::extract::ws::{Message, WebSocket, WebSocketUpgrade};
use axum::extract::{Path, Query, State};
use axum::http::{header, HeaderMap, HeaderValue, StatusCode};
use axum::response::{IntoResponse, Response};
use axum::routing::{get, post};
use axum::{Json, Router};
use enwave_core::{
    AppSettings, CatalogAndRecsService, DownloadManager, EnwaveStore, OnlineSearchService,
    RecommendationSeed, TrackItem,
};
use futures_util::{SinkExt, StreamExt};
use qrcode::render::svg;
use qrcode::QrCode;
use reqwest::Client;
use serde::{Deserialize, Serialize};
use std::net::{IpAddr, SocketAddr};
use std::path::PathBuf;
use std::sync::Arc;
use tokio::fs::File;
use tokio::io::{AsyncReadExt, AsyncSeekExt, SeekFrom};
use tokio_util::io::ReaderStream;
use tower_http::cors::CorsLayer;
use tower_http::services::ServeDir;
use url::Url;

#[derive(Clone)]
pub struct ServerConfig {
    pub port: u16,
    pub db_path: PathBuf,
    pub downloads_dir: PathBuf,
    pub ui_dist_dir: Option<PathBuf>,
}

#[derive(Clone)]
pub struct AppContext {
    pub store: EnwaveStore,
    pub search: OnlineSearchService,
    pub catalog: CatalogAndRecsService,
    pub downloader: DownloadManager,
    pub room: SyncRoom,
    pub http_client: Client,
    pub port: u16,
}

impl AppContext {
    pub fn new(cfg: &ServerConfig) -> Result<Self, Box<dyn std::error::Error + Send + Sync>> {
        let store = EnwaveStore::open(&cfg.db_path)?;
        let search = OnlineSearchService::new();
        let catalog = CatalogAndRecsService::new();
        let downloader =
            DownloadManager::new(store.clone(), search.clone(), cfg.downloads_dir.clone());
        let room = SyncRoom::new();

        // Forward download progress events onto the WebSocket sync bus
        let mut rx = downloader.subscribe();
        let room_clone = room.clone();
        tokio::spawn(async move {
            while let Ok(ev) = rx.recv().await {
                room_clone.broadcast_download_progress(ev);
            }
        });

        let http_client = Client::builder()
            .user_agent("ENWave-Proxy/0.1")
            .build()
            .unwrap_or_else(|_| Client::new());

        Ok(Self {
            store,
            search,
            catalog,
            downloader,
            room,
            http_client,
            port: cfg.port,
        })
    }
}

pub fn build_router(ctx: Arc<AppContext>, ui_dist_dir: Option<PathBuf>) -> Router {
    let api = Router::new()
        .route("/api/health", get(health))
        .route("/api/search", get(search_tracks))
        .route("/api/catalog/:slug", get(get_catalog))
        .route("/api/recommendations", get(get_recommendations))
        .route("/api/resolve-audio", get(resolve_audio))
        .route("/api/lyrics", get(get_lyrics))
        .route(
            "/api/downloads",
            get(list_downloads)
                .post(start_download)
                .delete(remove_download),
        )
        .route("/api/offline/file", get(stream_offline_file))
        .route("/api/offline/artwork", get(get_offline_artwork))
        .route("/api/proxy-stream", get(proxy_online_stream))
        .route("/api/favorites", get(list_favorites))
        .route("/api/favorites/toggle", post(toggle_favorite))
        .route("/api/playlists", get(list_playlists).post(create_playlist))
        .route(
            "/api/playlists/:id",
            get(get_playlist_detail).delete(delete_playlist),
        )
        .route(
            "/api/playlists/:id/tracks",
            post(add_track_to_playlist).delete(remove_track_from_playlist),
        )
        .route(
            "/api/history",
            get(list_play_history).delete(clear_play_history),
        )
        .route("/api/settings", get(get_settings).post(save_settings))
        .route("/api/pair-info", get(get_pair_info))
        .route("/api/sync/state", get(get_sync_state))
        .route("/ws/sync", get(ws_handler))
        .with_state(ctx)
        .layer(CorsLayer::permissive());

    if let Some(dist) = ui_dist_dir {
        if dist.exists() {
            return api.fallback_service(ServeDir::new(dist));
        }
    }
    api
}

pub async fn start_sync_server(
    cfg: ServerConfig,
) -> Result<(SocketAddr, Arc<AppContext>), Box<dyn std::error::Error + Send + Sync>> {
    let ctx = Arc::new(AppContext::new(&cfg)?);
    let app = build_router(ctx.clone(), cfg.ui_dist_dir);
    let addr = SocketAddr::from(([0, 0, 0, 0], cfg.port));
    let listener = tokio::net::TcpListener::bind(addr).await?;
    let local_addr = listener.local_addr()?;

    tokio::spawn(async move {
        if let Err(e) = axum::serve(listener, app).await {
            eprintln!("ENWave sync server error: {e}");
        }
    });

    Ok((local_addr, ctx))
}

#[derive(Serialize)]
struct ErrorBody {
    error: String,
}

fn err_resp(status: StatusCode, msg: impl Into<String>) -> Response {
    (status, Json(ErrorBody { error: msg.into() })).into_response()
}

async fn health() -> impl IntoResponse {
    Json(serde_json::json!({ "ok": true, "service": "enwave-sync" }))
}

#[derive(Deserialize)]
struct SearchParams {
    q: Option<String>,
    source: Option<String>,
}

async fn search_tracks(
    State(ctx): State<Arc<AppContext>>,
    Query(params): Query<SearchParams>,
) -> impl IntoResponse {
    let q = params.q.unwrap_or_default();
    let settings = ctx.store.get_settings().unwrap_or_default();
    let yt_key = (!settings.youtube_api_key.trim().is_empty()).then_some(settings.youtube_api_key);

    let results = ctx
        .search
        .search_all_with_quality(
            &q,
            params.source.as_deref(),
            yt_key.as_deref(),
            &settings.preferred_quality,
        )
        .await;
    Json(results)
}

async fn get_catalog(
    State(ctx): State<Arc<AppContext>>,
    Path(slug): Path<String>,
) -> impl IntoResponse {
    let settings = ctx.store.get_settings().unwrap_or_default();
    let yt_key = (!settings.youtube_api_key.trim().is_empty()).then_some(settings.youtube_api_key);

    let detail = ctx
        .catalog
        .get_catalog_with_quality(
            &slug,
            &ctx.search,
            yt_key.as_deref(),
            &settings.preferred_quality,
        )
        .await;
    Json(detail)
}

#[derive(Deserialize)]
struct RecommendationParams {
    track_id: Option<String>,
    title: String,
    artist: Option<String>,
    category: Option<String>,
    duration_ms: Option<u64>,
    exclude_ids: Option<String>,
}

async fn get_recommendations(
    State(ctx): State<Arc<AppContext>>,
    Query(params): Query<RecommendationParams>,
) -> impl IntoResponse {
    let yt_key = ctx
        .store
        .get_settings()
        .ok()
        .map(|s| s.youtube_api_key)
        .filter(|k| !k.trim().is_empty());

    let mut excluded_ids = std::collections::HashSet::new();
    let mut excluded_titles = std::collections::HashSet::new();

    if let Some(ref tid) = params.track_id {
        excluded_ids.insert(tid.clone());
    }
    if let Some(ref raw_ex) = params.exclude_ids {
        for part in raw_ex.split(',') {
            let trimmed = part.trim();
            if !trimmed.is_empty() {
                excluded_ids.insert(trimmed.to_string());
            }
        }
    }
    if let Ok(history) = ctx.store.list_play_history(20) {
        for entry in history {
            excluded_ids.insert(entry.track.id.clone());
            let (clean_t, _) = enwave_core::online_search::clean_title_for_lyrics(
                &entry.track.title,
                &entry.track.artist,
            );
            let norm = enwave_core::online_search::normalize_text(&clean_t);
            if !norm.is_empty() {
                excluded_titles.insert(norm);
            }
        }
    }

    let seed = RecommendationSeed {
        track_id: params.track_id.unwrap_or_default(),
        title: params.title,
        artist: params.artist.unwrap_or_default(),
        category: params.category,
        duration_ms: params.duration_ms,
    };

    let recs = ctx
        .catalog
        .recommend_next_tracks(
            &seed,
            &excluded_ids,
            &excluded_titles,
            &ctx.search,
            yt_key.as_deref(),
            6,
        )
        .await;
    Json(recs)
}

#[derive(Deserialize)]
struct ResolveAudioParams {
    title: String,
    artist: Option<String>,
}

async fn resolve_audio(
    State(ctx): State<Arc<AppContext>>,
    Query(params): Query<ResolveAudioParams>,
) -> Response {
    let artist = params.artist.unwrap_or_default();
    let (clean_t, _) = enwave_core::online_search::clean_title_for_lyrics(&params.title, &artist);
    let norm_target = enwave_core::online_search::normalize_text(&clean_t);

    // 1. Check offline downloaded tracks first for 0ms offline playback
    if !norm_target.is_empty() {
        if let Ok(offlines) = ctx.store.list_offline_tracks() {
            if let Some(found) = offlines.into_iter().find(|r| {
                enwave_core::online_search::normalize_text(&r.track.title).contains(&norm_target)
            }) {
                return Json(serde_json::json!({ "found": true, "track": found.track }))
                    .into_response();
            }
        }
    }

    // 2. Search official Archive FLAC / Audius audio streams tuned to user quality preference
    let quality = ctx
        .store
        .get_settings()
        .map(|s| s.preferred_quality)
        .unwrap_or_else(|_| "max".to_string());
    if let Some(track) = ctx
        .search
        .resolve_audio_alternative_with_quality(&params.title, &artist, &quality)
        .await
    {
        return Json(serde_json::json!({ "found": true, "track": track })).into_response();
    }

    Json(serde_json::json!({ "found": false, "track": null })).into_response()
}

#[derive(Deserialize)]
struct LyricsParams {
    title: String,
    artist: Option<String>,
    track_id: Option<String>,
    #[serde(rename = "durationMs", alias = "duration_ms")]
    duration_ms: Option<u64>,
}

async fn get_lyrics(
    State(ctx): State<Arc<AppContext>>,
    Query(params): Query<LyricsParams>,
) -> Response {
    if let Some(ref tid) = params.track_id {
        if let Ok(Some(rec)) = ctx.store.get_offline_track(tid) {
            if rec.synced_lyrics.is_some() {
                return Json(enwave_core::LyricsResult {
                    track_name: rec.track.title,
                    artist_name: rec.track.artist,
                    synced_lyrics: rec.synced_lyrics,
                    plain_lyrics: None,
                })
                .into_response();
            }
        }
    }

    match ctx
        .search
        .fetch_lyrics(
            &params.title,
            params.artist.as_deref().unwrap_or(""),
            params.duration_ms,
        )
        .await
    {
        Some(lrc) => Json(lrc).into_response(),
        None => Json(serde_json::json!({
            "trackName": params.title,
            "artistName": params.artist.unwrap_or_default(),
            "syncedLyrics": null,
            "plainLyrics": null
        }))
        .into_response(),
    }
}

async fn list_downloads(State(ctx): State<Arc<AppContext>>) -> Response {
    match ctx.store.list_offline_tracks() {
        Ok(list) => Json(list).into_response(),
        Err(e) => err_resp(StatusCode::INTERNAL_SERVER_ERROR, e.to_string()),
    }
}

async fn start_download(
    State(ctx): State<Arc<AppContext>>,
    Json(track): Json<TrackItem>,
) -> Response {
    if !track.can_download {
        return err_resp(
            StatusCode::BAD_REQUEST,
            "Sumber lagu ini hanya mendukung streaming resmi, bukan unduhan.",
        );
    }
    let dl = ctx.downloader.clone();
    let tid = track.id.clone();
    tokio::spawn(async move {
        let _ = dl.download_track(track).await;
    });
    (
        StatusCode::ACCEPTED,
        Json(serde_json::json!({ "accepted": true, "trackId": tid })),
    )
        .into_response()
}

#[derive(Deserialize)]
struct IdQuery {
    id: String,
}

async fn remove_download(
    State(ctx): State<Arc<AppContext>>,
    Query(q): Query<IdQuery>,
) -> Response {
    match ctx.store.delete_offline_track(&q.id) {
        Ok(Some(rec)) => {
            let _ = tokio::fs::remove_file(&rec.local_file_path).await;
            if let Some(art) = rec.local_artwork_path {
                let _ = tokio::fs::remove_file(art).await;
            }
            Json(serde_json::json!({ "deleted": true })).into_response()
        }
        Ok(None) => err_resp(StatusCode::NOT_FOUND, "Track offline tidak ditemukan"),
        Err(e) => err_resp(StatusCode::INTERNAL_SERVER_ERROR, e.to_string()),
    }
}

pub fn parse_range_header(range_val: &str, total_len: u64) -> Option<(u64, u64)> {
    let raw = range_val.strip_prefix("bytes=")?;
    let (start_s, end_s) = raw.split_once('-')?;
    if total_len == 0 {
        return None;
    }
    if start_s.is_empty() {
        let suffix: u64 = end_s.parse().ok()?;
        let start = total_len.saturating_sub(suffix);
        return Some((start, total_len - 1));
    }
    let start: u64 = start_s.parse().ok()?;
    if start >= total_len {
        return None;
    }
    let end = if end_s.is_empty() {
        total_len - 1
    } else {
        end_s.parse::<u64>().ok()?.min(total_len - 1)
    };
    if end < start {
        return None;
    }
    Some((start, end))
}

fn content_type_for_path(path: &str) -> &'static str {
    let lower = path.to_lowercase();
    if lower.ends_with(".flac") {
        "audio/flac"
    } else if lower.ends_with(".wav") {
        "audio/wav"
    } else if lower.ends_with(".ogg") {
        "audio/ogg"
    } else if lower.ends_with(".m4a") || lower.ends_with(".mp4") {
        "audio/mp4"
    } else {
        "audio/mpeg"
    }
}

async fn stream_offline_file(
    State(ctx): State<Arc<AppContext>>,
    Query(q): Query<IdQuery>,
    headers: HeaderMap,
) -> Response {
    let Ok(Some(rec)) = ctx.store.get_offline_track(&q.id) else {
        return err_resp(StatusCode::NOT_FOUND, "File offline tidak ditemukan");
    };
    let Ok(mut file) = File::open(&rec.local_file_path).await else {
        return err_resp(StatusCode::NOT_FOUND, "File fisik audio hilang");
    };
    let Ok(meta) = file.metadata().await else {
        return err_resp(StatusCode::INTERNAL_SERVER_ERROR, "Gagal membaca metadata file");
    };
    let total_len = meta.len();
    let mime = content_type_for_path(&rec.local_file_path);

    if let Some(range_hdr) = headers.get(header::RANGE).and_then(|v| v.to_str().ok()) {
        if let Some((start, end)) = parse_range_header(range_hdr, total_len) {
            if file.seek(SeekFrom::Start(start)).await.is_err() {
                return err_resp(StatusCode::RANGE_NOT_SATISFIABLE, "Seek gagal");
            }
            let chunk_len = end - start + 1;
            let limited = file.take(chunk_len);
            let stream = ReaderStream::new(limited);
            let body = Body::from_stream(stream);
            return Response::builder()
                .status(StatusCode::PARTIAL_CONTENT)
                .header(header::CONTENT_TYPE, mime)
                .header(header::ACCEPT_RANGES, "bytes")
                .header(header::CONTENT_LENGTH, chunk_len.to_string())
                .header(
                    header::CONTENT_RANGE,
                    format!("bytes {start}-{end}/{total_len}"),
                )
                .body(body)
                .unwrap_or_else(|_| StatusCode::INTERNAL_SERVER_ERROR.into_response());
        }
    }

    let stream = ReaderStream::new(file);
    let body = Body::from_stream(stream);
    Response::builder()
        .status(StatusCode::OK)
        .header(header::CONTENT_TYPE, mime)
        .header(header::ACCEPT_RANGES, "bytes")
        .header(header::CONTENT_LENGTH, total_len.to_string())
        .body(body)
        .unwrap_or_else(|_| StatusCode::INTERNAL_SERVER_ERROR.into_response())
}

async fn get_offline_artwork(
    State(ctx): State<Arc<AppContext>>,
    Query(q): Query<IdQuery>,
) -> Response {
    let Ok(Some(rec)) = ctx.store.get_offline_track(&q.id) else {
        return StatusCode::NOT_FOUND.into_response();
    };
    let Some(art_path) = rec.local_artwork_path else {
        return StatusCode::NOT_FOUND.into_response();
    };
    match tokio::fs::read(&art_path).await {
        Ok(bytes) => Response::builder()
            .status(StatusCode::OK)
            .header(header::CONTENT_TYPE, "image/jpeg")
            .body(Body::from(bytes))
            .unwrap_or_else(|_| StatusCode::INTERNAL_SERVER_ERROR.into_response()),
        Err(_) => StatusCode::NOT_FOUND.into_response(),
    }
}

pub fn is_safe_public_url(raw: &str) -> bool {
    let Ok(parsed) = Url::parse(raw) else {
        return false;
    };
    if parsed.scheme() != "http" && parsed.scheme() != "https" {
        return false;
    }
    let Some(host) = parsed.host_str() else {
        return false;
    };
    let lower = host.to_lowercase();
    if lower == "localhost" || lower.ends_with(".local") {
        return false;
    }
    if let Ok(ip) = host.parse::<IpAddr>() {
        match ip {
            IpAddr::V4(v4) => {
                if v4.is_loopback() || v4.is_private() || v4.is_link_local() || v4.is_unspecified()
                {
                    return false;
                }
            }
            IpAddr::V6(v6) => {
                if v6.is_loopback() || v6.is_unspecified() {
                    return false;
                }
            }
        }
    }
    true
}

#[derive(Deserialize)]
struct ProxyParams {
    url: String,
}

async fn proxy_online_stream(
    State(ctx): State<Arc<AppContext>>,
    Query(params): Query<ProxyParams>,
    headers: HeaderMap,
) -> Response {
    if !is_safe_public_url(&params.url) {
        return err_resp(StatusCode::BAD_REQUEST, "URL stream tidak valid atau tidak diizinkan.");
    }

    let mut req = ctx.http_client.get(&params.url);
    if let Some(range_val) = headers.get(header::RANGE).and_then(|v| v.to_str().ok()) {
        req = req.header(header::RANGE, range_val);
    }

    let Ok(upstream) = req.send().await else {
        return err_resp(StatusCode::BAD_GATEWAY, "Gagal menghubungkan stream audio.");
    };

    let status = StatusCode::from_u16(upstream.status().as_u16()).unwrap_or(StatusCode::OK);
    let mut builder = Response::builder().status(status);
    for key in [
        header::CONTENT_TYPE,
        header::CONTENT_LENGTH,
        header::CONTENT_RANGE,
        header::ACCEPT_RANGES,
    ] {
        if let Some(val) = upstream.headers().get(&key) {
            if let Ok(hv) = HeaderValue::from_bytes(val.as_bytes()) {
                builder = builder.header(key, hv);
            }
        }
    }

    let stream = upstream.bytes_stream();
    builder
        .body(Body::from_stream(stream))
        .unwrap_or_else(|_| StatusCode::INTERNAL_SERVER_ERROR.into_response())
}

async fn list_favorites(State(ctx): State<Arc<AppContext>>) -> Response {
    match ctx.store.list_favorites() {
        Ok(list) => Json(list).into_response(),
        Err(e) => err_resp(StatusCode::INTERNAL_SERVER_ERROR, e.to_string()),
    }
}

async fn toggle_favorite(
    State(ctx): State<Arc<AppContext>>,
    Json(track): Json<TrackItem>,
) -> Response {
    match ctx.store.toggle_favorite(&track) {
        Ok(is_fav) => Json(serde_json::json!({ "isFavorite": is_fav })).into_response(),
        Err(e) => err_resp(StatusCode::INTERNAL_SERVER_ERROR, e.to_string()),
    }
}

#[derive(Deserialize)]
struct CreatePlaylistBody {
    name: String,
}

async fn list_playlists(State(ctx): State<Arc<AppContext>>) -> Response {
    match ctx.store.list_playlists() {
        Ok(list) => Json(list).into_response(),
        Err(e) => err_resp(StatusCode::INTERNAL_SERVER_ERROR, e.to_string()),
    }
}

async fn create_playlist(
    State(ctx): State<Arc<AppContext>>,
    Json(body): Json<CreatePlaylistBody>,
) -> Response {
    match ctx.store.create_playlist(&body.name) {
        Ok(pl) => (StatusCode::CREATED, Json(pl)).into_response(),
        Err(e) => err_resp(StatusCode::INTERNAL_SERVER_ERROR, e.to_string()),
    }
}

async fn get_playlist_detail(
    State(ctx): State<Arc<AppContext>>,
    Path(id): Path<String>,
) -> Response {
    match ctx.store.get_playlist_detail(&id) {
        Ok(Some(detail)) => Json(detail).into_response(),
        Ok(None) => err_resp(StatusCode::NOT_FOUND, "Playlist tidak ditemukan"),
        Err(e) => err_resp(StatusCode::INTERNAL_SERVER_ERROR, e.to_string()),
    }
}

async fn delete_playlist(
    State(ctx): State<Arc<AppContext>>,
    Path(id): Path<String>,
) -> Response {
    match ctx.store.delete_playlist(&id) {
        Ok(true) => Json(serde_json::json!({ "deleted": true })).into_response(),
        Ok(false) => err_resp(StatusCode::NOT_FOUND, "Playlist tidak ditemukan"),
        Err(e) => err_resp(StatusCode::INTERNAL_SERVER_ERROR, e.to_string()),
    }
}

async fn add_track_to_playlist(
    State(ctx): State<Arc<AppContext>>,
    Path(id): Path<String>,
    Json(track): Json<TrackItem>,
) -> Response {
    match ctx.store.add_track_to_playlist(&id, &track) {
        Ok(true) => Json(serde_json::json!({ "added": true })).into_response(),
        Ok(false) => err_resp(StatusCode::NOT_FOUND, "Playlist tidak ditemukan"),
        Err(e) => err_resp(StatusCode::INTERNAL_SERVER_ERROR, e.to_string()),
    }
}

#[derive(Deserialize)]
struct TrackIdQuery {
    track_id: String,
}

async fn remove_track_from_playlist(
    State(ctx): State<Arc<AppContext>>,
    Path(id): Path<String>,
    Query(q): Query<TrackIdQuery>,
) -> Response {
    match ctx.store.remove_track_from_playlist(&id, &q.track_id) {
        Ok(true) => Json(serde_json::json!({ "removed": true })).into_response(),
        Ok(false) => err_resp(StatusCode::NOT_FOUND, "Lagu tidak ditemukan di playlist"),
        Err(e) => err_resp(StatusCode::INTERNAL_SERVER_ERROR, e.to_string()),
    }
}

#[derive(Deserialize)]
struct HistoryParams {
    limit: Option<usize>,
}

async fn list_play_history(
    State(ctx): State<Arc<AppContext>>,
    Query(params): Query<HistoryParams>,
) -> Response {
    match ctx.store.list_play_history(params.limit.unwrap_or(50)) {
        Ok(list) => Json(list).into_response(),
        Err(e) => err_resp(StatusCode::INTERNAL_SERVER_ERROR, e.to_string()),
    }
}

async fn clear_play_history(State(ctx): State<Arc<AppContext>>) -> Response {
    match ctx.store.clear_play_history() {
        Ok(()) => Json(serde_json::json!({ "cleared": true })).into_response(),
        Err(e) => err_resp(StatusCode::INTERNAL_SERVER_ERROR, e.to_string()),
    }
}

async fn get_settings(State(ctx): State<Arc<AppContext>>) -> Response {
    match ctx.store.get_settings() {
        Ok(s) => Json(s).into_response(),
        Err(e) => err_resp(StatusCode::INTERNAL_SERVER_ERROR, e.to_string()),
    }
}

async fn save_settings(
    State(ctx): State<Arc<AppContext>>,
    Json(mut settings): Json<AppSettings>,
) -> Response {
    settings.preferred_quality =
        enwave_core::models::normalize_audio_quality(&settings.preferred_quality).to_string();
    match ctx.store.save_settings(&settings) {
        Ok(()) => {
            ctx.catalog.clear_cache().await;
            Json(settings).into_response()
        }
        Err(e) => err_resp(StatusCode::INTERNAL_SERVER_ERROR, e.to_string()),
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct PairInfo {
    lan_ip: String,
    port: u16,
    connect_url: String,
    qr_svg: String,
}

async fn get_pair_info(State(ctx): State<Arc<AppContext>>) -> Response {
    let lan_ip = local_ip_address::local_ip()
        .map(|ip| ip.to_string())
        .unwrap_or_else(|_| "127.0.0.1".to_string());
    let connect_url = format!("http://{lan_ip}:{}", ctx.port);
    let qr_svg = QrCode::new(connect_url.as_bytes())
        .map(|code| {
            code.render::<svg::Color>()
                .min_dimensions(180, 180)
                .dark_color(svg::Color("#0f172a"))
                .light_color(svg::Color("#ffffff"))
                .build()
        })
        .unwrap_or_default();

    Json(PairInfo {
        lan_ip,
        port: ctx.port,
        connect_url,
        qr_svg,
    })
    .into_response()
}

async fn get_sync_state(State(ctx): State<Arc<AppContext>>) -> Response {
    Json(ctx.room.get_state().await).into_response()
}

async fn ws_handler(
    ws: WebSocketUpgrade,
    State(ctx): State<Arc<AppContext>>,
) -> impl IntoResponse {
    ws.on_upgrade(move |socket| handle_ws(socket, ctx))
}

async fn handle_ws(socket: WebSocket, ctx: Arc<AppContext>) {
    let (mut sender, mut receiver) = socket.split();
    let mut rx = ctx.room.subscribe();
    let mut registered_device_id: Option<String> = None;

    // Send initial snapshot right on connect
    let init_ev = ServerWsEvent::StateSync(ctx.room.get_state().await);
    if let Ok(txt) = serde_json::to_string(&init_ev) {
        let _ = sender.send(Message::Text(txt)).await;
    }

    let send_task = tokio::spawn(async move {
        while let Ok(ev) = rx.recv().await {
            if let Ok(txt) = serde_json::to_string(&ev) {
                if sender.send(Message::Text(txt)).await.is_err() {
                    break;
                }
            }
        }
    });

    while let Some(Ok(msg)) = receiver.next().await {
        if let Message::Text(txt) = msg {
            if let Ok(cmd) = serde_json::from_str::<ClientWsCommand>(&txt) {
                if let ClientWsCommand::RegisterDevice { ref device_id, .. } = cmd {
                    registered_device_id = Some(device_id.clone());
                }
                let is_track_start = matches!(
                    cmd,
                    ClientWsCommand::PlayTrack { .. }
                        | ClientWsCommand::PlayPlaylist { .. }
                        | ClientWsCommand::NextTrack
                        | ClientWsCommand::PrevTrack { .. }
                );
                let prev_id = ctx
                    .room
                    .get_state()
                    .await
                    .current_track
                    .map(|t| t.id);
                let next_state = ctx.room.apply_command(cmd).await;
                if is_track_start {
                    if let Some(ref tr) = next_state.current_track {
                        if prev_id.as_deref() != Some(tr.id.as_str())
                            || matches!(next_state.position_ms, 0)
                        {
                            let _ = ctx.store.record_play_history(tr);
                        }
                    }
                }
            }
        }
    }

    send_task.abort();
    if let Some(did) = registered_device_id {
        ctx.room.unregister_device(&did).await;
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use axum::body::Body;
    use axum::http::Request;
    use enwave_core::{OfflineTrackRecord, TrackSource};
    use http_body_util::BodyExt;
    use tower::ServiceExt;

    #[test]
    fn parses_http_byte_ranges_correctly() {
        assert_eq!(parse_range_header("bytes=0-9", 100), Some((0, 9)));
        assert_eq!(parse_range_header("bytes=50-", 100), Some((50, 99)));
        assert_eq!(parse_range_header("bytes=-10", 100), Some((90, 99)));
        assert_eq!(parse_range_header("bytes=200-300", 100), None);
    }

    #[test]
    fn blocks_ssrf_private_and_loopback_urls() {
        assert!(!is_safe_public_url("http://127.0.0.1:8080/secret"));
        assert!(!is_safe_public_url("http://localhost:3000/test"));
        assert!(!is_safe_public_url("http://192.168.1.5/admin"));
        assert!(!is_safe_public_url("file:///etc/passwd"));
        assert!(is_safe_public_url("https://archive.org/download/a/b.flac"));
    }

    #[tokio::test]
    async fn streams_offline_file_with_206_range_support() {
        let dir = tempfile::tempdir().unwrap();
        let audio_file = dir.path().join("sample.flac");
        tokio::fs::write(&audio_file, b"0123456789ABCDEFGHIJ")
            .await
            .unwrap();

        let cfg = ServerConfig {
            port: 0,
            db_path: dir.path().join("enwave.db"),
            downloads_dir: dir.path().join("downloads"),
            ui_dist_dir: None,
        };
        let ctx = Arc::new(AppContext::new(&cfg).unwrap());
        ctx.store
            .upsert_offline_track(&OfflineTrackRecord {
                track: TrackItem {
                    id: "track1".into(),
                    source: TrackSource::ArchiveFlac,
                    title: "Byte Range Song".into(),
                    artist: "Tester".into(),
                    album: None,
                    artwork_url: None,
                    stream_url: "https://example.com/a.flac".into(),
                    download_url: Some("https://example.com/a.flac".into()),
                    can_download: true,
                    format_label: "FLAC".into(),
                    duration_ms: None,
                    is_live: false,
                    file_ext: Some("flac".into()),
                    category: None,
                    release_year: None,
                },
                local_file_path: audio_file.to_string_lossy().to_string(),
                local_artwork_path: None,
                synced_lyrics: None,
                file_size_bytes: 20,
                sample_rate_hz: Some(48000),
                bit_depth: Some(24),
                downloaded_at: "2026-12-03T00:00:00Z".into(),
            })
            .unwrap();

        let app = build_router(ctx, None);
        let resp = app
            .oneshot(
                Request::builder()
                    .uri("/api/offline/file?id=track1")
                    .header("range", "bytes=10-14")
                    .body(Body::empty())
                    .unwrap(),
            )
            .await
            .unwrap();

        assert_eq!(resp.status(), StatusCode::PARTIAL_CONTENT);
        assert_eq!(
            resp.headers().get("content-range").unwrap(),
            "bytes 10-14/20"
        );
        let body = resp.into_body().collect().await.unwrap().to_bytes();
        assert_eq!(&body[..], b"ABCDE");
    }
}
