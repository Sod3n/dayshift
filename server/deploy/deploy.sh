#!/bin/sh
# Deploy DayShift backend to an Ubuntu VPS over SSH.
# Usage:
#   SSH_CONFIG=/path/to/ssh/config SSH_HOST=vpn-exit DOMAIN=1-2-3-4.sslip.io ./server/deploy/deploy.sh
# Creates /etc/dayshift/env with a freshly generated API token on first install (never overwrites existing token).
set -eu
cd "$(dirname "$0")/../.."

SSH_HOST="${SSH_HOST:?Set SSH_HOST (e.g. vpn-exit)}"
DOMAIN="${DOMAIN:?Set DOMAIN (e.g. 1-2-3-4.sslip.io)}"
DEFAULT_TZ="${DEFAULT_TZ:-Europe/Riga}"
DEFAULT_DAY_START="${DEFAULT_DAY_START:-6}"

if [ -n "${SSH_CONFIG:-}" ]; then
    SSH_CMD="ssh -F $SSH_CONFIG $SSH_HOST"
    SCP_CMD="scp -F $SSH_CONFIG"
else
    SSH_CMD="ssh $SSH_HOST"
    SCP_CMD="scp"
fi

echo "==> Preparing /opt/dayshift and /var/lib/dayshift on $SSH_HOST"
$SSH_CMD "id -u dayshift >/dev/null 2>&1 || useradd --system --home-dir /var/lib/dayshift --shell /usr/sbin/nologin dayshift
mkdir -p /opt/dayshift /var/lib/dayshift /etc/dayshift
chown dayshift:dayshift /var/lib/dayshift
chmod 750 /var/lib/dayshift /etc/dayshift"

echo "==> Uploading server/app.py and systemd unit"
$SCP_CMD server/app.py "$SSH_HOST:/opt/dayshift/app.py"
$SCP_CMD server/deploy/dayshift.service "$SSH_HOST:/etc/systemd/system/dayshift.service"

echo "==> Configuring environment (preserving existing token if present)"
$SSH_CMD "chmod 755 /opt/dayshift/app.py
if [ ! -f /etc/dayshift/env ]; then
    TOKEN=\$(python3 -c 'import secrets; print(secrets.token_urlsafe(32))')
    cat > /etc/dayshift/env <<EOF
DAYSHIFT_DB=/var/lib/dayshift/dayshift.db
DAYSHIFT_HOST=127.0.0.1
DAYSHIFT_PORT=8787
DAYSHIFT_DEFAULT_TZ=$DEFAULT_TZ
DAYSHIFT_DEFAULT_DAY_START=$DEFAULT_DAY_START
DAYSHIFT_TOKEN=\$TOKEN
EOF
    chown root:dayshift /etc/dayshift/env
    chmod 640 /etc/dayshift/env
    echo 'Generated new /etc/dayshift/env'
else
    echo 'Keeping existing /etc/dayshift/env'
fi
systemctl daemon-reload
systemctl enable --now dayshift.service
systemctl restart dayshift.service"

echo "==> Installing/configuring Caddy HTTPS reverse proxy for $DOMAIN"
$SSH_CMD "if ! command -v caddy >/dev/null 2>&1; then
    export DEBIAN_FRONTEND=noninteractive
    apt-get update -qq
    apt-get install -y -qq caddy
fi
cat > /etc/caddy/Caddyfile <<EOF
{
	servers {
		protocols h1 h2
	}
}

$DOMAIN {
	encode gzip
	reverse_proxy 127.0.0.1:8787
}
EOF
systemctl enable --now caddy
systemctl restart caddy
sleep 3
curl -sf http://127.0.0.1:8787/health && echo ''
systemctl is-active dayshift caddy"

echo "==> Done! Server URL: https://$DOMAIN"
