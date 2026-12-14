use enwave_sync::{start_sync_server, ServerConfig};
use std::path::PathBuf;

#[tokio::main]
async fn main() -> Result<(), Box<dyn std::error::Error + Send + Sync>> {
    let data_root = std::env::var("ENWAVE_DATA_DIR")
        .map(PathBuf::from)
        .unwrap_or_else(|_| PathBuf::from("./data"));

    let port: u16 = std::env::var("ENWAVE_PORT")
        .ok()
        .and_then(|p| p.parse().ok())
        .unwrap_or(8787);

    let ui_dist = std::env::var("ENWAVE_UI_DIST")
        .map(PathBuf::from)
        .unwrap_or_else(|_| PathBuf::from("./apps/ui/dist"));

    let cfg = ServerConfig {
        port,
        db_path: data_root.join("enwave.db"),
        downloads_dir: data_root.join("downloads"),
        ui_dist_dir: Some(ui_dist),
    };

    let (addr, _ctx) = start_sync_server(cfg).await?;
    println!("ENWave Sync Server listening on http://{addr}");
    tokio::signal::ctrl_c().await?;
    Ok(())
}
