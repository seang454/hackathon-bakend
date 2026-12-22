# `weather-helmchart` — Pure Umbrella Helm Chart (3 Subcharts)

Deploys the **Cambodia Weather & Agriculture Platform** on your 3-node Kubespray cluster (**Traefik Gateway API + Longhorn + cert-manager**) using **3 independent toggleable subcharts**:

```text
weather-helmchart/
├── Chart.yaml               # Umbrella chart (postgres + minio + backend)
├── values.yaml              # Central values (global.* + true/false toggles per subchart)
├── templates/NOTES.txt      # Post-install summary & port-forward commands
└── charts/
    ├── postgres/            # Subchart 1: pgvector/pgvector:pg17 (Longhorn PVC)
    ├── minio/               # Subchart 2: minio/minio:latest (Longhorn PVC)
    └── backend/             # Subchart 3: Spring Boot 4 + Traefik HTTPRoute + initContainers
```

---

## Ordered Deployment Flow

- **Subchart toggles in `values.yaml`:**
  - `postgres.enabled: true`
  - `minio.enabled: true`
  - `backend.enabled: false` *(default — deploy PostgreSQL + MinIO first, then flip `backend.enabled=true`!)*
- **Guaranteed startup order:** `backend` runs `wait-for-postgres` → `wait-for-minio` `initContainers` before starting Spring Boot, so Flyway and MinIO bucket creation succeed cleanly on the first boot.

---

## Quick Start on `master01`

### 1. Deploy PostgreSQL + MinIO First (`backend.enabled=false` is already the default)
```bash
helm lint ./weather-helmchart
helm upgrade --install cambodia-weather ./weather-helmchart \
  --namespace weather --create-namespace \
  --set global.postgres.password="STRONG_DB_PASSWORD" \
  --set global.minio.secretKey="STRONG_MINIO_SECRET"

kubectl -n weather get pods,pvc,svc
```

### 2. Enable & Deploy Spring Boot Backend Once Your Docker Image Is Pushed
```bash
helm upgrade --install cambodia-weather ./weather-helmchart \
  --namespace weather --reuse-values \
  --set backend.enabled=true \
  --set backend.image.repository=YOUR_DOCKERHUB_USER/cambodia-weather-api \
  --set backend.image.tag=1.0.0 \
  --set backend.httpRoute.hostnames[0]=backend-weather.seang.shop \
  --set backend.secrets.jwtSecret="STRONG_32_PLUS_CHAR_JWT_SECRET" \
  --set backend.secrets.geminiApiKey="YOUR_GEMINI_API_KEY"
```

### 3. Enforce HTTPS (Once `cert-manager` Issues `traefik/traefik-gateway-tls`)
```bash
helm upgrade --install cambodia-weather ./weather-helmchart \
  --namespace weather --reuse-values \
  --set minio.httpRoute.redirectToHttps=true \
  --set backend.httpRoute.redirectToHttps=true
```

---

## VPS Firewall & Safe Remote Access

- **Open Publicly (TCP):** `80` and `443` (for Traefik Gateway `traefik/traefik-gateway` serving `backend-weather.seang.shop` & `minio-weather.seang.shop`), plus SSH (`22` restricted to your IP).
- **Keep CLOSED Publicly:** `5432` (PostgreSQL), `9000` (MinIO S3 API), `6443` (K8s API), `etcd`, and Longhorn UI.

```bash
# PostgreSQL on localhost:5432 (for IntelliJ / psql / DBeaver)
kubectl -n weather port-forward svc/cambodia-weather-postgres 5432:5432
```
