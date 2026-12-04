// SPDX-License-Identifier: GPL-3.0-or-later
//! Phone Input for PC, the desktop app: a window with the pairing QR code
//! and the phones as they pair and connect, and a tray icon that shows
//! whether a phone is online. The receiver itself (`phone_input_pc`) runs
//! on Tauri's async runtime.

use std::sync::{Arc, Mutex};
use std::time::Duration;

use phone_input_pc::{Notice, Phone, Receiver, next_event, qr_svg};
use tauri::{
    AppHandle, Emitter, Manager, State,
    menu::{Menu, MenuItem},
    tray::{MouseButton, MouseButtonState, TrayIconBuilder, TrayIconEvent},
};

/// What the window and the tray read.
struct App {
    receiver: Mutex<Option<Arc<Receiver>>>,
    starting: Mutex<bool>,
}

/// The tray icon: a touchpad-coloured dot, grey with no phone, blue with one online.
fn tray_icon(online: bool) -> tauri::image::Image<'static> {
    const S: usize = 32;
    let (r, g, b) = if online { (0x2b, 0x5f, 0x8f) } else { (0x9a, 0x9a, 0x9a) };
    let mut rgba = Vec::with_capacity(S * S * 4);
    for y in 0..S {
        for x in 0..S {
            let dx = x as f32 + 0.5 - S as f32 / 2.0;
            let dy = y as f32 + 0.5 - S as f32 / 2.0;
            let dist = (dx * dx + dy * dy).sqrt();
            let edge = S as f32 / 2.0 - 1.0;
            let a = if dist <= edge - 1.0 {
                255
            } else if dist <= edge {
                ((edge - dist) * 255.0) as u8
            } else {
                0
            };
            rgba.extend_from_slice(&[r, g, b, a]);
        }
    }
    tauri::image::Image::new_owned(rgba, S as u32, S as u32)
}

fn tooltip(phones: &[Phone]) -> String {
    let online = phones.iter().filter(|p| p.online).count();
    match online {
        0 => "Phone Input — no phone connected".to_owned(),
        1 => format!("Phone Input — {} online", phones.iter().find(|p| p.online).map(|p| p.name.as_str()).unwrap_or("phone")),
        n => format!("Phone Input — {n} phones online"),
    }
}

fn show_window(app: &AppHandle) {
    if let Some(win) = app.get_webview_window("main") {
        let _ = win.show();
        let _ = win.unminimize();
        let _ = win.set_focus();
    }
}

#[tauri::command]
async fn pairing_link(state: State<'_, App>) -> Result<Option<String>, String> {
    let receiver = wait_for_receiver(&state).await.map_err(|e| e.to_string())?;
    Ok(receiver.pairing_link())
}

#[tauri::command]
async fn pair_again(state: State<'_, App>) -> Result<String, String> {
    let receiver = wait_for_receiver(&state).await.map_err(|e| e.to_string())?;
    receiver.pair_again().await.map_err(|e| e.to_string())
}

#[tauri::command]
fn qr(link: String) -> Result<String, String> {
    qr_svg(&link).map_err(|e| e.to_string())
}

#[tauri::command]
async fn notices(state: State<'_, App>) -> Result<Vec<Notice>, String> {
    let receiver = wait_for_receiver(&state).await.map_err(|e| e.to_string())?;
    Ok(receiver.notices())
}

#[tauri::command]
async fn phones(state: State<'_, App>) -> Result<Vec<Phone>, String> {
    let receiver = wait_for_receiver(&state).await.map_err(|e| e.to_string())?;
    Ok(receiver.phones())
}

/// The receiver starts with the app; a command that arrives first waits a moment for it.
async fn wait_for_receiver(state: &App) -> anyhow::Result<Arc<Receiver>> {
    for _ in 0..100 {
        if let Some(r) = state.receiver.lock().unwrap_or_else(|e| e.into_inner()).clone() {
            return Ok(r);
        }
        tokio::time::sleep(Duration::from_millis(100)).await;
    }
    anyhow::bail!("the receiver isn't starting")
}

fn refresh_tray(app: &AppHandle, phones: &[Phone]) {
    if let Some(tray) = app.tray_by_id("main") {
        let _ = tray.set_icon(Some(tray_icon(phones.iter().any(|p| p.online))));
        let _ = tray.set_tooltip(Some(tooltip(phones)));
    }
}

#[cfg_attr(mobile, tauri::mobile_entry_point)]
pub fn run() {
    tracing_subscriber::fmt()
        .with_env_filter(tracing_subscriber::EnvFilter::try_from_default_env().unwrap_or_else(|_| "info,iroh=warn".into()))
        .with_target(false)
        .init();

    tauri::Builder::default()
        .plugin(tauri_plugin_opener::init())
        .manage(App { receiver: Mutex::new(None), starting: Mutex::new(false) })
        .invoke_handler(tauri::generate_handler![pairing_link, pair_again, qr, phones, notices])
        .setup(|app| {
            let handle = app.handle().clone();

            let show = MenuItem::with_id(app, "show", "Show window", true, None::<&str>)?;
            let quit = MenuItem::with_id(app, "quit", "Quit", true, None::<&str>)?;
            let menu = Menu::with_items(app, &[&show, &quit])?;
            TrayIconBuilder::with_id("main")
                .icon(tray_icon(false))
                .tooltip("Phone Input — starting…")
                .menu(&menu)
                .show_menu_on_left_click(false)
                .on_menu_event(|app, event| match event.id.as_ref() {
                    "show" => show_window(app),
                    "quit" => {
                        let state = app.state::<App>();
                        if let Some(r) = state.receiver.lock().unwrap_or_else(|e| e.into_inner()).clone() {
                            tauri::async_runtime::spawn(async move { r.shutdown().await });
                        }
                        app.exit(0);
                    }
                    _ => {}
                })
                .on_tray_icon_event(|tray, event| {
                    if let TrayIconEvent::Click { button: MouseButton::Left, button_state: MouseButtonState::Up, .. } = event {
                        show_window(tray.app_handle());
                    }
                })
                .build(app)?;

            // The receiver: one per app, started once.
            {
                let state = app.state::<App>();
                *state.starting.lock().unwrap_or_else(|e| e.into_inner()) = true;
            }
            tauri::async_runtime::spawn(async move {
                let receiver = match Receiver::start_default().await {
                    Ok(r) => r,
                    Err(e) => {
                        tracing::error!("the receiver couldn't start: {e}");
                        let _ = handle.emit("error", format!("The receiver couldn't start: {e}"));
                        return;
                    }
                };
                {
                    let state = handle.state::<App>();
                    *state.receiver.lock().unwrap_or_else(|e| e.into_inner()) = Some(receiver.clone());
                }
                let _ = handle.emit("ready", ());
                let _ = handle.emit("notice", receiver.note_public(Notice::now(format!("This PC is \"{}\"; scan the code with Phone Input on the phone.", receiver.device_name()))));
                let _ = handle.emit("notice", receiver.note_public(Notice::now(format!("Text is typed through {}.", receiver.text_input()))));
                // The window opens once the receiver is up, so the QR code is there at once.
                show_window(&handle);
                let mut events = receiver.node().events();
                loop {
                    if let Some(event) = next_event(&mut events, Duration::from_secs(30)).await {
                        if let Some(notice) = receiver.handle(event) {
                            tracing::info!("{}", notice.text);
                            let _ = handle.emit("notice", notice);
                        }
                    }
                    let phones = receiver.phones();
                    let _ = handle.emit("phones", phones.clone());
                    refresh_tray(&handle, &phones);
                }
            });

            Ok(())
        })
        .run(tauri::generate_context!())
        .expect("error while running Phone Input")
}
