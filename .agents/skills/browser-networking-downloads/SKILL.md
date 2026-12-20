---
name: browser-networking-downloads
description: Browser networking standards (HTTP/3, QUIC, 0-RTT privacy trade-offs, DoH/TRR, parallel streaming limits) and resilient Android OkHttp/streaming download engineering. Load when tuning GeckoView network prefs, DoH, or file/media downloaders.
---

# Browser Networking, HTTP/3, DoH & Downloads

> **Sources**: Mozilla Necko / `neqo` (QUIC/HTTP/3) & TRR (DoH) docs, and `krutikJain/android-agent-skills` (`android-networking-retrofit-okhttp`).

## 1. HTTP/3, QUIC, 0-RTT & Parallel Streaming Tuning
- **Keep HTTP/3 & TLS fast without leaking privacy**: HTTP/3 (`neqo`) reduces head-of-line blocking and video start/rebuffer latency on mobile networks. Disable `0-RTT` (`security.tls.enable_0rtt_data`, `network.http.http3.enable_0rtt`) only for anti-replay/privacy hardening where explicitly desired—and verify handshake latency stays healthy without stalling ABR video segments.
- **Avoid starving media segment concurrency**: Setting `network.http.speculative-parallel-limit` too low (e.g., `2`) can choke modern DASH/HLS players fetching video + audio + subtitle + thumbnail chunks simultaneously. Keep realistic connection budgets that never sacrifice tracker/partitioning isolation (`privacy.partition.network_state.*`).
- **Keep DoH / TRR fail-safe**: Disable ECS (`network.trr.disable-ECS = true`) for privacy, keep clear fallback modes if a TRR provider times out, and ensure DoH errors never silently hang video CDNs indefinitely.

## 2. Resilient OkHttp Clients & Error Mapping
- **Reuse a shared `OkHttpClient`** (shared connection pool and dispatcher) rather than constructing new clients per request. Derive specialized clients (e.g., updater, metadata probe) via `.newBuilder()`.
- **Always set explicit connect/read/call timeouts** and close every `Response` via `.use { ... }`. Never leave sockets or response bodies open on error paths.
- **Rethrow `CancellationException`** inside `suspend` network helpers and map HTTP/IO failures into explicit, typed UI states with clear retryability.
- **Zero eager background stream probing**: Never prefetch/probe media URLs automatically during webpage playback (causes duplicate connections, token expiry, and buffering stalls). Probe streams strictly on-demand when the user taps Download.

## 3. Resumable Downloads & Header Hygiene
- **Validate URL schemes (`http`/`https`) and redirects** before starting downloads; reject `file://`/`content://`/`javascript:` escalations from page scripts.
- **Preserve captured session headers narrowly**: Forward `Referer`/`Origin`/`User-Agent`/cookies only for the target stream download request—never leak Private-tab headers or cookies into Normal-mode caches, logs, or download history.
- **Support Range requests (`206 Partial Content`) cleanly**: Persist partial byte offsets, handle `416`/server ignoring `Range` by restarting cleanly from byte 0, and verify size/checksum before promoting `.part` files to final outputs.

## 4. Anti-Downgrade & Parity Checklist
- [ ] Confirm tracker partitioning, DoH ECS stripping, and HTTPS-Only remain enforced.
- [ ] Confirm video segment downloads are not starved or duplicated by background prefetchers.
- [ ] Confirm every `OkHttp` call closes its `Response` and enforces finite timeouts.
- [ ] Confirm Private-tab download headers/URLs never leak into persistent Normal-mode stores or logs.
- [ ] Confirm resumable downloads handle offline drop, reconnect, and `200` vs `206` responses cleanly.
