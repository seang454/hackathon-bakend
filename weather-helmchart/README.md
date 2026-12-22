# `weather-helmchart` — Kubernetes Helm Chart (Gateway API + Traefik + Longhorn + cert-manager)

Deploys the **Cambodia Weather & Agriculture Platform** Spring Boot 4 backend with **2 local Helm subcharts**, matched to your 3-node Kubespray cluster (**Traefik Gateway API**, **Longhorn** storage, and **cert-manager** TLS):

1. **`charts/postgres`** — `pgvector/pgvector:pg17` (`StatefulSet` + **Longhorn** 10Gi PVC + `pg_isready` probes)
2. **`charts/minio`** — `minio/minio:latest` (`Deployment` + **Longhorn** 10Gi PVC + API `:9000` & Console `:9001` + health probes)

---

## Traffic Flow

```text
Client (HTTP :80 / HTTPS :443)
  -> Node hostPort 80/443 -> Traefik DaemonSet (Gateway: traefik/traefik-gateway)
  -> Gateway API HTTPRoute (weather-helmchart, SSE timeout 0s on /ask-stream & /weather/stream)
  -> ClusterIP Service (cambodia-weather-weather-helmchart:8080)
  -> Spring Boot weather-api Pod
       ├── PostgreSQL pgvector (cambodia-weather-postgres:5432, Longhorn PVC)
       └── MinIO S3 Storage   (cambodia-weather-minio:9000, Longhorn PVC)
```

---

## Quick Start

### 1. Lint & Render Templates (Dry-Run)
```bash
helm lint ./weather-helmchart
helm template cambodia-weather ./weather-helmchart
```

### 2. Deploy (HTTP First, Before TLS Secret Is Ready)
```bash
helm upgrade --install cambodia-weather ./weather-helmchart \
  --namespace weather --create-namespace \
  --set image.repository=your-registry/cambodia-weather-api \
  --set image.tag=1.0.0 \
  --set httpRoute.hostnames[0]=api.yourdomain.com \
  --set global.postgres.password="STRONG_DB_PASSWORD" \
  --set global.minio.secretKey="STRONG_MINIO_SECRET" \
  --set secrets.jwtSecret="STRONG_32_PLUS_CHAR_JWT_SECRET" \
  --set secrets.geminiApiKey="YOUR_GEMINI_API_KEY"
```

### 3. Enable HTTPS + HTTP->HTTPS 301 Redirect (Once `cert-manager` Issues `traefik/traefik-gateway-tls`)
```bash
helm upgrade --install cambodia-weather ./weather-helmchart \
  --namespace weather \
  --reuse-values \
  --set httpRoute.redirectToHttps=true
```
*(Or let this chart create the `cert-manager` `Certificate` directly by adding `--set certificate.enabled=true --set certificate.dnsNames[0]=api.yourdomain.com --set certificate.issuerRef.name=letsencrypt-prod`.)*

### 4. Verify on Your Cluster
```bash
kubectl -n weather get pods,pvc,svc,httproute
kubectl -n weather describe httproute
```

---

## VPS Firewall & Safe Remote Access

- **Open Publicly (TCP):** `80` and `443` (for Traefik Gateway `traefik/traefik-gateway`), plus SSH (`22` restricted to your IP).
- **Keep CLOSED Publicly:** `5432` (PostgreSQL), `9000` / `9001` (MinIO), `6443` (K8s API), `etcd`, and Longhorn UI.
  - Inside Kubernetes, `weather-api` talks to PostgreSQL (`cambodia-weather-postgres:5432`) and MinIO (`cambodia-weather-minio:9000`) privately via `ClusterIP` over Calico.

### Connect to PostgreSQL or MinIO Safely from Your Laptop
```bash
# PostgreSQL on localhost:5432 (for IntelliJ / psql / DBeaver)
kubectl -n weather port-forward svc/cambodia-weather-postgres 5432:5432

# MinIO Console on http://localhost:9001
kubectl -n weather port-forward svc/cambodia-weather-minio 9001:9001
```
