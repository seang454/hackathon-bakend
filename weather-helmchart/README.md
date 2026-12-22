# `weather-helmchart` — Production Umbrella Helm Chart + GitOps CI/CD

Deploys the **Cambodia Weather & Agriculture Platform** on a 3-node Kubespray Kubernetes cluster (**Traefik Gateway API + Longhorn + cert-manager + Argo CD + GitHub Actions**) using **4 independent toggleable subcharts**:

```text
weather-helmchart/
├── Chart.yaml               # Umbrella chart (postgres + minio + ollama + backend)
├── values.yaml              # Central global.* + TLS + true/false toggle per subchart
├── templates/
│   ├── tls.yaml             # cert-manager ClusterIssuer (letsencrypt-prod) + Gateway TLS Certificate
│   └── NOTES.txt            # Post-install summary & tunnel commands
└── charts/
    ├── postgres/            # Subchart 1: pgvector/pgvector:pg17 (Longhorn 50Gi PVC)
    ├── minio/               # Subchart 2: minio/minio:latest (Longhorn 50Gi PVC + minio-weather.seang.shop)
    ├── ollama/              # Subchart 3: ollama/ollama:latest CPU (Longhorn 20Gi PVC + auto-pull nomic-embed-text)
    └── backend/             # Subchart 4: Spring Boot 4 + HPA (1->3) + ordered initContainers + backend-weather.seang.shop
```

---

## 1. Automated GitOps CI/CD Flow (GitHub Actions → GHCR → Argo CD)

```text
git push origin master
  -> GitHub Actions (.github/workflows/ci-cd.yml)
     1. Builds Dockerfile -> pushes ghcr.io/seang454/hackathon-bakend:<git-sha> + :latest
     2. Bumps backend.image.tag in weather-helmchart/values.yaml ([skip ci])
  -> GitHub Push Webhook (https://argocd-weather.seang.shop/api/webhook)
  -> Argo CD Application (argocd/weather-application.yaml, prune + selfHeal)
  -> Kubernetes Namespace `weather`:
     - postgres (50Gi Longhorn) -> minio (50Gi Longhorn) -> ollama (20Gi Longhorn)
     - backend waits via initContainers -> runs Flyway V1-V10 -> scales via HPA (1..3 pods)
```

---

## 2. Subchart Toggles & Storage Defaults (`values.yaml`)

| Subchart | Toggle | Longhorn PVC | Public Hostname (Traefik Gateway API) |
| :--- | :--- | :---: | :--- |
| **`postgres`** | `postgres.enabled: true` | `50Gi` | Internal only (`cambodia-weather-postgres:5432`) |
| **`minio`** | `minio.enabled: true` | `50Gi` | `minio-weather.seang.shop` (Console `:9001`; S3 API `:9000` internal) |
| **`ollama`** | `ollama.enabled: true` | `20Gi` | Internal only (`cambodia-weather-ollama:11434`, auto-pulls `nomic-embed-text`) |
| **`backend`** | `backend.enabled: false` *(true in Argo CD)* | Stateless (`HPA 1..3`) | `backend-weather.seang.shop` (SSE timeout `0s` on `/ask-stream` & `/weather/stream`) |

---

## 3. First-Time Argo CD & Webhook Setup (on `master01`)

### A. Configure GitHub Webhook
In **GitHub → `seang454/hackathon-bakend` → Settings → Webhooks → Add webhook**:
- **Payload URL:** `https://argocd-weather.seang.shop/api/webhook`
- **Content type:** `application/json`
- **Secret:** Same random string patched into `argocd-secret`:
  ```bash
  kubectl -n argocd patch secret argocd-secret \
    -p '{"stringData":{"webhook.github.secret":"<YOUR_RANDOM_HEX_SECRET>"}}'
  ```
- **Events:** `Just the push event`

### B. Apply Argo CD Application & Set Secrets Safely (Never Commit Secrets to Git!)
```bash
# 1. Apply the Argo CD Application
kubectl apply -f https://raw.githubusercontent.com/seang454/hackathon-bakend/master/argocd/weather-application.yaml

# 2. Get Argo CD initial admin password (if needed)
kubectl -n argocd get secret argocd-initial-admin-secret -o jsonpath="{.data.password}" | base64 -d; echo

# 3. Generate a strong 64-char JWT secret
openssl rand -hex 32

# 4. Log in & inject all production secrets + feature flags (or edit in Argo CD UI -> App Details -> Parameters)
argocd login argocd-weather.seang.shop --username admin --grpc-web
argocd app set cambodia-weather \
  -p global.postgres.password="<STRONG_DB_PASSWORD>" \
  -p global.minio.secretKey="<STRONG_MINIO_SECRET>" \
  -p backend.secrets.jwtSecret="<GENERATED_64_CHAR_JWT_SECRET>" \
  -p backend.secrets.geminiApiKey="<YOUR_GEMINI_API_KEY>" \
  -p backend.config.telegramEnabled="true" \
  -p backend.secrets.telegramBotToken="<YOUR_TELEGRAM_BOT_TOKEN>" \
  -p backend.config.mailEnabled="true" \
  -p backend.config.mailUsername="pengseangsim210@gmail.com" \
  -p backend.secrets.mailPassword="<YOUR_GMAIL_APP_PASSWORD>" \
  -p backend.config.bakongEnabled="true" \
  -p backend.secrets.bakongToken="<YOUR_BAKONG_TOKEN>"

# 5. If postgres already initialized earlier, sync the DB user password to match:
kubectl -n weather exec cambodia-weather-postgres-0 -- \
  psql -U weather -d weather_db -c "ALTER USER weather WITH PASSWORD '<STRONG_DB_PASSWORD>';"
```

### C. Verify Let's Encrypt HTTPS (`cert-manager` + Traefik Gateway API)
If your cluster already manages `traefik/traefik-gateway-cert` (default `tls.enabled: false`), ensure all 3 hostnames are listed in its `spec.dnsNames`:
```bash
kubectl -n traefik patch certificate traefik-gateway-cert --type='json' -p='[
  {"op": "replace", "path": "/spec/dnsNames", "value": [
    "argocd-weather.seang.shop",
    "minio-weather.seang.shop",
    "backend-weather.seang.shop"
  ]}
]'

# Watch TLS certificate become READY=True (~30s):
kubectl -n traefik get certificate traefik-gateway-cert

# Once READY=True, enable HTTP -> HTTPS 301 redirects on both domains:
argocd app set cambodia-weather \
  -p minio.httpRoute.redirectToHttps=true \
  -p backend.httpRoute.redirectToHttps=true
```

---

## 4. VPS Firewall & Safe Remote Access

- **Open Publicly (TCP):** `80` and `443` (for Traefik Gateway `traefik/traefik-gateway` serving `backend-weather.seang.shop`, `minio-weather.seang.shop`, and `argocd-weather.seang.shop`), plus SSH (`22` restricted to your IP).
- **Keep CLOSED Publicly:** `5432` (PostgreSQL), `9000` (MinIO S3 API), `11434` (Ollama), `6443` (K8s API), `etcd`, and Longhorn UI.

```bash
# Connect to PostgreSQL safely from your laptop (IntelliJ / psql / DBeaver)
kubectl -n weather port-forward svc/cambodia-weather-postgres 5432:5432
```

---

## 5. Run Spring Boot Locally Connected to Server PostgreSQL + MinIO + Ollama

When `backend.enabled=false` on Kubernetes, you can run `WeatherApplication` in IntelliJ while storing all data on your Kubernetes server:

1. Stop local Docker containers (`docker compose down`) and set these in local `.env`:
   ```env
   SPRING_DOCKER_COMPOSE_ENABLED=false
   SPRING_DATASOURCE_PASSWORD=<server-postgres-password>
   MINIO_SECRET_KEY=<server-minio-secret-key>
   OLLAMA_BASE_URL=http://localhost:11435
   ```
2. Forward all 3 internal cluster services in the background on `master01` (using `11435` for Ollama so it never conflicts with local Windows Ollama on `11434`):
   ```bash
   kubectl -n weather port-forward svc/cambodia-weather-postgres 5432:5432 &
   kubectl -n weather port-forward svc/cambodia-weather-minio 9000:9000 &
   kubectl -n weather port-forward svc/cambodia-weather-ollama 11435:11434 &
   ```
3. Open 1 encrypted SSH tunnel from Windows PowerShell (**do NOT open ports `5432`, `9000`, or `11435` on your VPS firewall** — everything tunnels safely over SSH port `22`):
   ```powershell
   ssh -N -L 5432:127.0.0.1:5432 -L 9000:127.0.0.1:9000 -L 11435:127.0.0.1:11435 ubuntu@<MASTER01_IP>
   ```
4. Verify `nomic-embed-text` is pulled inside the K8s Ollama pod:
   ```bash
   kubectl -n weather exec deploy/cambodia-weather-ollama -- ollama list
   ```

---

## 6. Manual Helm CLI Alternative (Without Argo CD)

```bash
helm lint ./weather-helmchart
helm upgrade --install cambodia-weather ./weather-helmchart \
  --namespace weather --create-namespace \
  --set global.postgres.password="STRONG_DB_PASSWORD" \
  --set global.minio.secretKey="STRONG_MINIO_SECRET"
```
