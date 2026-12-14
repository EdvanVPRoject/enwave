use enwave_sync::{start_sync_server, ServerConfig};
#[cfg(not(target_os = "android"))]
use std::io::Write;
use std::path::PathBuf;
use std::sync::atomic::{AtomicU16, Ordering};
use tauri::{Manager, WebviewUrl, WebviewWindowBuilder};
#[cfg(not(target_os = "android"))]
use tauri::WindowEvent;

static SERVER_PORT: AtomicU16 = AtomicU16::new(8787);

fn log_line(msg: &str) {
    #[cfg(not(target_os = "android"))]
    {
        let _ = std::fs::create_dir_all("D:\\enwave-data");
        if let Ok(mut f) = std::fs::OpenOptions::new()
            .create(true)
            .append(true)
            .open("D:\\enwave-data\\app_events.log")
        {
            let _ = writeln!(f, "{}", msg);
        }
    }
    #[cfg(target_os = "android")]
    {
        let _ = msg;
    }
}

#[tauri::command]
fn get_server_port() -> u16 {
    SERVER_PORT.load(Ordering::Relaxed)
}

fn resolve_data_dir(app: &tauri::App) -> PathBuf {
    #[cfg(target_os = "android")]
    {
        return app
            .path()
            .app_data_dir()
            .unwrap_or_else(|_| PathBuf::from("."));
    }

    #[cfg(not(target_os = "android"))]
    {
        if let Ok(custom) = std::env::var("ENWAVE_DATA_DIR") {
            return PathBuf::from(custom);
        }
        let d_data = PathBuf::from("D:\\enwave-data");
        if PathBuf::from("D:\\").exists() {
            let _ = std::fs::create_dir_all(&d_data);
            return d_data;
        }
        app.path()
            .app_data_dir()
            .unwrap_or_else(|_| PathBuf::from("./data"))
    }
}

#[cfg(not(target_os = "android"))]
fn notify_existing_instance(port: u16, signal_port: u16) -> bool {
    let is_alive = std::net::TcpStream::connect_timeout(
        &std::net::SocketAddr::from(([127, 0, 0, 1], port)),
        std::time::Duration::from_millis(250),
    )
    .is_ok();
    if is_alive {
        let _ = std::net::TcpStream::connect_timeout(
            &std::net::SocketAddr::from(([127, 0, 0, 1], signal_port)),
            std::time::Duration::from_millis(250),
        );
        return true;
    }
    false
}

#[cfg_attr(mobile, tauri::mobile_entry_point)]
pub fn run() {
    #[cfg(not(target_os = "android"))]
    {
        std::panic::set_hook(Box::new(|info| {
            log_line(&format!("PANIC: {info}"));
        }));
        if notify_existing_instance(8787, 18788) {
            log_line("Second instance signaled existing instance and exited.");
            return;
        }
    }

    log_line("Starting ENWave run()");
    tauri::Builder::default()
        .setup(|app| {
            log_line("Inside setup()");
            let data_dir = resolve_data_dir(app);
            let port: u16 = if cfg!(target_os = "android") { 18787 } else { 8787 };
            SERVER_PORT.store(port, Ordering::Relaxed);

            let cfg = ServerConfig {
                port,
                db_path: data_dir.join("enwave.db"),
                downloads_dir: data_dir.join("downloads"),
                ui_dist_dir: if cfg!(target_os = "android") {
                    None
                } else {
                    let dist = PathBuf::from("d:\\van\\projek\\enwave\\apps\\ui\\dist");
                    if dist.exists() {
                        Some(dist)
                    } else {
                        app.path().resource_dir().ok().map(|r| r.join("dist"))
                    }
                },
            };

            tauri::async_runtime::spawn(async move {
                if let Err(e) = start_sync_server(cfg).await {
                    log_line(&format!("Sync server failed: {e}"));
                }
            });

            #[allow(unused_mut)]
            let mut win_builder =
                WebviewWindowBuilder::new(app, "main", WebviewUrl::App("index.html".into()))
                    .title("ENWave — Synced HD Music");

            #[cfg(not(target_os = "android"))]
            {
                let webview_dir = data_dir.join("webview");
                let _ = std::fs::create_dir_all(&webview_dir);
                win_builder = win_builder
                    .inner_size(1280.0, 820.0)
                    .min_inner_size(390.0, 640.0)
                    .center()
                    .visible(true)
                    .focused(true)
                    .theme(Some(tauri::Theme::Dark))
                    .background_color(tauri::window::Color(0, 0, 0, 255))
                    .data_directory(webview_dir);
            }

            let _window = win_builder.build()?;
            log_line("Built main webview window");
            #[cfg(not(target_os = "android"))]
            {
                let _ = _window.show();
                let _ = _window.unminimize();
                let _ = _window.set_focus();

                let handle = app.handle().clone();
                std::thread::spawn(move || {
                    if let Ok(listener) = std::net::TcpListener::bind("127.0.0.1:18788") {
                        for stream in listener.incoming() {
                            if stream.is_ok() {
                                log_line("Received focus signal");
                                if let Some(w) = handle.get_webview_window("main") {
                                    let _ = w.unminimize();
                                    let _ = w.show();
                                    let _ = w.set_focus();
                                }
                            }
                        }
                    }
                });
            }

            Ok(())
        })
        .on_window_event(|_window, _event| {
            #[cfg(not(target_os = "android"))]
            match _event {
                WindowEvent::CloseRequested { .. } => {
                    log_line("WindowEvent::CloseRequested");
                }
                WindowEvent::Destroyed => {
                    log_line("WindowEvent::Destroyed -> exiting");
                    std::process::exit(0);
                }
                _ => {}
            }
        })
        .invoke_handler(tauri::generate_handler![get_server_port])
        .run(tauri::generate_context!())
        .expect("error while running ENWave application");
}
