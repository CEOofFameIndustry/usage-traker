#!/usr/bin/env node
// Usage Traker — PC companion.
//
// Reads token counts from the local logs of Claude Code, Codex and Gemini CLI, encrypts a small
// summary (numbers only: no prompts, code or file names) with AES-256-GCM, and posts it to a random
// ntfy.sh topic. The phone pairs once by scanning a QR code that carries the topic and the key, so
// the relay only ever sees ciphertext.
//
//   node usagetraker-sync.mjs            pair (first run) and keep syncing every few minutes
//   node usagetraker-sync.mjs --pair     show the pairing QR code again
//   node usagetraker-sync.mjs --once     send one update and exit
//   node usagetraker-sync.mjs --install  start automatically at login (Linux, macOS, Windows)
//   node usagetraker-sync.mjs --reset    forget the pairing (the phone must scan a new code)
//
// Requires Node.js 18+. No dependencies.

import { createCipheriv, randomBytes } from "node:crypto";
import { chmodSync, createReadStream, existsSync, mkdirSync, readdirSync, readFileSync, renameSync, statSync, writeFileSync, copyFileSync, rmSync } from "node:fs";
import { homedir, hostname, platform } from "node:os";
import { join, dirname } from "node:path";
import { gzipSync } from "node:zlib";
import { execFileSync } from "node:child_process";
import https from "node:https";
import { fileURLToPath } from "node:url";

const RELAY = "https://ntfy.sh";
const INTERVAL_MS = 5 * 60_000;
const HEARTBEAT_MS = 60 * 60_000; // re-send unchanged data hourly so the relay (12 h cache) always has it
const DAYS = 30;
const HOME = homedir();
const CONFIG_DIR = process.env.XDG_CONFIG_HOME ? join(process.env.XDG_CONFIG_HOME, "usagetraker-sync")
  : platform() === "win32" ? join(process.env.APPDATA || HOME, "usagetraker-sync")
  : join(HOME, ".config", "usagetraker-sync");
const CONFIG = join(CONFIG_DIR, "config.json");
// Scan progress (file offsets, per-file aggregates, dedup state) so the heavy read happens once, not
// every launch. Lets the worker read only new bytes each cycle.
const CACHE = join(CONFIG_DIR, "scan-cache.json");

/** Serialize the per-file scan state (Sets become {__set:[...]}). Old files are dropped to stay small. */
function saveCache() {
  const obj = {};
  for (const [k, v] of files) {
    try { if (statSync(k).mtimeMs < windowStart() - 2 * 86_400_000) continue; } catch { continue; }
    obj[k] = v;
  }
  try {
    ensureDir();
    const tmp = CACHE + ".tmp";
    writeFileSync(tmp, JSON.stringify(obj, (_k, val) => (val instanceof Set ? { __set: [...val] } : val)), { mode: 0o600 });
    renameSync(tmp, CACHE);
  } catch { /* cache is best-effort */ }
}

function loadCache() {
  if (!existsSync(CACHE)) return;
  try {
    const obj = JSON.parse(readFileSync(CACHE, "utf8"), (_k, val) => (val && val.__set ? new Set(val.__set) : val));
    for (const [k, v] of Object.entries(obj)) files.set(k, v);
  } catch { /* corrupt: a full re-scan rebuilds it */ }
}

// ───────────────────────────── pairing config ─────────────────────────────

/** The config folder holds the pairing key and local project paths: owner-only, also when it already existed. */
function ensureDir() {
  mkdirSync(CONFIG_DIR, { recursive: true, mode: 0o700 });
  if (platform() !== "win32") {
    try {
      chmodSync(CONFIG_DIR, 0o700);
      for (const f of [CONFIG, CACHE]) if (existsSync(f)) chmodSync(f, 0o600);
    } catch { /* not ours to change */ }
  }
}

function loadConfig() {
  ensureDir();
  if (existsSync(CONFIG)) return JSON.parse(readFileSync(CONFIG, "utf8"));
  // 32 symbols, so a random byte maps without modulo bias: 20 × 5 = 100 bits of topic entropy.
  const alphabet = "abcdefghijklmnopqrstuvwxyz234567";
  const topic = "ut_" + [...randomBytes(20)].map((b) => alphabet[b & 31]).join("");
  const cfg = { topic, key: randomBytes(32).toString("base64url"), name: hostname() };
  writeFileSync(CONFIG, JSON.stringify(cfg, null, 2), { mode: 0o600 });
  return cfg;
}

const pairingCode = (cfg) => `ut1:${cfg.topic}:${cfg.key}`;

// ───────────────────────────── log readers ─────────────────────────────
// Each reader yields events: { t: epoch ms, model, in, out, cr (cache read), cw (cache write) }.
// "in" is fresh input only, so in + out + cr + cw is everything the model processed.
//
// Session logs get big (Codex files of several hundred MB are normal), so files are streamed line by
// line, only matching lines are parsed, and each file is resumed from where the last pass stopped.

const files = new Map(); // path -> { offset, state, events, mtime }

function walk(dir, pred, out = [], depth = 0) {
  if (depth > 6 || !existsSync(dir)) return out;
  let entries;
  try { entries = readdirSync(dir, { withFileTypes: true }); } catch { return out; }
  for (const e of entries) {
    const p = join(dir, e.name);
    if (e.isDirectory()) walk(p, pred, out, depth + 1);
    else if (pred(e.name)) out.push(p);
  }
  return out;
}

const windowStart = () => Date.now() - DAYS * 86_400_000;

function recentFiles(dirs, pred) {
  const since = windowStart() - 86_400_000;
  return dirs.flatMap((d) => walk(d, pred)).filter((p) => {
    try { return statSync(p).mtimeMs >= since; } catch { return false; }
  });
}

/**
 * Reads the lines appended to [path] since the last call and feeds them to [onLine].
 * [wanted](head) looks at a line's first bytes and says whether it's worth keeping; lines it rejects
 * are skipped without ever being held in memory whole (some are tens of MB of tool output).
 */
const dayKey = (t) => {
  const d = new Date(t);
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, "0")}-${String(d.getDate()).padStart(2, "0")}`;
};

const emptyAgg = () => ({ days: {}, models: {} });

// Fold one event into an aggregate (day -> [in,out,cr,cw], model -> [in,out,cr,cw]). Within the window only.
function fold(agg, ev) {
  if (!(ev.t >= windowStart())) return;
  const add = (bucket, key) => {
    const v = (bucket[key] ||= [0, 0, 0, 0]);
    v[0] += ev.in; v[1] += ev.out; v[2] += ev.cr; v[3] += ev.cw;
  };
  add(agg.days, dayKey(ev.t));
  add(agg.models, ev.model);
}

function mergeAgg(dst, src) {
  for (const kind of ["days", "models"]) {
    for (const [k, v] of Object.entries(src[kind])) {
      const d = (dst[kind][k] ||= [0, 0, 0, 0]);
      for (let i = 0; i < 4; i++) d[i] += v[i];
    }
  }
  return dst;
}

// Drop day buckets older than the window, so a long-lived file doesn't grow its aggregate forever.
function pruneDays(agg) {
  const cut = dayKey(windowStart());
  for (const k of Object.keys(agg.days)) if (k < cut) delete agg.days[k];
}

/**
 * Reads the lines appended to [path] since the last call, folding each wanted line's event into a
 * compact per-file aggregate. Raw events are never retained — that keeps memory flat even for the
 * multi-hundred-MB Codex session logs.
 */
async function follow(path, { init, wanted, onLine }) {
  let size;
  try { size = statSync(path).size; } catch { return emptyAgg(); }
  let f = files.get(path);
  if (!f || size < f.offset) files.set(path, (f = { offset: 0, state: init(), agg: emptyAgg() }));
  if (size > f.offset) {
    const HEAD = 256;
    // parts: pieces of the current line; lineLen: its byte length so far (counted even when skipping).
    let parts = [], lineLen = 0, skipping = false, decided = false;
    const stream = createReadStream(path, { start: f.offset, end: size - 1, highWaterMark: 1 << 20 });
    for await (const chunk of stream) {
      let pos = 0;
      while (pos < chunk.length) {
        const nl = chunk.indexOf(10, pos);
        const end = nl === -1 ? chunk.length : nl;
        lineLen += end - pos;
        if (!skipping) {
          parts.push(chunk.subarray(pos, end));
          if (!decided && lineLen >= HEAD) {
            decided = true;
            if (!wanted(Buffer.concat(parts).subarray(0, HEAD))) { skipping = true; parts = []; }
          }
        }
        if (nl === -1) break; // line continues in the next chunk
        if (!skipping) {
          const line = Buffer.concat(parts);
          if (decided || wanted(line)) {
            const ev = onLine(line, f.state);
            if (ev) fold(f.agg, ev);
          }
        }
        f.offset += lineLen + 1;
        parts = []; lineLen = 0; skipping = false; decided = false;
        pos = nl + 1;
      }
    }
    // A trailing line without "\n" is still being written; leave it for the next pass.
  }
  pruneDays(f.agg);
  return f.agg;
}

function parseLine(buf) {
  try { return JSON.parse(buf.toString("utf8")); } catch { return null; }
}

const claudeReader = {
  // The same message is written several times while streaming; dedup by id within the file.
  init: () => ({ seen: new Set() }),
  // User lines (often huge tool output) say so in their first bytes; usage lives on assistant lines.
  wanted: (head) => !head.includes('"role":"user"'),
  onLine(line, st) {
    if (line.indexOf('"output_tokens"') === -1) return null;
    const o = parseLine(line);
    const u = o?.message?.usage;
    if (o?.type !== "assistant" || !u) return null;
    const id = o.message.id ? `${o.message.id}:${o.requestId ?? ""}` : null;
    if (id) { if (st.seen.has(id)) return null; st.seen.add(id); }
    return {
      t: Date.parse(o.timestamp),
      model: o.message.model || "claude",
      in: u.input_tokens || 0,
      out: u.output_tokens || 0,
      cr: u.cache_read_input_tokens || 0,
      cw: u.cache_creation_input_tokens || 0,
    };
  },
};

async function claudeEvents() {
  const dirs = [join(HOME, ".claude", "projects"), join(HOME, ".config", "claude", "projects")];
  if (process.env.CLAUDE_CONFIG_DIR) dirs.push(join(process.env.CLAUDE_CONFIG_DIR, "projects"));
  const agg = emptyAgg();
  for (const f of recentFiles(dirs, (n) => n.endsWith(".jsonl"))) mergeAgg(agg, await follow(f, claudeReader));
  return agg;
}

// token_count carries running totals for the session; sum the increases so repeats don't double count.
const codexReader = {
  init: () => ({ model: "codex", prev: {} }),
  // Both record types announce themselves in the first bytes: {"timestamp":..,"type":"turn_context"...
  wanted: (head) => head.includes('"turn_context"') || head.includes('"token_count"'),
  onLine(line, st) {
    const o = parseLine(line);
    if (o?.type === "turn_context" && o.payload?.model) { st.model = o.payload.model; return null; }
    const tot = o?.payload?.type === "token_count" ? o.payload.info?.total_token_usage : null;
    if (!tot) return null;
    const d = (k) => Math.max(0, (tot[k] || 0) - (st.prev[k] || 0));
    const cached = d("cached_input_tokens");
    const ev = {
      t: Date.parse(o.timestamp), model: st.model,
      in: Math.max(0, d("input_tokens") - cached), // OpenAI counts cached input inside input_tokens
      out: d("output_tokens"),
      cr: cached,
      cw: d("cache_write_input_tokens"),
    };
    st.prev = tot;
    return ev.in + ev.out + ev.cr + ev.cw > 0 ? ev : null;
  },
};

async function codexEvents() {
  const home = process.env.CODEX_HOME || join(HOME, ".codex");
  const agg = emptyAgg();
  for (const f of recentFiles([join(home, "sessions")], (n) => n.endsWith(".jsonl"))) mergeAgg(agg, await follow(f, codexReader));
  return agg;
}

// Gemini CLI keeps each chat as one (small) JSON document, rewritten in place: re-read when it changes.
async function geminiEvents() {
  const agg = emptyAgg();
  for (const path of recentFiles([join(HOME, ".gemini", "tmp")], (n) => n.endsWith(".json"))) {
    const mtime = statSync(path).mtimeMs;
    let f = files.get(path);
    if (!f || f.mtime !== mtime) {
      const fileAgg = emptyAgg();
      try { for (const ev of parseGemini(readFileSync(path, "utf8"))) fold(fileAgg, ev); } catch { /* mid-write */ }
      files.set(path, (f = { mtime, agg: fileAgg }));
    }
    mergeAgg(agg, f.agg);
  }
  return agg;
}

function parseGemini(text) {
  const o = JSON.parse(text);
  const out = [];
  for (const m of Array.isArray(o?.messages) ? o.messages : []) {
    const k = m?.tokens;
    if (!k || m.type !== "gemini") continue;
    const cachedTok = k.cached || 0;
    out.push({
      t: Date.parse(m.timestamp), model: m.model || "gemini",
      in: Math.max(0, (k.input || 0) - cachedTok), // prompt count includes cached content
      out: (k.output || 0) + (k.thoughts || 0),
      cr: cachedTok, cw: 0,
    });
  }
  return out;
}

// ───────────────────────────── Antigravity (desktop app) ─────────────────────────────
// The Antigravity IDE runs a local language server that already holds the user's session and talks to
// Google itself. We read quota by asking that local service — no tokens, no keyring touched. The
// service wants the per-launch CSRF token the app puts on the language_server command line (readable
// only for the user's own processes), and listens on a random localhost HTTPS port.

let agCache = null; // { port, token } that last worked

function processCmdlines() {
  if (platform() === "linux") {
    const out = [];
    for (const pid of readdirSync("/proc")) {
      if (!/^\d+$/.test(pid)) continue;
      try { out.push(readFileSync(`/proc/${pid}/cmdline`).toString("utf8").replace(/\0/g, " ")); } catch { /* gone */ }
    }
    return out;
  }
  try {
    if (platform() === "win32") return execFileSync("wmic", ["process", "get", "CommandLine"], { encoding: "utf8" }).split("\n");
    return execFileSync("ps", ["-axww", "-o", "command="], { encoding: "utf8" }).split("\n");
  } catch { return []; }
}

function antigravityTokens() {
  const tokens = new Set();
  for (const cmd of processCmdlines()) {
    if (!cmd.includes("language_server") || !cmd.includes("csrf_token")) continue;
    const m = cmd.match(/--csrf_token[ =]([0-9a-fA-F-]{36})/);
    if (m) tokens.add(m[1]);
  }
  return [...tokens];
}

/**
 * Loopback ports to try. The CSRF token is sent to each one, so when the OS can say which process owns
 * a port (ss -p / lsof), only the language server's own ports are used — another local program
 * listening on some port never receives the token.
 */
function localPorts() {
  const owned = new Set();
  for (const [cmd, args] of [["ss", ["-tlnpH"]], ["lsof", ["-nP", "-iTCP", "-sTCP:LISTEN"]]]) {
    try {
      for (const line of execFileSync(cmd, args, { encoding: "utf8", stdio: ["ignore", "pipe", "ignore"] }).split("\n")) {
        if (!/language_server/i.test(line)) continue;
        for (const m of line.matchAll(/(?:127\.0\.0\.1|\[?::1\]?|localhost):(\d+)/g)) owned.add(+m[1]);
      }
    } catch { /* tool missing */ }
    if (owned.size) return [...owned];
  }
  const ports = new Set();
  const add = (t) => { for (const m of t.matchAll(/(?:127\.0\.0\.1|\[?::1\]?):(\d+)/g)) ports.add(+m[1]); };
  for (const [cmd, args] of [["ss", ["-tlnH"]], ["netstat", ["-an"]], ["lsof", ["-nP", "-iTCP", "-sTCP:LISTEN"]]]) {
    try { add(execFileSync(cmd, args, { encoding: "utf8" })); if (ports.size) break; } catch { /* try next */ }
  }
  return [...ports];
}

function rpc(port, token) {
  return new Promise((resolve, reject) => {
    const req = https.request(
      { host: "127.0.0.1", port, path: "/exa.language_server_pb.LanguageServerService/RetrieveUserQuotaSummary",
        method: "POST", rejectUnauthorized: false, timeout: 4000,
        headers: { "Content-Type": "application/json", "x-codeium-csrf-token": token, "Connect-Protocol-Version": "1" } },
      (res) => { let d = ""; res.on("data", (c) => (d += c)); res.on("end", () => resolve({ status: res.statusCode, body: d })); },
    );
    req.on("timeout", () => req.destroy(new Error("timeout")));
    req.on("error", reject);
    req.end("{}");
  });
}

/** Antigravity quota as limit windows [{ id, label, usedPercent, resetsAt }], or null if the app is closed. */
async function antigravityWindows() {
  const tokens = antigravityTokens();
  if (!tokens.length) { agCache = null; return null; }
  const tries = [];
  if (agCache) tries.push(agCache);
  const ports = localPorts();
  for (const token of tokens) for (const port of ports) tries.push({ port, token });

  for (const { port, token } of tries) {
    let res;
    try { res = await rpc(port, token); } catch { continue; }
    if (res.status !== 200) continue;
    agCache = { port, token };
    const o = JSON.parse(res.body);
    const wins = [];
    for (const g of o.response?.groups ?? []) {
      const grp = /gemini/i.test(g.displayName) ? "Gemini" : /claude/i.test(g.displayName) ? "Claude/GPT" : g.displayName;
      for (const b of g.buckets ?? []) {
        const frac = b.remainingFraction ?? b.remaining?.remainingFraction;
        if (frac == null) continue;
        const win = b.window === "5h" ? "5h" : b.window === "weekly" ? "week" : null;
        wins.push({
          id: b.bucketId || `${grp}-${b.window}`,
          // The phone builds the label in its own language from group + win; label is the fallback.
          label: `${grp} · ${win ?? b.displayName}`,
          group: grp,
          ...(win ? { win } : {}),
          usedPercent: Math.round((1 - frac) * 1000) / 10,
          resetsAt: Date.parse(b.resetTime) || null,
        });
      }
    }
    return wins.length ? wins : null;
  }
  agCache = null;
  return null;
}

async function buildSummary(name) {
  const agents = {};
  for (const [agent, read] of [["claude", claudeEvents], ["codex", codexEvents], ["gemini", geminiEvents]]) {
    try {
      const agg = await read();
      if (Object.keys(agg.days).length) agents[agent] = agg;
    } catch (e) {
      console.warn(`[${agent}] ${e.message}`);
    }
  }
  let antigravity = null;
  try { antigravity = await antigravityWindows(); } catch (e) { console.warn(`[antigravity] ${e.message}`); }
  return { v: 1, host: name, agents, ...(antigravity ? { antigravity } : {}) };
}

// ───────────────────────────── encrypt + send ─────────────────────────────

/** base64(nonce 12 | ciphertext | tag 16) of gzip(JSON). */
function seal(obj, keyB64) {
  const key = Buffer.from(keyB64, "base64url");
  const nonce = randomBytes(12);
  const c = createCipheriv("aes-256-gcm", key, nonce);
  const body = Buffer.concat([c.update(gzipSync(JSON.stringify(obj))), c.final(), c.getAuthTag()]);
  return Buffer.concat([nonce, body]).toString("base64");
}

async function publish(cfg, summary) {
  const res = await fetch(`${RELAY}/${cfg.topic}`, {
    method: "POST",
    headers: { "X-Title": "ut", "X-Priority": "1" },
    body: seal({ ...summary, at: Date.now() }, cfg.key),
  });
  if (!res.ok) throw new Error(`relay answered ${res.status}: ${(await res.text()).slice(0, 200)}`);
}

// ───────────────────────────── QR code (byte mode, ECC level M, versions 1–10) ─────────────────────────────
// Compact port of the standard algorithm (after Project Nayuki's qrcodegen, MIT).

const ECC_PER_BLOCK_M = [-1, 10, 16, 26, 18, 24, 16, 18, 22, 22, 26];
const BLOCKS_M = [-1, 1, 1, 1, 2, 2, 4, 4, 4, 5, 5];

function rawModules(v) {
  let r = (16 * v + 128) * v + 64;
  if (v >= 2) {
    const n = Math.floor(v / 7) + 2;
    r -= (25 * n - 10) * n - 55;
    if (v >= 7) r -= 36;
  }
  return r;
}
const dataCodewords = (v) => Math.floor(rawModules(v) / 8) - ECC_PER_BLOCK_M[v] * BLOCKS_M[v];

function gfMul(x, y) {
  let z = 0;
  for (let i = 7; i >= 0; i--) {
    z = (z << 1) ^ ((z >>> 7) * 0x11d);
    z ^= ((y >>> i) & 1) * x;
  }
  return z & 0xff;
}
function rsDivisor(deg) {
  const r = new Array(deg).fill(0);
  r[deg - 1] = 1;
  let root = 1;
  for (let i = 0; i < deg; i++) {
    for (let j = 0; j < deg; j++) {
      r[j] = gfMul(r[j], root);
      if (j + 1 < deg) r[j] ^= r[j + 1];
    }
    root = gfMul(root, 2);
  }
  return r;
}
function rsRemainder(data, div) {
  const r = new Array(div.length).fill(0);
  for (const b of data) {
    const f = b ^ r.shift();
    r.push(0);
    div.forEach((d, i) => (r[i] ^= gfMul(d, f)));
  }
  return r;
}

function qrEncode(text) {
  const bytes = [...Buffer.from(text, "utf8")];
  let ver = 1;
  while (ver <= 10 && 4 + (ver >= 10 ? 16 : 8) + bytes.length * 8 > dataCodewords(ver) * 8) ver++;
  if (ver > 10) throw new Error("QR payload too long");
  const cap = dataCodewords(ver) * 8;

  const bits = [];
  const put = (val, len) => { for (let i = len - 1; i >= 0; i--) bits.push((val >>> i) & 1); };
  put(4, 4); // byte mode
  put(bytes.length, ver >= 10 ? 16 : 8); // character count: 8 bits up to v9, 16 from v10
  bytes.forEach((b) => put(b, 8));
  put(0, Math.min(4, cap - bits.length));
  put(0, (8 - (bits.length % 8)) % 8);
  for (let pad = 0xec; bits.length < cap; pad ^= 0xec ^ 0x11) put(pad, 8);
  const data = [];
  for (let i = 0; i < bits.length; i += 8) data.push(parseInt(bits.slice(i, i + 8).join(""), 2));

  // Split into blocks, add Reed–Solomon ECC, interleave.
  const nBlocks = BLOCKS_M[ver], eccLen = ECC_PER_BLOCK_M[ver];
  const raw = Math.floor(rawModules(ver) / 8);
  const nShort = nBlocks - (raw % nBlocks), shortLen = Math.floor(raw / nBlocks);
  const div = rsDivisor(eccLen);
  const blocks = [];
  for (let i = 0, k = 0; i < nBlocks; i++) {
    const dat = data.slice(k, k + shortLen - eccLen + (i < nShort ? 0 : 1));
    k += dat.length;
    const ecc = rsRemainder(dat, div);
    if (i < nShort) dat.push(0);
    blocks.push(dat.concat(ecc));
  }
  const codewords = [];
  for (let i = 0; i < blocks[0].length; i++)
    blocks.forEach((b, j) => { if (i !== shortLen - eccLen || j >= nShort) codewords.push(b[i]); });

  const size = ver * 4 + 17;
  const mod = Array.from({ length: size }, () => new Array(size).fill(false));
  const fn = Array.from({ length: size }, () => new Array(size).fill(false));
  const set = (x, y, dark) => { mod[y][x] = dark; fn[y][x] = true; };

  for (let i = 0; i < size; i++) { set(6, i, i % 2 === 0); set(i, 6, i % 2 === 0); }
  for (const [cx, cy] of [[3, 3], [size - 4, 3], [3, size - 4]])
    for (let dy = -4; dy <= 4; dy++) for (let dx = -4; dx <= 4; dx++) {
      const x = cx + dx, y = cy + dy, d = Math.max(Math.abs(dx), Math.abs(dy));
      if (x >= 0 && x < size && y >= 0 && y < size) set(x, y, d !== 2 && d !== 4);
    }
  if (ver > 1) {
    const n = Math.floor(ver / 7) + 2;
    const step = Math.ceil((ver * 4 + 4) / (n * 2 - 2)) * 2;
    const pos = [6];
    for (let p = size - 7; pos.length < n; p -= step) pos.splice(1, 0, p);
    pos.forEach((a, i) => pos.forEach((b, j) => {
      if ((i === 0 && j === 0) || (i === 0 && j === n - 1) || (i === n - 1 && j === 0)) return;
      for (let dy = -2; dy <= 2; dy++) for (let dx = -2; dx <= 2; dx++)
        set(a + dx, b + dy, Math.max(Math.abs(dx), Math.abs(dy)) !== 1);
    }));
  }
  const drawFormat = (mask) => {
    const d = (0 << 3) | mask; // ECC level M = 0b00
    let r = d;
    for (let i = 0; i < 10; i++) r = (r << 1) ^ ((r >>> 9) * 0x537);
    const b = ((d << 10) | r) ^ 0x5412;
    const bit = (i) => ((b >>> i) & 1) !== 0;
    for (let i = 0; i <= 5; i++) set(8, i, bit(i));
    set(8, 7, bit(6)); set(8, 8, bit(7)); set(7, 8, bit(8));
    for (let i = 9; i < 15; i++) set(14 - i, 8, bit(i));
    for (let i = 0; i < 8; i++) set(size - 1 - i, 8, bit(i));
    for (let i = 8; i < 15; i++) set(8, size - 15 + i, bit(i));
    set(8, size - 8, true);
  };
  drawFormat(0); // reserve the area; redrawn with the chosen mask below
  if (ver >= 7) {
    let r = ver;
    for (let i = 0; i < 12; i++) r = (r << 1) ^ ((r >>> 11) * 0x1f25);
    const b = (ver << 12) | r;
    for (let i = 0; i < 18; i++) {
      const dark = ((b >>> i) & 1) !== 0, a = size - 11 + (i % 3), c = Math.floor(i / 3);
      set(a, c, dark); set(c, a, dark);
    }
  }
  let i = 0;
  for (let right = size - 1; right >= 1; right -= 2) {
    if (right === 6) right = 5;
    for (let vert = 0; vert < size; vert++) for (let j = 0; j < 2; j++) {
      const x = right - j, up = ((right + 1) & 2) === 0, y = up ? size - 1 - vert : vert;
      if (!fn[y][x] && i < codewords.length * 8) { mod[y][x] = ((codewords[i >>> 3] >>> (7 - (i & 7))) & 1) !== 0; i++; }
    }
  }
  const masks = [
    (x, y) => (x + y) % 2 === 0, (x, y) => y % 2 === 0, (x) => x % 3 === 0, (x, y) => (x + y) % 3 === 0,
    (x, y) => (Math.floor(x / 3) + Math.floor(y / 2)) % 2 === 0, (x, y) => ((x * y) % 2) + ((x * y) % 3) === 0,
    (x, y) => (((x * y) % 2) + ((x * y) % 3)) % 2 === 0, (x, y) => (((x + y) % 2) + ((x * y) % 3)) % 2 === 0,
  ];
  const apply = (m) => { for (let y = 0; y < size; y++) for (let x = 0; x < size; x++) if (!fn[y][x] && masks[m](x, y)) mod[y][x] = !mod[y][x]; };
  // Pick the mask with the fewest long same-colour runs and the most even dark/light balance.
  const penalty = () => {
    let p = 0, dark = 0;
    for (let a = 0; a < size; a++) {
      let rr = 1, rc = 1;
      for (let b = 1; b < size; b++) {
        rr = mod[a][b] === mod[a][b - 1] ? rr + 1 : 1; if (rr === 5) p += 3; else if (rr > 5) p++;
        rc = mod[b][a] === mod[b - 1][a] ? rc + 1 : 1; if (rc === 5) p += 3; else if (rc > 5) p++;
      }
      for (let b = 0; b < size; b++) if (mod[a][b]) dark++;
    }
    return p + Math.floor(Math.abs(dark * 20 - size * size * 10) / (size * size)) * 10;
  };
  let best = 0, bestP = Infinity;
  for (let m = 0; m < 8; m++) {
    apply(m); drawFormat(m);
    const p = penalty();
    if (p < bestP) { bestP = p; best = m; }
    apply(m); // undo (XOR)
  }
  apply(best); drawFormat(best);
  return mod;
}

/** Two rows per text line with half blocks, forced black-on-white so dark terminals still scan. */
function qrToTerminal(mod) {
  const q = 2, n = mod.length;
  const dark = (x, y) => x >= 0 && y >= 0 && x < n && y < n && mod[y][x];
  const lines = [];
  for (let y = -q; y < n + q; y += 2) {
    let s = "\x1b[30;107m";
    for (let x = -q; x < n + q; x++) {
      const top = dark(x, y), bot = dark(x, y + 1);
      s += top && bot ? "█" : top ? "▀" : bot ? "▄" : " ";
    }
    lines.push(s + "\x1b[0m");
  }
  return lines.join("\n");
}

function showPairing(cfg) {
  const code = pairingCode(cfg);
  console.log("\nOpen Usage Traker → Settings → \"Connect a computer\" and scan this code:\n");
  console.log(qrToTerminal(qrEncode(code)));
  console.log(`\nOr paste the code by hand:\n${code}\n`);
  console.log("This code is the key to your token data. Do not share it.\n");
}

// ───────────────────────────── autostart ─────────────────────────────

function install() {
  const dir = join(CONFIG_DIR, "bin");
  mkdirSync(dir, { recursive: true });
  const script = join(dir, "usagetraker-sync.mjs");
  copyFileSync(fileURLToPath(import.meta.url), script);
  const node = process.execPath;
  if (platform() === "linux") {
    const unitDir = join(HOME, ".config", "systemd", "user");
    mkdirSync(unitDir, { recursive: true });
    writeFileSync(join(unitDir, "usagetraker-sync.service"),
      `[Unit]\nDescription=Usage Traker token sync\nAfter=network-online.target\n\n[Service]\nExecStart="${node}" "${script}"\nRestart=on-failure\nRestartSec=60\n\n[Install]\nWantedBy=default.target\n`);
    execFileSync("systemctl", ["--user", "daemon-reload"]);
    execFileSync("systemctl", ["--user", "enable", "--now", "usagetraker-sync.service"]);
    console.log("Installed as a systemd user service: usagetraker-sync.service");
  } else if (platform() === "darwin") {
    const plist = join(HOME, "Library", "LaunchAgents", "com.usagetraker.sync.plist");
    mkdirSync(dirname(plist), { recursive: true });
    writeFileSync(plist, `<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0"><dict>
  <key>Label</key><string>com.usagetraker.sync</string>
  <key>ProgramArguments</key><array><string>${node}</string><string>${script}</string></array>
  <key>RunAtLoad</key><true/><key>KeepAlive</key><true/>
</dict></plist>\n`);
    try { execFileSync("launchctl", ["unload", plist], { stdio: "ignore" }); } catch {}
    execFileSync("launchctl", ["load", plist]);
    console.log("Installed as a LaunchAgent: com.usagetraker.sync");
  } else if (platform() === "win32") {
    const startup = join(process.env.APPDATA, "Microsoft", "Windows", "Start Menu", "Programs", "Startup");
    const vbs = join(startup, "usagetraker-sync.vbs"); // .vbs so no console window stays open
    writeFileSync(vbs, `CreateObject("WScript.Shell").Run """${node}"" ""${script}""", 0, False\r\n`);
    execFileSync("wscript", [vbs]);
    console.log("Added to Windows startup and started in the background.");
  } else {
    console.log("Autostart is not supported on this OS; run the script by hand.");
  }
}

// ───────────────────────────── main ─────────────────────────────

/**
 * Runs buildSummary in a short-lived child process. The first read of large logs spikes memory to
 * ~100 MB, so doing it in a child that then exits keeps the long-running service itself small; the
 * cache file means later cycles read only newly-appended bytes.
 */
function runWorker(name) {
  const out = execFileSync(process.execPath, [fileURLToPath(import.meta.url), "--worker", name], {
    encoding: "utf8", maxBuffer: 32 * 1024 * 1024, stdio: ["ignore", "pipe", "inherit"],
  });
  return JSON.parse(out);
}

async function main() {
  const args = new Set(process.argv.slice(2));
  if (process.argv[2] === "--worker") {
    loadCache();
    const summary = await buildSummary(process.argv[3] || hostname());
    saveCache();
    process.stdout.write(JSON.stringify(summary));
    return;
  }
  if (args.has("--reset")) { rmSync(CONFIG, { force: true }); rmSync(CACHE, { force: true }); console.log("Pairing reset."); return; }
  const fresh = !existsSync(CONFIG);
  const cfg = loadConfig();
  if (args.has("--pair") || (fresh && process.stdout.isTTY)) showPairing(cfg);
  if (args.has("--pair")) return;
  if (args.has("--install")) { install(); return; }

  let lastJson = "", lastSent = 0;
  const tick = async () => {
    const summary = runWorker(cfg.name);
    const json = JSON.stringify(summary);
    if (json === lastJson && Date.now() - lastSent < HEARTBEAT_MS) return;
    await publish(cfg, summary);
    lastJson = json; lastSent = Date.now();
    const counts = Object.entries(summary.agents).map(([k, a]) => `${k}: ${Object.keys(a.days).length} d`).join(", ");
    console.log(`${new Date().toLocaleTimeString()} sent (${counts || "no data yet"})`);
  };
  if (args.has("--once")) { await tick(); return; }
  for (;;) {
    try { await tick(); } catch (e) { console.error(`${new Date().toLocaleTimeString()} ${e.message}`); }
    await new Promise((r) => setTimeout(r, INTERVAL_MS));
  }
}

// Exported for the self-test; running the file directly starts the companion.
export { qrEncode, seal, buildSummary, antigravityWindows };
if (process.argv[1] && fileURLToPath(import.meta.url) === process.argv[1]) main();
