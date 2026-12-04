// SPDX-License-Identifier: GPL-3.0-or-later
//! `phone-input-pc`: the terminal front end of the receiver. Prints the
//! pairing QR code and what the phones do; Ctrl+C quits. The desktop app
//! (`phone-input-pc-gui`) shows the same on a window and a tray icon.
//!
//! Two commands don't start the receiver, for trying this PC's input paths:
//!   phone-input-pc info             how text will be typed here
//!   phone-input-pc type "some text" types it into the focused window, as the phone would

use std::sync::Arc;
use std::time::Duration;

use anyhow::Result;
use phone_input_pc::{Receiver, next_event, print_qr};

fn main() -> Result<()> {
    tracing_subscriber::fmt()
        .with_env_filter(tracing_subscriber::EnvFilter::try_from_default_env().unwrap_or_else(|_| "info,iroh=warn".into()))
        .with_target(false)
        .init();
    let rt = tokio::runtime::Builder::new_multi_thread().enable_all().build()?;
    rt.block_on(run())
}

async fn run() -> Result<()> {
    let args: Vec<String> = std::env::args().skip(1).collect();
    match args.first().map(String::as_str) {
        Some("info") => {
            let text = phone_input_pc::text_input().await;
            println!("Text input: {text}");
            let injector = phone_input_pc::inject::Injector::new();
            println!("Mouse and keys: {}", if injector.probe().is_ok() { "ok" } else { "no input device (on Linux: /dev/uinput not writable, and no Wayland input path)" });
            #[cfg(target_os = "linux")]
            {
                use phone_input_pc::inject::Injector;
                let w = Injector::new().wayland();
                if let Some(w) = w {
                    match w.focused_app_id() {
                        Some(app) => println!("Focused now: {app:?}; text for it goes as {}", if w.keys_for_focused_app() { "keys" } else { "a paste" }),
                        None => println!("The compositor does not say which window is focused; text goes as a paste."),
                    }
                }
            }
            return Ok(());
        }
        Some("type") => {
            let text = args.get(1).cloned().unwrap_or_default();
            let injector = phone_input_pc::inject::Injector::new();
            return match injector.type_text(&text) {
                Ok(true) => Ok(()),
                Ok(false) => anyhow::bail!("no way to type text as a keyboard in this session (text would be pasted)"),
                Err(e) => anyhow::bail!("{e}"),
            };
        }
        // `type-pieces a b c`: each argument typed as the phone sends it, one piece per
        // change of its field, as fast as the receiver gets them — for seeing dropped keys.
        Some("type-pieces") => {
            let injector = phone_input_pc::inject::Injector::new();
            for piece in &args[1..] {
                match injector.type_text(piece) {
                    Ok(true) => {}
                    Ok(false) => anyhow::bail!("no way to type {piece:?} as a keyboard in this session"),
                    Err(e) => anyhow::bail!("{e}"),
                }
                std::thread::sleep(Duration::from_millis(5));
            }
            return Ok(());
        }
        _ => {}
    }
    let receiver: Arc<Receiver> = Receiver::start_default().await?;
    println!("Phone Input for PC {} — this PC is \"{}\" ({})", env!("CARGO_PKG_VERSION"), receiver.device_name(), std::env::consts::OS);
    if let Some(link) = receiver.pairing_link() {
        print_qr(&link);
    }
    println!("Waiting for the phone…  (Ctrl+C quits)\n");

    let mut events = receiver.node().events();
    loop {
        tokio::select! {
            event = next_event(&mut events, Duration::from_secs(3600)) => {
                if let Some(event) = event {
                    if let Some(notice) = receiver.handle(event) {
                        println!("{} {}", notice.time, notice.text);
                    }
                }
            }
            _ = tokio::signal::ctrl_c() => {
                println!("\nShutting down.");
                receiver.shutdown().await;
                return Ok(());
            }
        }
    }
}
