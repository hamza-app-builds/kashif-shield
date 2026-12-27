#!/usr/bin/env bash
set -euo pipefail

echo "============================================================"
echo "🛡️  Kashif Shield v2.5.0 — One-Command Cloudflare Deploy ($0)"
echo "============================================================"

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR/backend"

echo "[1/6] Checking Wrangler login..."
npx wrangler whoami || npx wrangler login

echo "[2/6] Provisioning Cloudflare D1, KV, and R2 (Free Tier)..."
echo "  (If already created, copy their IDs into backend/wrangler.toml)"
npx wrangler d1 create kashif-shield-db || true
npx wrangler kv namespace create LOOKUP_CACHE || true
npx wrangler r2 bucket create kashif-shield-assets || true

read -rp "Press ENTER after pasting D1 database_id & KV id into backend/wrangler.toml (or Ctrl+C to abort): "

echo "[3/6] Applying D1 SQL schema migrations..."
npx wrangler d1 execute kashif-shield-db --remote --file=./migrations/0001_schema.sql
npx wrangler d1 execute kashif-shield-db --remote --file=./migrations/0002_moderation_and_push.sql

echo "[4/6] Setting Worker secrets (ADMIN_TOKEN & JWT_SECRET)..."
echo "Enter a strong ADMIN_TOKEN for your External DB Uploader Portal:"
npx wrangler secret put ADMIN_TOKEN
echo "Enter a strong JWT_SECRET for HMAC device authentication:"
npx wrangler secret put JWT_SECRET

echo "[5/6] Deploying Cloudflare Worker API..."
npx wrangler deploy

echo "[6/6] Deploying Official App Storefront to Cloudflare Pages..."
cd "$ROOT_DIR"
npx wrangler pages deploy storefront/public --project-name=kashif-shield-store

read -rp "Optional: Enter your Telegram Bot Token from @BotFather (or press ENTER to skip): " TG_TOKEN
if [ -n "${TG_TOKEN:-}" ]; then
  read -rp "Enter your deployed Worker URL (e.g. https://kashif-shield-api.xxx.workers.dev): " WORKER_URL
  cd "$ROOT_DIR/backend"
  printf "%s" "$TG_TOKEN" | npx wrangler secret put TELEGRAM_BOT_TOKEN
  curl -sS "https://api.telegram.org/bot${TG_TOKEN}/setWebhook?url=${WORKER_URL%/}/api/v1/telegram/webhook"
  echo ""
  echo "✅ Telegram Viral Search Bot webhook configured!"
fi

echo "============================================================"
echo "🚀 Deployment Complete! Your Storefront & API are LIVE at $0!"
echo "============================================================"
