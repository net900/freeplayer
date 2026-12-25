//! Inspect CENC box rewrites for a local file.
//!
//! ```text
//! cargo run -p fp-cenc --example inspect -- <encrypted.mp4> <key-hex>
//! ```

fn main() -> Result<(), Box<dyn std::error::Error>> {
    let args: Vec<String> = std::env::args().collect();
    let path = args.get(1).ok_or("usage: inspect <file> <key-hex>")?;
    let key_hex = args.get(2).ok_or("usage: inspect <file> <key-hex>")?;
    let key = (0..key_hex.len())
        .step_by(2)
        .map(|i| u8::from_str_radix(&key_hex[i..i + 2], 16))
        .collect::<Result<Vec<_>, _>>()?;
    let data = std::fs::read(path)?;
    let index = fp_cenc::parse_index(&data, data.len() as i64)?;
    println!(
        "samples={} rewrites={}",
        index.samples.len(),
        index.rewrites.len()
    );
    for rewrite in &index.rewrites {
        let at = rewrite.offset as usize;
        let current = data.get(at..at + 4).unwrap_or_default();
        println!(
            "{} -> {} (was {})",
            rewrite.offset,
            String::from_utf8_lossy(&rewrite.value),
            String::from_utf8_lossy(current)
        );
    }
    let out = fp_cenc::decrypt(&data, &key)?;
    println!(
        "decrypted: encv={} hvc1={} sinf={} free={}",
        find(&out, b"encv").is_some(),
        find(&out, b"hvc1").is_some(),
        find(&out, b"sinf").is_some(),
        find(&out, b"free").is_some()
    );
    Ok(())
}

fn find(data: &[u8], needle: &[u8]) -> Option<usize> {
    data.windows(needle.len())
        .position(|window| window == needle)
}
