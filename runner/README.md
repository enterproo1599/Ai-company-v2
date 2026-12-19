# AI Company Remote Runner (Phase E4)

Build and run the remote sidecar on any VPS, home PC, or Docker host behind HTTPS (Caddy/Nginx/Tailscale):

```bash
docker build -f runner/Dockerfile -t aicompany-runner .
docker run -d --name aicompany-runner --restart unless-stopped \
  -p 8643:8643 \
  -v "$(pwd)/workspace:/workspace" \
  -e AI_COMPANY_TOKEN="$(openssl rand -hex 24)" \
  aicompany-runner
```

Notes:
- Place Caddy/Nginx TLS or Tailscale Serve in front of port `8643` for public hosts (`https://...` is enforced by the Android app for non-LAN hosts).
- Paste the URL and token into **Runtime -> Remote runner** inside the app.
