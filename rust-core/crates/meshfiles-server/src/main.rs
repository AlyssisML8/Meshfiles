use std::fs;
use std::path::PathBuf;

use clap::Parser;
use meshfiles_core::pairing::PairingLink;
use meshfiles_core::start_server;
use meshfiles_core::types::{ServerConfig, SharedRoot};
use serde::Deserialize;

#[derive(Debug, Parser)]
#[command(name = "meshfiles-server", about = "Standalone MeshFiles Tailscale file & search daemon")]
struct Args {
    /// Optional TOML or JSON configuration file path
    #[arg(long)]
    config: Option<PathBuf>,

    #[arg(long, default_value = "0.0.0.0")]
    bind: String,

    #[arg(long, default_value_t = 8440)]
    port: u16,

    /// Shared authentication token (also via MESHFILES_TOKEN env var)
    #[arg(long, env = "MESHFILES_TOKEN")]
    token: Option<String>,

    #[arg(long, default_value = "mesh-node")]
    alias: String,

    /// Address other devices reach this server at: a Tailscale IP or a MagicDNS name
    #[arg(long, default_value = "")]
    address: String,

    /// MagicDNS name for pairing links (e.g. mybox.tail1234.ts.net)
    #[arg(long)]
    host: Option<String>,

    /// Print the meshfiles://pair?... link and an ASCII QR code, then exit
    #[arg(long, default_value_t = false)]
    print_pair: bool,

    /// Repeatable shared root directory (format: path or id=label=path)
    #[arg(long = "root")]
    roots: Vec<String>,

    #[arg(long, default_value = "./meshfiles-state")]
    state_dir: String,

    #[arg(long, default_value_t = false)]
    rooted: bool,

    /// Allow connections from non-Tailscale LAN addresses (default: Tailscale + loopback only)
    #[arg(long, default_value_t = false)]
    allow_lan: bool,

    /// Maximum number of indexed entries (default: 200000; raise for large trees like Termux home+usr)
    #[arg(long)]
    max_entries: Option<usize>,

    /// Periodic background reindex interval in seconds (default: 120; 0 disables periodic reindex)
    #[arg(long)]
    reindex_interval: Option<u64>,
}

#[derive(Debug, Deserialize)]
struct FileConfig {
    bind_addr: Option<String>,
    port: Option<u16>,
    auth_token: Option<String>,
    device_alias: Option<String>,
    advertised_address: Option<String>,
    shared_roots: Option<Vec<SharedRoot>>,
    state_dir: Option<String>,
    is_rooted: Option<bool>,
    allow_non_tailscale_lan: Option<bool>,
    max_index_entries: Option<usize>,
    reindex_interval_secs: Option<u64>,
    excluded_paths: Option<Vec<String>>,
}

fn parse_root(spec: &str, idx: usize) -> SharedRoot {
    let parts: Vec<&str> = spec.splitn(3, '=').collect();
    if parts.len() == 3 {
        SharedRoot {
            id: parts[0].to_string(),
            label: parts[1].to_string(),
            path: parts[2].to_string(),
            read_only: false,
        }
    } else {
        let p = PathBuf::from(spec);
        let label = p
            .file_name()
            .map(|n| n.to_string_lossy().to_string())
            .unwrap_or_else(|| format!("Root {idx}"));
        SharedRoot {
            id: format!("root{idx}"),
            label,
            path: spec.to_string(),
            read_only: false,
        }
    }
}

/// Builds the pairing link from CLI/config values and prints it with a terminal QR code.
fn print_pairing(
    alias: &str,
    host: Option<&str>,
    address: &str,
    port: u16,
    token: &str,
) -> Result<(), Box<dyn std::error::Error>> {
    let (mut host, mut ip) = (host.map(str::to_owned), None::<String>);
    let address = address.trim();
    if !address.is_empty() {
        if address.parse::<std::net::IpAddr>().is_ok() {
            ip = Some(address.to_owned());
        } else if host.is_none() {
            host = Some(address.to_owned());
        }
    }
    let link = PairingLink::new(alias, host.as_deref(), ip.as_deref(), port, token)
        .map_err(|e| format!("cannot build pairing link: {e} (pass --address <tailscale-ip> and/or --host <magicdns-name>)"))?;
    let uri = link.to_uri();
    let qr = qrcode::QrCode::with_error_correction_level(uri.as_bytes(), qrcode::EcLevel::M)
        .map_err(|e| format!("cannot render QR code: {e}"))?;
    let art = qr
        .render::<qrcode::render::unicode::Dense1x2>()
        .dark_color(qrcode::render::unicode::Dense1x2::Light)
        .light_color(qrcode::render::unicode::Dense1x2::Dark)
        .quiet_zone(true)
        .build();
    println!("{uri}\n\n{art}\n\nScan with MeshFiles > Add device > Scan QR. The link contains your auth token: keep it private.");
    Ok(())
}

#[tokio::main]
async fn main() -> Result<(), Box<dyn std::error::Error>> {
    tracing_subscriber::fmt()
        .with_env_filter(
            tracing_subscriber::EnvFilter::try_from_default_env()
                .unwrap_or_else(|_| "meshfiles_server=info,meshfiles_core=info".into()),
        )
        .init();

    let args = Args::parse();
    let file_cfg: Option<FileConfig> = if let Some(cfg_path) = &args.config {
        let raw = fs::read_to_string(cfg_path)?;
        if cfg_path.extension().and_then(|e| e.to_str()) == Some("json") {
            Some(serde_json::from_str(&raw)?)
        } else {
            Some(toml::from_str(&raw)?)
        }
    } else {
        None
    };

    let bind_addr = file_cfg
        .as_ref()
        .and_then(|c| c.bind_addr.clone())
        .unwrap_or(args.bind);
    let port = file_cfg.as_ref().and_then(|c| c.port).unwrap_or(args.port);
    let auth_token = args
        .token
        .or_else(|| file_cfg.as_ref().and_then(|c| c.auth_token.clone()))
        .unwrap_or_default();
    if auth_token.is_empty() {
        return Err("missing auth token: pass --token, set MESHFILES_TOKEN, or set auth_token in config".into());
    }

    let device_alias = file_cfg
        .as_ref()
        .and_then(|c| c.device_alias.clone())
        .unwrap_or(args.alias);
    let advertised_address = file_cfg
        .as_ref()
        .and_then(|c| c.advertised_address.clone())
        .unwrap_or(args.address);
    if args.print_pair {
        print_pairing(&device_alias, args.host.as_deref(), &advertised_address, port, &auth_token)?;
        return Ok(());
    }
    let state_dir = file_cfg
        .as_ref()
        .and_then(|c| c.state_dir.clone())
        .unwrap_or(args.state_dir);
    let is_rooted = file_cfg
        .as_ref()
        .and_then(|c| c.is_rooted)
        .unwrap_or(args.rooted);
    let allow_non_tailscale_lan = file_cfg
        .as_ref()
        .and_then(|c| c.allow_non_tailscale_lan)
        .unwrap_or(args.allow_lan);
    let max_index_entries = args
        .max_entries
        .or_else(|| file_cfg.as_ref().and_then(|c| c.max_index_entries))
        .filter(|&n| n > 0);
    let reindex_interval_secs = args
        .reindex_interval
        .or_else(|| file_cfg.as_ref().and_then(|c| c.reindex_interval_secs))
        .unwrap_or(120);
    let excluded_paths = file_cfg
        .as_ref()
        .and_then(|c| c.excluded_paths.clone())
        .unwrap_or_default();

    let shared_roots = if !args.roots.is_empty() {
        args.roots
            .iter()
            .enumerate()
            .map(|(i, s)| parse_root(s, i))
            .collect()
    } else if let Some(roots) = file_cfg.and_then(|c| c.shared_roots) {
        roots
    } else {
        return Err("at least one --root directory or shared_roots config entry is required".into());
    };

    fs::create_dir_all(&state_dir)?;

    let cfg = ServerConfig {
        bind_addr,
        port,
        auth_token,
        device_alias: device_alias.clone(),
        advertised_address,
        shared_roots,
        state_dir,
        is_rooted,
        allow_root_su: false,
        share_root_with_peers: false,
        allow_non_tailscale_lan,
        max_index_entries,
        excluded_paths,
    };

    let mut running = start_server(cfg).await?;
    tracing::info!(
        alias = %device_alias,
        addr = %running.local_addr(),
        max_entries = running.indexer.max_entries(),
        reindex_interval_secs,
        "meshfiles-server listening"
    );

    if reindex_interval_secs > 0 {
        let mut ticker = tokio::time::interval(std::time::Duration::from_secs(reindex_interval_secs));
        ticker.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Skip);
        // Consume the immediate first tick (start_server already triggered the initial scan).
        ticker.tick().await;
        loop {
            tokio::select! {
                _ = tokio::signal::ctrl_c() => break,
                _ = ticker.tick() => {
                    running.indexer.rebuild_in_background();
                }
            }
        }
    } else {
        tokio::signal::ctrl_c().await?;
    }
    tracing::info!("shutting down meshfiles-server");
    running.stop();
    Ok(())
}
