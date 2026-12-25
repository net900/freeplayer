//! Probe a SourceProtocol v1 gateway from the command line.
//!
//! This is the first runnable artifact of the Rust client: it exercises the
//! same `fp-protocol` code the UI will use, so a gateway can be checked
//! without Flutter.
//!
//! ```text
//! fp-cli --base http://127.0.0.1:8080 sources
//! fp-cli --base http://127.0.0.1:8080 --source hongguo feed --limit 5
//! fp-cli --base http://127.0.0.1:8080 --source hongguo play 123 456
//! ```

use std::error::Error;

use clap::{Parser, Subcommand};
use fp_protocol::page_types::client_pages_header;
use fp_protocol::{GatewayClient, PlayRequest};

#[derive(Debug, Parser)]
#[command(name = "fp-cli", about = "Probe a SourceProtocol v1 gateway", version)]
struct Cli {
    /// Gateway origin, optionally under a path (e.g. http://host/app).
    #[arg(long, env = "FP_BASE")]
    base: String,

    #[arg(long, default_value = "freeplayer2-cli")]
    client_id: String,

    /// Default request timeout, in seconds.
    #[arg(long, default_value_t = 15)]
    timeout: u64,

    /// Source id for the per-source commands.
    #[arg(long)]
    source: Option<String>,

    #[command(subcommand)]
    command: Command,
}

#[derive(Debug, Subcommand)]
enum Command {
    /// GET /v1/meta
    Meta,
    /// GET /v1/sources (or the base address itself when it has a path)
    Sources,
    /// GET /v1/<source>/ui
    Ui,
    /// GET /v1/<source>/feed
    Feed {
        #[arg(long)]
        channel: Option<String>,
        #[arg(long)]
        cursor: Option<String>,
        #[arg(long, default_value_t = 20)]
        limit: i64,
    },
    /// GET /v1/<source>/search
    Search {
        query: String,
        #[arg(long)]
        cursor: Option<String>,
        #[arg(long, default_value_t = 20)]
        limit: i64,
        #[arg(long, default_value_t = 0)]
        tab_type: i64,
    },
    /// GET /v1/<source>/detail/<item>
    Detail { item_id: String },
    /// GET /v1/<source>/episodes/<item>
    Episodes {
        item_id: String,
        #[arg(long)]
        cursor: Option<String>,
    },
    /// POST /v1/<source>/play
    Play {
        item_id: String,
        episode_id: String,
        #[arg(long, default_value = "auto")]
        quality: String,
        #[arg(long, default_value_t = 0)]
        max_height: i64,
        #[arg(long)]
        prewarm: bool,
        #[arg(long)]
        transcode: bool,
        #[arg(long = "skip-warm")]
        skip_warm: bool,
        #[arg(long)]
        preview: bool,
    },
    /// GET /v1/<source>/rank
    Rank {
        #[arg(long = "type")]
        kind: Option<String>,
        #[arg(long)]
        sub: Option<String>,
        #[arg(long)]
        panel: Option<String>,
        #[arg(long)]
        time: Option<String>,
        #[arg(long)]
        filter: Option<String>,
        #[arg(long)]
        cursor: Option<String>,
        #[arg(long, default_value_t = 20)]
        limit: i64,
    },
    /// GET /v1/<source>/comments
    Comments {
        item_id: String,
        #[arg(long)]
        episode_id: Option<String>,
        #[arg(long, default_value = "comment")]
        kind: String,
        #[arg(long)]
        cursor: Option<String>,
        #[arg(long, default_value_t = 20)]
        limit: i64,
    },
    /// GET /v1/<source>/danmaku
    Danmaku {
        item_id: String,
        #[arg(long)]
        episode_id: String,
        #[arg(long, default_value_t = 0)]
        duration: i64,
        #[arg(long, default_value_t = 0)]
        offset: i64,
    },
    /// GET /v1/<source>/tabs
    Tabs,
    /// GET /v1/<source>/stats
    Stats {
        ids: Vec<String>,
        #[arg(long)]
        vid: Option<String>,
    },
    /// GET /v1/<source>/progress
    Progress { item_id: String },
    /// GET /v1/<source>/endpoints
    Endpoints,
}

#[tokio::main]
async fn main() {
    env_logger::Builder::from_env(env_logger::Env::default().default_filter_or("warn")).init();
    if let Err(error) = run().await {
        eprintln!("error: {error}");
        std::process::exit(1);
    }
}

async fn run() -> Result<(), Box<dyn Error>> {
    let cli = Cli::parse();
    let client = GatewayClient::new(&cli.base, cli.client_id.clone())?
        .with_timeout(std::time::Duration::from_secs(cli.timeout));

    match &cli.command {
        Command::Meta => print(&client.meta().await?),
        Command::Sources => print(&client.sources().await?),
        Command::Ui => {
            let source = source(&cli)?;
            let pages = client_pages_header();
            let pages: Vec<&str> = pages.split(',').collect();
            print(&client.ui(source, &pages).await?)
        }
        Command::Feed {
            channel,
            cursor,
            limit,
        } => {
            let source = source(&cli)?;
            print(
                &client
                    .feed(source, channel.as_deref(), cursor.as_deref(), *limit, false)
                    .await?,
            )
        }
        Command::Search {
            query,
            cursor,
            limit,
            tab_type,
        } => {
            let source = source(&cli)?;
            print(
                &client
                    .search(source, query, cursor.as_deref(), *limit, *tab_type)
                    .await?,
            )
        }
        Command::Detail { item_id } => {
            let source = source(&cli)?;
            print(&client.detail(source, item_id).await?)
        }
        Command::Episodes { item_id, cursor } => {
            let source = source(&cli)?;
            print(&client.episodes(source, item_id, cursor.as_deref()).await?)
        }
        Command::Play {
            item_id,
            episode_id,
            quality,
            max_height,
            prewarm,
            transcode,
            skip_warm,
            preview,
        } => {
            let source = source(&cli)?;
            let request = PlayRequest {
                quality: quality.clone(),
                max_height: *max_height,
                prewarm: *prewarm,
                transcode: *transcode,
                skip_warm: *skip_warm,
                preview: *preview,
                ..PlayRequest::new(item_id.as_str(), episode_id.as_str())
            };
            print(&client.play(source, &request).await?)
        }
        Command::Rank {
            kind,
            sub,
            panel,
            time,
            filter,
            cursor,
            limit,
        } => {
            let source = source(&cli)?;
            print(
                &client
                    .rank(
                        source,
                        kind.as_deref(),
                        sub.as_deref(),
                        panel.as_deref(),
                        time.as_deref(),
                        filter.as_deref(),
                        cursor.as_deref(),
                        *limit,
                    )
                    .await?,
            )
        }
        Command::Comments {
            item_id,
            episode_id,
            kind,
            cursor,
            limit,
        } => {
            let source = source(&cli)?;
            print(
                &client
                    .comments(
                        source,
                        item_id,
                        episode_id.as_deref(),
                        kind,
                        cursor.as_deref(),
                        *limit,
                    )
                    .await?,
            )
        }
        Command::Danmaku {
            item_id,
            episode_id,
            duration,
            offset,
        } => {
            let source = source(&cli)?;
            print(
                &client
                    .danmaku(source, item_id, episode_id, *duration, *offset)
                    .await?,
            )
        }
        Command::Tabs => {
            let source = source(&cli)?;
            print(&client.tabs(source).await?)
        }
        Command::Stats { ids, vid } => {
            let source = source(&cli)?;
            let ids: Vec<&str> = ids.iter().map(String::as_str).collect();
            print(&client.stats(source, &ids, vid.as_deref()).await?)
        }
        Command::Progress { item_id } => {
            let source = source(&cli)?;
            print(&client.progress(source, item_id).await?)
        }
        Command::Endpoints => {
            let source = source(&cli)?;
            print(&client.endpoints(source).await?)
        }
    }
}

fn source(cli: &Cli) -> Result<&str, Box<dyn Error>> {
    cli.source
        .as_deref()
        .ok_or_else(|| "--source is required for this command".into())
}

fn print<T: serde::Serialize>(value: &T) -> Result<(), Box<dyn Error>> {
    println!("{}", serde_json::to_string_pretty(value)?);
    Ok(())
}
