mod agentctl;
mod auth;
mod cfg;
mod ext;
mod http;
mod llm;
mod ocr;
mod podcast;
mod pyjson;
mod render;
mod search;
mod store;
mod todo;
mod util;
mod web;
#[cfg(test)]
mod tests;
pub mod selftest;

fn main() {
    let args: Vec<String> = std::env::args().skip(1).collect();
    if args == ["--selftest"] {
        selftest::run();
        println!("selftest ok");
        return;
    }
    if args.len() == 3 && args[0] == "--render" {
        // dev helper for the PNG parity diff: ink-server --render note.json out.png
        let doc = util::read_json(std::path::Path::new(&args[1])).expect("note json");
        render::render(&doc, std::path::Path::new(&args[2])).expect("render");
        return;
    }
    if args.len() == 3 && args[0] == "--site2pdf" {
        // used by `ink web2pdf`: ink-server --site2pdf SITEDIR out.pdf (same renderer as the Look path)
        ocr::site_to_pdf(std::path::Path::new(&args[1]), std::path::Path::new(&args[2])).expect("site2pdf");
        return;
    }
    // hand big buffers back to the OS after each render (page images are tens of MB)
    unsafe { libc::mallopt(libc::M_MMAP_THRESHOLD, 1 << 20); libc::mallopt(libc::M_ARENA_MAX, 2); }
    let c = cfg::cfg();
    let _ = std::fs::create_dir_all(&c.root);
    std::thread::spawn(ocr::ocr_worker);
    // give freed heap (parsed notes, page images) back to the OS: idle RSS stays small
    std::thread::spawn(|| loop { std::thread::sleep(std::time::Duration::from_secs(10)); unsafe { libc::malloc_trim(0); } });
    let bind = std::env::var("INK_BIND").ok().filter(|v| !v.is_empty()).unwrap_or_else(|| "127.0.0.1".into());
    let l = std::net::TcpListener::bind((bind.as_str(), c.port)).expect("bind");
    eprintln!("ink-server listening on {}:{} root={}", bind, c.port, c.root.display());
    http::serve(l);
}
