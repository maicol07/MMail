# MMail Self-Hosted Push Relay (Rust)

A lightweight, stateless **Rust (Axum + Tokio)** WebSocket push relay that delivers instant change alerts from **Microsoft Graph** (Outlook) and **Google Cloud Pub/Sub** (Gmail) to MMail on Android—similar to Wino Mail's relay architecture, without storing credentials, tokens, or message bodies.

> Exchange ActiveSync (EAS) accounts do **not** need this relay: MMail uses direct EAS `Ping` from the device.

## Highlights

- **Rust 2024 + Axum 0.8 + Tokio**: tiny memory footprint, bounded per-client queues, graceful `SIGTERM`/`SIGINT` shutdown, constant-time token verification (`subtle`).
- **Hardened container**: multi-stage static `musl` build into `gcr.io/distroless/static-debian13:nonroot` with a built-in `--healthcheck` flag (no shell, `curl`, or `wget` needed).
- **Modern `compose.yaml`**: `read_only: true`, `cap_drop: [ALL]`, `no-new-privileges:true`, `init: true`, and localhost-only default binding for use behind a TLS reverse proxy (Caddy, Traefik, Nginx, Cloudflare Tunnel).

## Endpoints

- `GET /health` — Health check (`{ "ok": true, "clients": N }`).
- `GET /ws` — WebSocket endpoint for MMail clients (requires `Authorization: Bearer <RELAY_TOKEN>`).
- `POST /webhooks/graph` — Microsoft Graph webhook target (supports `?validationToken=...` handshake and forwards `subscriptionId` alerts).
- `POST /webhooks/gmail` — Google Cloud Pub/Sub HTTP push target (optionally guarded by `?token=<GMAIL_WEBHOOK_TOKEN>`).

## Quick Start (Docker Compose)

1. Copy `.env.example` to `.env` and set `RELAY_TOKEN` to a strong random value (`openssl rand -hex 32`); the relay does not start without it. Set `GMAIL_WEBHOOK_TOKEN` too if you use Gmail:

```bash
cp .env.example .env
```

2. Put the relay behind an HTTPS reverse proxy (e.g. Caddy or Cloudflare Tunnel) forwarding `https://relay.example.com` to `http://127.0.0.1:8080`.
3. Build and start the container:

```bash
docker compose up -d --build
```

4. In **MMail → Settings → Notifications**:
   - Enable **Realtime push notifications**.
   - Set **Relay server URL (HTTPS)** to `https://relay.example.com`.
   - Set **Relay access token** to your `RELAY_TOKEN`.
   - For Gmail accounts, configure a Google Cloud Pub/Sub topic (granting publish permission to `gmail-api-push@system.gserviceaccount.com`), attach a push subscription pointing to `https://relay.example.com/webhooks/gmail?token=<GMAIL_WEBHOOK_TOKEN>`, and paste the full topic name (`projects/<id>/topics/<name>`) into **Gmail Pub/Sub topic**.
