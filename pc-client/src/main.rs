// SPDX-License-Identifier: GPL-3.0-or-later
//! `phone-input-pc`: the terminal front end of the receiver. Prints the
//! pairing QR code and what the phones do; Ctrl+C quits. The desktop app
//! (`phone-input-pc-gui`) shows the same on a window and a tray icon.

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
