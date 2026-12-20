//! Start the loopback decrypt proxy and keep it alive for inspection.
//!
//! ```text
//! cargo run -p fp-playback --example proxy_probe -- <encrypted-url> <key-hex>
//! ```

fn main() -> Result<(), Box<dyn std::error::Error>> {
    let args: Vec<String> = std::env::args().collect();
    let url = args.get(1).ok_or("usage: proxy_probe <url> <key>")?;
    let key = args.get(2).ok_or("usage: proxy_probe <url> <key>")?;
    let rt = tokio::runtime::Runtime::new()?;
    let server = rt.block_on(fp_media::DecryptServer::start())?;
    let proxy = rt.block_on(server.register(url, key))?;
    println!("{proxy}");
    std::thread::sleep(std::time::Duration::from_secs(120));
    Ok(())
}
