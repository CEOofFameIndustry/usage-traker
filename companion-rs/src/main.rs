// Usage traker — PC companion (Rust).
//
// Reads token counts AND active working time from the local logs of Claude Code, Codex and Gemini CLI,
// plus Antigravity quota from its running desktop app, encrypts a small numbers-only summary with
// AES-256-GCM, and posts it to a random ntfy.sh topic. The phone pairs once by the QR code (topic+key),
// so the relay only ever sees ciphertext. Wire format is identical to the Node version, so the same
// config.json keeps the existing pairing and the phone needs no changes.
//
//   usagetraker-sync            pair (first run) and keep syncing
//   usagetraker-sync --pair     show the pairing QR again
//   usagetraker-sync --once     send one update and exit
//   usagetraker-sync --install  start automatically at login (Linux systemd)
//   usagetraker-sync --reset    forget the pairing

use aes_gcm::aead::{Aead, KeyInit};
use aes_gcm::{Aes256Gcm, Key, Nonce};
use base64::prelude::*;
use chrono::{Local, TimeZone};
use flate2::write::GzEncoder;
use flate2::Compression;
use rand::RngCore;
use serde_json::{json, Value};
use std::collections::{HashMap, HashSet};
use std::fs;
use std::io::Write;
use std::path::{Path, PathBuf};
use std::sync::Arc;
use std::time::{Duration, SystemTime, UNIX_EPOCH};

const RELAY: &str = "https://ntfy.sh";
const DAYS: i64 = 30;
const INTERVAL: Duration = Duration::from_secs(300);
const HEARTBEAT_MS: i64 = 60 * 60_000;
const MAX_TURN_MS: i64 = 30 * 60 * 1000; // cap one turn/task so idle waits don't count as work

fn now_ms() -> i64 {
    SystemTime::now().duration_since(UNIX_EPOCH).unwrap().as_millis() as i64
}
fn window_start() -> i64 {
    now_ms() - DAYS * 86_400_000
}
fn home() -> PathBuf {
    std::env::var("HOME")
        .or_else(|_| std::env::var("USERPROFILE"))
        .map(PathBuf::from)
        .unwrap_or_else(|_| PathBuf::from("."))
}
fn config_dir() -> PathBuf {
    if let Ok(x) = std::env::var("XDG_CONFIG_HOME") {
        return PathBuf::from(x).join("usagetraker-sync");
    }
    if cfg!(target_os = "windows") {
        if let Ok(x) = std::env::var("APPDATA") {
            return PathBuf::from(x).join("usagetraker-sync");
        }
    }
    home().join(".config").join("usagetraker-sync")
}

// ───────────────────────────── config / pairing ─────────────────────────────

struct Config {
    topic: String,
    key: Vec<u8>,
    name: String,
    code: String,
}

fn load_config() -> Config {
    let path = config_dir().join("config.json");
    if let Ok(text) = fs::read_to_string(&path) {
        if let Ok(v) = serde_json::from_str::<Value>(&text) {
            let topic = v["topic"].as_str().unwrap_or("").to_string();
            let key_b64 = v["key"].as_str().unwrap_or("").to_string();
            let key = BASE64_URL_SAFE_NO_PAD.decode(&key_b64).unwrap_or_default();
            let name = v["name"].as_str().unwrap_or(&hostname()).to_string();
            if !topic.is_empty() && key.len() == 32 {
                let code = format!("ut1:{}:{}", topic, key_b64);
                return Config { topic, key, name, code };
            }
        }
    }
    // Fresh pairing, generated identically to the Node version.
    let alphabet: &[u8] = b"abcdefghijklmnopqrstuvwxyz0123456789";
    let mut rnd = [0u8; 20];
    rand::thread_rng().fill_bytes(&mut rnd);
    let topic: String = std::iter::once('u')
        .chain("t_".chars())
        .chain(rnd.iter().map(|b| alphabet[(*b as usize) % alphabet.len()] as char))
        .collect();
    let mut key = [0u8; 32];
    rand::thread_rng().fill_bytes(&mut key);
    let key_b64 = BASE64_URL_SAFE_NO_PAD.encode(key);
    let name = hostname();
    let cfg = Config { topic: topic.clone(), key: key.to_vec(), name: name.clone(), code: format!("ut1:{}:{}", topic, key_b64) };
    let _ = fs::create_dir_all(config_dir());
    let _ = fs::write(
        config_dir().join("config.json"),
        serde_json::to_string_pretty(&json!({"topic": topic, "key": key_b64, "name": name})).unwrap(),
    );
    cfg
}

fn hostname() -> String {
    std::env::var("HOSTNAME")
        .ok()
        .or_else(|| std::env::var("COMPUTERNAME").ok())
        .or_else(|| fs::read_to_string("/etc/hostname").ok().map(|s| s.trim().to_string()))
        .filter(|s| !s.is_empty())
        .unwrap_or_else(|| "PC".into())
}

// ───────────────────────────── crypto + publish ─────────────────────────────

/// base64( nonce[12] | ciphertext | tag[16] ) of gzip(JSON) — byte-identical to the Node version.
fn seal(obj: &Value, key: &[u8]) -> String {
    let mut gz = GzEncoder::new(Vec::new(), Compression::default());
    gz.write_all(serde_json::to_string(obj).unwrap().as_bytes()).unwrap();
    let plain = gz.finish().unwrap();

    let mut nonce_bytes = [0u8; 12];
    rand::thread_rng().fill_bytes(&mut nonce_bytes);
    let cipher = Aes256Gcm::new(Key::<Aes256Gcm>::from_slice(key));
    let ct = cipher.encrypt(Nonce::from_slice(&nonce_bytes), plain.as_ref()).expect("encrypt");

    let mut out = Vec::with_capacity(12 + ct.len());
    out.extend_from_slice(&nonce_bytes);
    out.extend_from_slice(&ct);
    BASE64_STANDARD.encode(out)
}

fn publish(cfg: &Config, summary: &Value) -> Result<(), String> {
    let body = seal(summary, &cfg.key);
    let connector = native_tls::TlsConnector::new().map_err(|e| e.to_string())?;
    let agent = ureq::AgentBuilder::new()
        .tls_connector(Arc::new(connector))
        .timeout(Duration::from_secs(30))
        .build();
    match agent
        .post(&format!("{}/{}", RELAY, cfg.topic))
        .set("X-Title", "ut")
        .set("X-Priority", "1")
        .send_string(&body)
    {
        Ok(_) => Ok(()),
        Err(ureq::Error::Status(code, _)) => Err(format!("relay {}", code)),
        Err(e) => Err(e.to_string()),
    }
}

// ───────────────────────────── aggregates ─────────────────────────────

#[derive(Default)]
struct Agg {
    days: HashMap<String, [i64; 4]>,   // yyyy-MM-dd -> [in, out, cache_read, cache_write]
    models: HashMap<String, [i64; 4]>,
    secs: HashMap<String, i64>,        // yyyy-MM-dd -> active seconds
}

struct Event {
    t: i64,
    model: String,
    tok: [i64; 4],
}

fn day_key(ms: i64) -> String {
    Local.timestamp_millis_opt(ms).single().map(|d| d.format("%Y-%m-%d").to_string()).unwrap_or_default()
}

impl Agg {
    fn add_tokens(&mut self, e: &Event) {
        if e.t < window_start() {
            return;
        }
        let total: i64 = e.tok.iter().sum();
        if total <= 0 {
            return;
        }
        let d = self.days.entry(day_key(e.t)).or_default();
        let m = self.models.entry(e.model.clone()).or_default();
        for i in 0..4 {
            d[i] += e.tok[i];
            m[i] += e.tok[i];
        }
    }
    fn add_time(&mut self, end_ms: i64, dur_ms: i64) {
        if end_ms < window_start() || dur_ms <= 0 {
            return;
        }
        // A single turn rarely means >30 min of real work. A longer gap means the agent was blocked
        // (waiting for your approval, or for exhausted limits to reset hours later) — cap it so that
        // idle time isn't counted as working time.
        let dur = dur_ms.min(MAX_TURN_MS);
        *self.secs.entry(day_key(end_ms)).or_insert(0) += dur / 1000;
    }
    fn is_empty(&self) -> bool {
        self.days.is_empty() && self.secs.is_empty()
    }
    fn to_json(&self) -> Value {
        json!({ "days": self.days, "models": self.models, "secs": self.secs })
    }
}

// ───────────────────────────── file walking ─────────────────────────────

fn walk(dir: &Path, ext: &str, out: &mut Vec<PathBuf>, depth: u32) {
    if depth > 6 {
        return;
    }
    if let Ok(entries) = fs::read_dir(dir) {
        for e in entries.flatten() {
            let p = e.path();
            if p.is_dir() {
                walk(&p, ext, out, depth + 1);
            } else if p.extension().and_then(|s| s.to_str()) == Some(ext) {
                out.push(p);
            }
        }
    }
}

fn recent_files(dirs: &[PathBuf], ext: &str) -> Vec<PathBuf> {
    let since = SystemTime::now() - Duration::from_secs(((DAYS + 1) * 86_400) as u64);
    let mut out = Vec::new();
    for d in dirs {
        walk(d, ext, &mut out, 0);
    }
    out.retain(|p| fs::metadata(p).and_then(|m| m.modified()).map(|t| t >= since).unwrap_or(false));
    out
}

fn parse_ts(v: &Value) -> i64 {
    // ISO-8601 string -> epoch ms.
    if let Some(s) = v.as_str() {
        if let Ok(dt) = chrono::DateTime::parse_from_rfc3339(s) {
            return dt.timestamp_millis();
        }
    }
    0
}

// Per-file read state: offset plus reader-specific bits, kept in memory across cycles.
#[derive(Default)]
struct FileState {
    offset: u64,
    // claude
    seen: HashSet<String>,
    last_user: i64,
    // codex
    model: String,
    prev: HashMap<String, i64>,
    task_start: i64,
    // gemini
    mtime: i64,
    agg: Agg,
}

type Cache = HashMap<PathBuf, FileState>;

/// Reads new whole lines appended since `offset`, calling `f` per line. Leaves a trailing partial line.
fn read_new_lines(path: &Path, st: &mut FileState, mut f: impl FnMut(&[u8], &mut FileState)) {
    let size = match fs::metadata(path) {
        Ok(m) => m.len(),
        Err(_) => return,
    };
    if size < st.offset {
        *st = FileState::default(); // rotated/truncated
    }
    if size <= st.offset {
        return;
    }
    use std::io::{BufRead, BufReader, Seek, SeekFrom};
    let mut file = match fs::File::open(path) {
        Ok(x) => x,
        Err(_) => return,
    };
    if file.seek(SeekFrom::Start(st.offset)).is_err() {
        return;
    }
    let mut reader = BufReader::with_capacity(1 << 20, file);
    let mut buf = Vec::new();
    loop {
        buf.clear();
        match reader.read_until(b'\n', &mut buf) {
            Ok(0) => break,
            Ok(n) => {
                if buf.last() != Some(&b'\n') {
                    break; // partial trailing line; re-read next cycle
                }
                st.offset += n as u64;
                let line = &buf[..n - 1];
                f(line, st);
            }
            Err(_) => break,
        }
    }
}

// ───────────────────────────── Claude ─────────────────────────────

fn claude_agg(cache: &mut Cache) -> Agg {
    let mut dirs = vec![home().join(".claude/projects"), home().join(".config/claude/projects")];
    if let Ok(x) = std::env::var("CLAUDE_CONFIG_DIR") {
        dirs.push(PathBuf::from(x).join("projects"));
    }
    let mut total = Agg::default();
    for path in recent_files(&dirs, "jsonl") {
        let st = cache.entry(path.clone()).or_default();
        read_new_lines(&path, st, |line, st| {
            // Cheap reject: assistant usage lines contain output_tokens; user lines carry "role":"user".
            if !contains(line, b"\"output_tokens\"") {
                // Still track user timestamps for the active-time span.
                if contains(line, b"\"type\":\"user\"") {
                    if let Ok(v) = serde_json::from_slice::<Value>(line) {
                        if v["type"] == "user" && v["isSidechain"] != true {
                            let t = parse_ts(&v["timestamp"]);
                            if t > 0 {
                                st.last_user = t;
                            }
                        }
                    }
                }
                return;
            }
            let v: Value = match serde_json::from_slice(line) {
                Ok(x) => x,
                Err(_) => return,
            };
            if v["type"] != "assistant" {
                return;
            }
            let u = &v["message"]["usage"];
            if !u.is_object() {
                return;
            }
            let t = parse_ts(&v["timestamp"]);
            // Active time: user prompt -> this assistant reply.
            if st.last_user > 0 {
                st.agg.add_time(t, t - st.last_user);
                st.last_user = 0;
            }
            let id = match v["message"]["id"].as_str() {
                Some(mid) => format!("{}:{}", mid, v["requestId"].as_str().unwrap_or("")),
                None => String::new(),
            };
            if !id.is_empty() {
                if st.seen.contains(&id) {
                    return;
                }
                st.seen.insert(id);
            }
            let e = Event {
                t,
                model: v["message"]["model"].as_str().unwrap_or("claude").to_string(),
                tok: [
                    u["input_tokens"].as_i64().unwrap_or(0),
                    u["output_tokens"].as_i64().unwrap_or(0),
                    u["cache_read_input_tokens"].as_i64().unwrap_or(0),
                    u["cache_creation_input_tokens"].as_i64().unwrap_or(0),
                ],
            };
            st.agg.add_tokens(&e);
        });
        merge(&mut total, &cache[&path].agg);
    }
    total
}

// ───────────────────────────── Codex ─────────────────────────────

fn codex_agg(cache: &mut Cache) -> Agg {
    let base = std::env::var("CODEX_HOME").map(PathBuf::from).unwrap_or_else(|_| home().join(".codex"));
    let mut total = Agg::default();
    for path in recent_files(&[base.join("sessions")], "jsonl") {
        let st = cache.entry(path.clone()).or_default();
        if st.model.is_empty() {
            st.model = "codex".into();
        }
        read_new_lines(&path, st, |line, st| {
            if !contains(line, b"turn_context") && !contains(line, b"token_count")
                && !contains(line, b"task_started") && !contains(line, b"task_complete")
            {
                return;
            }
            let v: Value = match serde_json::from_slice(line) {
                Ok(x) => x,
                Err(_) => return,
            };
            let t = parse_ts(&v["timestamp"]);
            let pt = v["payload"]["type"].as_str().unwrap_or("");
            if v["type"] == "turn_context" {
                if let Some(m) = v["payload"]["model"].as_str() {
                    st.model = m.to_string();
                }
                return;
            }
            match pt {
                "task_started" => st.task_start = t,
                "task_complete" => {
                    if st.task_start > 0 {
                        st.agg.add_time(t, t - st.task_start);
                        st.task_start = 0;
                    }
                }
                "token_count" => {
                    let tot = &v["payload"]["info"]["total_token_usage"];
                    if !tot.is_object() {
                        return;
                    }
                    let get = |k: &str| tot[k].as_i64().unwrap_or(0);
                    let d = |k: &str, st: &FileState| (get(k) - st.prev.get(k).copied().unwrap_or(0)).max(0);
                    let cached = d("cached_input_tokens", st);
                    let e = Event {
                        t,
                        model: st.model.clone(),
                        tok: [
                            (d("input_tokens", st) - cached).max(0),
                            d("output_tokens", st),
                            cached,
                            d("cache_write_input_tokens", st),
                        ],
                    };
                    for k in ["input_tokens", "cached_input_tokens", "cache_write_input_tokens", "output_tokens"] {
                        st.prev.insert(k.to_string(), get(k));
                    }
                    st.agg.add_tokens(&e);
                }
                _ => {}
            }
        });
        merge(&mut total, &cache[&path].agg);
    }
    total
}

// ───────────────────────────── Gemini CLI ─────────────────────────────

fn gemini_agg(cache: &mut Cache) -> Agg {
    let mut total = Agg::default();
    for path in recent_files(&[home().join(".gemini/tmp")], "json") {
        let mtime = fs::metadata(&path)
            .and_then(|m| m.modified())
            .ok()
            .and_then(|t| t.duration_since(UNIX_EPOCH).ok())
            .map(|d| d.as_millis() as i64)
            .unwrap_or(0);
        let st = cache.entry(path.clone()).or_default();
        if st.mtime != mtime {
            st.mtime = mtime;
            st.agg = Agg::default();
            if let Ok(text) = fs::read_to_string(&path) {
                if let Ok(v) = serde_json::from_str::<Value>(&text) {
                    let mut last_user = 0i64;
                    if let Some(msgs) = v["messages"].as_array() {
                        for m in msgs {
                            let t = parse_ts(&m["timestamp"]);
                            let ty = m["type"].as_str().unwrap_or("");
                            if ty == "user" {
                                last_user = t;
                            }
                            if ty != "gemini" {
                                continue;
                            }
                            if last_user > 0 {
                                st.agg.add_time(t, t - last_user);
                                last_user = 0;
                            }
                            let k = &m["tokens"];
                            if !k.is_object() {
                                continue;
                            }
                            let cached = k["cached"].as_i64().unwrap_or(0);
                            let e = Event {
                                t,
                                model: m["model"].as_str().unwrap_or("gemini").to_string(),
                                tok: [
                                    (k["input"].as_i64().unwrap_or(0) - cached).max(0),
                                    k["output"].as_i64().unwrap_or(0) + k["thoughts"].as_i64().unwrap_or(0),
                                    cached,
                                    0,
                                ],
                            };
                            st.agg.add_tokens(&e);
                        }
                    }
                }
            }
        }
        merge(&mut total, &cache[&path].agg);
    }
    total
}

fn merge(dst: &mut Agg, src: &Agg) {
    for (k, v) in &src.days {
        let d = dst.days.entry(k.clone()).or_default();
        for i in 0..4 {
            d[i] += v[i];
        }
    }
    for (k, v) in &src.models {
        let d = dst.models.entry(k.clone()).or_default();
        for i in 0..4 {
            d[i] += v[i];
        }
    }
    for (k, v) in &src.secs {
        *dst.secs.entry(k.clone()).or_insert(0) += v;
    }
}

fn contains(hay: &[u8], needle: &[u8]) -> bool {
    hay.windows(needle.len()).any(|w| w == needle)
}

// ───────────────────────────── Antigravity (local app service) ─────────────────────────────

fn antigravity_windows() -> Option<Value> {
    if !cfg!(target_os = "linux") {
        return None; // quota discovery uses /proc; Windows/mac would need their own probe
    }
    let tokens = antigravity_tokens();
    if tokens.is_empty() {
        return None;
    }
    let ports = listen_ports();
    let connector = native_tls::TlsConnector::builder()
        .danger_accept_invalid_certs(true)
        .danger_accept_invalid_hostnames(true)
        .build()
        .ok()?;
    let agent = ureq::AgentBuilder::new()
        .tls_connector(Arc::new(connector))
        .timeout(Duration::from_secs(4))
        .build();
    for token in &tokens {
        for port in &ports {
            let url = format!(
                "https://127.0.0.1:{}/exa.language_server_pb.LanguageServerService/RetrieveUserQuotaSummary",
                port
            );
            let resp = agent
                .post(&url)
                .set("Content-Type", "application/json")
                .set("x-codeium-csrf-token", token)
                .set("Connect-Protocol-Version", "1")
                .send_string("{}");
            let text = match resp {
                Ok(r) => match r.into_string() {
                    Ok(x) => x,
                    Err(_) => continue,
                },
                Err(_) => continue,
            };
            let o: Value = match serde_json::from_str(&text) {
                Ok(x) => x,
                Err(_) => continue,
            };
            let mut wins = Vec::new();
            if let Some(groups) = o["response"]["groups"].as_array() {
                for g in groups {
                    let name = g["displayName"].as_str().unwrap_or("");
                    let grp = if name.to_lowercase().contains("gemini") {
                        "Gemini"
                    } else if name.to_lowercase().contains("claude") {
                        "Claude/GPT"
                    } else {
                        name
                    };
                    if let Some(buckets) = g["buckets"].as_array() {
                        for b in buckets {
                            let frac = b["remainingFraction"]
                                .as_f64()
                                .or_else(|| b["remaining"]["remainingFraction"].as_f64());
                            let frac = match frac {
                                Some(x) => x,
                                None => continue,
                            };
                            let win = match b["window"].as_str().unwrap_or("") {
                                "5h" => "5 годин",
                                "weekly" => "Тиждень",
                                _ => b["displayName"].as_str().unwrap_or(""),
                            };
                            let used = ((1.0 - frac) * 1000.0).round() / 10.0;
                            wins.push(json!({
                                "id": b["bucketId"].as_str().unwrap_or(&format!("{}-{}", grp, win)).to_string(),
                                "label": format!("{} · {}", grp, win),
                                "usedPercent": used,
                                "resetsAt": parse_ts(&b["resetTime"]).max(0),
                            }));
                        }
                    }
                }
            }
            if !wins.is_empty() {
                return Some(Value::Array(wins));
            }
        }
    }
    None
}

fn antigravity_tokens() -> Vec<String> {
    let mut out = HashSet::new();
    if let Ok(entries) = fs::read_dir("/proc") {
        for e in entries.flatten() {
            let name = e.file_name();
            let pid = match name.to_str() {
                Some(s) if s.chars().all(|c| c.is_ascii_digit()) => s,
                _ => continue,
            };
            let cmd = match fs::read(format!("/proc/{}/cmdline", pid)) {
                Ok(b) => String::from_utf8_lossy(&b).replace('\0', " "),
                Err(_) => continue,
            };
            if !cmd.contains("language_server") || !cmd.contains("csrf_token") {
                continue;
            }
            if let Some(i) = cmd.find("--csrf_token") {
                let rest = &cmd[i + "--csrf_token".len()..];
                let tok: String = rest.chars().skip_while(|c| *c == ' ' || *c == '=').take(36).collect();
                if tok.len() == 36 {
                    out.insert(tok);
                }
            }
        }
    }
    out.into_iter().collect()
}

/// Localhost TCP ports in LISTEN state, from /proc/net/tcp{,6}. Avoids shelling out to `ss`.
fn listen_ports() -> Vec<u16> {
    let mut ports = HashSet::new();
    for file in ["/proc/net/tcp", "/proc/net/tcp6"] {
        if let Ok(text) = fs::read_to_string(file) {
            for line in text.lines().skip(1) {
                let cols: Vec<&str> = line.split_whitespace().collect();
                if cols.len() < 4 || cols[3] != "0A" {
                    continue; // 0A = LISTEN
                }
                if let Some((_addr, port)) = cols[1].split_once(':') {
                    if let Ok(p) = u16::from_str_radix(port, 16) {
                        ports.insert(p);
                    }
                }
            }
        }
    }
    ports.into_iter().collect()
}

// ───────────────────────────── summary ─────────────────────────────

fn build_summary(cfg: &Config, cache: &mut Cache) -> Value {
    let mut agents = serde_json::Map::new();
    for (name, agg) in [
        ("claude", claude_agg(cache)),
        ("codex", codex_agg(cache)),
        ("gemini", gemini_agg(cache)),
    ] {
        if !agg.is_empty() {
            agents.insert(name.to_string(), agg.to_json());
        }
    }
    let mut s = json!({ "v": 1, "host": cfg.name, "at": now_ms(), "agents": agents });
    if let Some(ag) = antigravity_windows() {
        s["antigravity"] = ag;
    }
    s
}

// ───────────────────────────── QR (byte mode, ECC M) ─────────────────────────────

fn show_pairing(cfg: &Config) {
    println!("\nВідкрийте Usage traker → Налаштування → «Під'єднати комп'ютер» і відскануйте код:\n");
    // The QR holds a link, so any camera app (e.g. on phones without Google Play services) can open it.
    let link = format!("usagetraker://pair?code={}", cfg.code);
    match qrcode::QrCode::new(link.as_bytes()) {
        Ok(code) => print!("{}", qr_to_terminal(&code)),
        Err(_) => println!("(не вдалося намалювати QR; скористайтесь кодом нижче)"),
    }
    println!("\nАбо вставте код вручну:\n{}\n", cfg.code);
    println!("Код — це ключ до ваших даних. Не публікуйте його.\n");
}

fn qr_to_terminal(code: &qrcode::QrCode) -> String {
    let w = code.width() as i32;
    let colors = code.to_colors();
    let dark = |x: i32, y: i32| -> bool {
        if x < 0 || y < 0 || x >= w || y >= w {
            return false;
        }
        colors[(y * w + x) as usize] == qrcode::Color::Dark
    };
    let q = 2;
    let mut s = String::new();
    let mut y = -q;
    while y < w + q {
        s.push_str("\x1b[30;107m");
        let mut x = -q;
        while x < w + q {
            let top = dark(x, y);
            let bot = dark(x, y + 1);
            s.push(if top && bot { '\u{2588}' } else if top { '\u{2580}' } else if bot { '\u{2584}' } else { ' ' });
            x += 1;
        }
        s.push_str("\x1b[0m\n");
        y += 2;
    }
    s
}

// ───────────────────────────── install (systemd user service) ─────────────────────────────

fn install() {
    let exe = std::env::current_exe().expect("current exe");
    if cfg!(target_os = "linux") {
        // Copy the binary to a stable spot so the service doesn't depend on the build directory.
        let bin_dir = config_dir().join("bin");
        let _ = fs::create_dir_all(&bin_dir);
        let target = bin_dir.join("usagetraker-sync");
        if exe != target {
            let _ = fs::copy(&exe, &target);
        }
        let unit_dir = home().join(".config/systemd/user");
        let _ = fs::create_dir_all(&unit_dir);
        let unit = format!(
            "[Unit]\nDescription=Usage traker token sync\nAfter=network-online.target\n\n\
             [Service]\nExecStart={}\nRestart=on-failure\nRestartSec=60\n\n\
             [Install]\nWantedBy=default.target\n",
            target.display()
        );
        let _ = fs::write(unit_dir.join("usagetraker-sync.service"), unit);
        let sc = |args: &[&str]| {
            let _ = std::process::Command::new("systemctl").arg("--user").args(args).status();
        };
        sc(&["daemon-reload"]);
        sc(&["enable", "usagetraker-sync.service"]);
        sc(&["restart", "usagetraker-sync.service"]); // switches over from any previous version
        println!("Встановлено й запущено як systemd-сервіс: usagetraker-sync.service");
    } else if cfg!(target_os = "windows") {
        let bin_dir = config_dir().join("bin");
        let _ = fs::create_dir_all(&bin_dir);
        let target = bin_dir.join("usagetraker-sync.exe");
        if exe != target {
            let _ = fs::copy(&exe, &target);
        }
        if let Ok(appdata) = std::env::var("APPDATA") {
            let startup = PathBuf::from(appdata).join("Microsoft/Windows/Start Menu/Programs/Startup");
            let _ = fs::create_dir_all(&startup);
            // .vbs launcher so it runs at login with no console window.
            let vbs = format!(
                "CreateObject(\"WScript.Shell\").Run \"\"\"{}\"\"\", 0, False\r\n",
                target.display()
            );
            let launcher = startup.join("usagetraker-sync.vbs");
            let _ = fs::write(&launcher, vbs);
            let _ = std::process::Command::new("wscript").arg(&launcher).spawn();
            println!("Додано в автозапуск Windows і запущено у фоні.");
        } else {
            println!("Не вдалося знайти APPDATA; запустіть usagetraker-sync.exe вручну.");
        }
    } else {
        println!("Автозапуск для цієї ОС поки не підтримується; запускайте бінарник вручну.");
    }
}

// ───────────────────────────── main ─────────────────────────────

fn main() {
    let args: HashSet<String> = std::env::args().skip(1).collect();
    if args.contains("--reset") {
        let _ = fs::remove_file(config_dir().join("config.json"));
        println!("Сполучення скинуто.");
        return;
    }
    let fresh = !config_dir().join("config.json").exists();
    let cfg = load_config();
    // First run: show the QR. On Windows the TTY check is unavailable, so --install counts too.
    if args.contains("--pair") || (fresh && (atty_stdout() || args.contains("--install"))) {
        show_pairing(&cfg);
    }
    if args.contains("--pair") {
        return;
    }
    if args.contains("--install") {
        install();
        return;
    }

    let mut cache: Cache = HashMap::new();
    let mut last_json = String::new();
    let mut last_sent = 0i64;
    let mut tick = || {
        let summary = build_summary(&cfg, &mut cache);
        let json = summary.to_string();
        if json == last_json && now_ms() - last_sent < HEARTBEAT_MS {
            return;
        }
        match publish(&cfg, &summary) {
            Ok(()) => {
                last_json = json;
                last_sent = now_ms();
                let counts: Vec<String> = summary["agents"]
                    .as_object()
                    .map(|m| m.iter().map(|(k, a)| format!("{}: {} дн", k, a["days"].as_object().map(|d| d.len()).unwrap_or(0))).collect())
                    .unwrap_or_default();
                println!("{} надіслано ({})", stamp(), if counts.is_empty() { "даних поки немає".into() } else { counts.join(", ") });
            }
            Err(e) => eprintln!("{} {}", stamp(), e),
        }
        trim_memory();
    };

    if args.contains("--once") {
        tick();
        return;
    }
    loop {
        tick();
        std::thread::sleep(INTERVAL);
    }
}

fn atty_stdout() -> bool {
    // Minimal TTY check without extra crates.
    #[cfg(unix)]
    unsafe {
        extern "C" {
            fn isatty(fd: i32) -> i32;
        }
        isatty(1) == 1
    }
    #[cfg(not(unix))]
    {
        false
    }
}

fn stamp() -> String {
    Local::now().format("%H:%M:%S").to_string()
}

/// Return free heap pages to the OS after the big per-cycle scan (glibc keeps them otherwise).
fn trim_memory() {
    #[cfg(all(target_os = "linux", target_env = "gnu"))]
    unsafe {
        extern "C" {
            fn malloc_trim(pad: usize) -> i32;
        }
        malloc_trim(0);
    }
}
