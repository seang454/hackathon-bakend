# Feature Architecture: Cambodia Weather & Agriculture Platform

## Deployment and client changes for Flyway V11

- Stop older alert schedulers during the upgrade. Flyway creates the queue at startup. Existing alerts without a rule remain in the database and are excluded from feeds because their ownership is ambiguous.
- For subprovince queries, display `scope=model_grid` as an hourly Open-Meteo estimate. Display `scope=province` as a regional observation even when the requested code is a commune. A regional fallback cannot trigger a local rule.
- Handle absent readings and null condition icons. Display `UNKNOWN` for unavailable health categories or incomplete seven-day flood estimates. Flood thresholds are preliminary and require local calibration.
- Farming endpoints return HTTP 503 for stale forecasts. Show `INSUFFICIENT_DATA` for incomplete irrigation inputs. An empty window list means no qualifying period could be confirmed.
- Live checkout requires `BAKONG_ENABLED=true`, a token and the intended merchant account ID. Verification requires numeric amount, currency and `toAccountId` matching the checkout and configured recipient. Confirm the relay response format in staging. Mock payments and test prices require an explicit dev, local or test Spring profile. Production profiles reject both modes.
- Telegram and email jobs use the PostgreSQL `alert_deliveries` queue. The worker polls every ten seconds, checks subscription status again, and retries after 1, 2 and 4 minutes. Jobs expire after three hours. A process crash after a successful send can cause duplicate delivery.


Detailed technical specification for all **11 implemented features** under `src/main/java/rupp/co/weather/features/` (see [TECH_STACK.md](TECH_STACK.md) for the tech stack, [DATA_MODEL.md](DATA_MODEL.md) for the 22-table ERD & Data Dictionary, and [AI_ADVISOR.md](AI_ADVISOR.md) for the Spring AI 2.0 Hybrid Dual-RAG flow).

---

## What Each Feature Can Do (Whole-Project Overview)

| # | Feature | What It Can Do for Users, Farmers & Admins |
| :---: | :--- | :--- |
| **1** | **`location/`** | Search all 25 provinces, districts, communes & villages in **Khmer & English**, find nearest location via GPS, and auto-sync Cambodia's official DataEF 2025 hierarchy via single-request bulk CSV (`/file`). |
| **2** | **`weather/`** | Live DataEF weather, AQI & UV + 48h/7-day Open-Meteo forecasts (temp, rain, wind, soil moisture, ET0, VPD), heatwave/UV/PM2.5 health guide, coastal marine safety (Sihanoukville, Kampot, Kep, Koh Kong), 90-day history & live SSE updates. |
| **3** | **`map/`** | Serves Cambodia Province, District & Commune GeoJSON borders + live color-coded map overlays (`temp`, `rain`, `aqi`, `uv`, `flood`) for interactive Leaflet maps. |
| **4** | **`agriculture/`** | Turns live weather & soil forecasts into Khmer/English **irrigation advice** (`ET0` vs rain & soil moisture), candidate **3-hour spray windows**, **5-day solar drying ratings**, and crop stress alerts for 6 Cambodian crops. |
| **5** | **`alerts/`** | Evaluates custom & system weather thresholds (`TEMP_C`, `PRECIP_MM`, `UV`, `PM25`, `WIND_KPH`) with 3h deduplication cooldowns, plus **Mekong & Tonle Sap 7-day river flood risk** monitoring. |
| **6** | **`notification/`** | Sends real-time Khmer/English weather & flood alerts via **Telegram Bot** (`@CambodiaWeatherAlertBot`) and **SMTP Email** on virtual threads with full delivery logs. |
| **7** | **`analytics/`** | Ranks all 25 provinces (hottest, rainiest, cleanest air), compares 2–3 locations side-by-side, plots 7/30-day trends, and compares current weather against Open-Meteo historical climate archives to detect droughts. |
| **8** | **`auth/`** | Stateless HS256 JWT registration/login (`ROLE_USER`, `ROLE_ADMIN`), user profile with Telegram Chat ID & preferred language, and plan-limited saved farm plots/locations. |
| **9** | **`admin/`** | Operator dashboard & manual triggers (`ROLE_ADMIN`) to sync DataEF locations, refresh weather, inspect DB row counts, SSE subscribers, and `CircuitBreaker` health (`dataef`, `openmeteo`, `gemini`). |
| **10** | **`ai/`** | **ChatGPT-style Khmer/English Multimodal AI Advisor** — just type a question and/or upload a crop/field photo (auto-detects province & crop, asks clarifying questions if location is missing), grounded in **live Open Data + 35+ Cambodia research PDFs** (`MinIO` → `Ollama nomic-embed-text` → `pgvector`), streaming live token-by-token via **SSE (`/ask-stream`)** with exact PDF page citations. |
| **11** | **`billing/`** | Freemium SaaS subscriptions (`FREE` \$0, `PRO_FARM` \$2.99/mo, `BUSINESS` \$19.99/mo) with EMVCo **Bakong KHQR** checkout & MD5 payment verification (`direct`, `proxy`, `mock`, `test` modes). |

---

## Quick Map: Where Each Responsibility Lives

| Feature | External APIs Used? | Scheduled Jobs? | Main Database Tables |
| :--- | :--- | :--- | :--- |
| **`location/`** | **Yes** — DataEF 4 hierarchy + 25 coordinate APIs (`/file` bulk CSV + `/json` fallback) | Async startup (if empty) + monthly (`0 0 3 1 * *`) | `provinces`, `districts`, `communes`, `villages`, `location_sync_reports` |
| **`weather/`** | **Yes** — DataEF (`/weather`, `/aqi`, `/uv`) & Open-Meteo (`/forecast`, `/air-quality`, `/marine`) | **Yes** — 30m, 60m, 2h, daily cleanup | `weather_snapshots`, `aqi_snapshots`, `uv_snapshots`, `forecast_snapshots` |
| **`map/`** | Optional on-demand DataEF GeoJSON download (cached in Caffeine) | No | Reads `weather_snapshots` + cached GeoJSON |
| **`agriculture/`** | No (reads `weather/` & `location/`) | No | `crop_profiles` |
| **`alerts/`** | **Yes** — Open-Meteo `/flood` + evaluated after `weather/` syncs | Triggered by `weather/` scheduler | `alert_rules`, `weather_alerts` |
| **`notification/`** | **Yes** — Telegram Bot API & SMTP Email | Async/event-driven from `alerts/` | `notification_subscriptions`, `notification_logs` |
| **`analytics/`** | **Yes** — Open-Meteo `/archive` + DB snapshots | No | Reads `weather_snapshots`, `aqi_snapshots`, `uv_snapshots` |
| **`auth/`** | No | No | `users`, `favorite_locations` |
| **`admin/`** | No (orchestrates `location/` & `weather/`) | No | Reads all tables, circuit breakers & sync reports |
| **`ai/`** | **Yes** — Spring AI 2.0 Hybrid Dual-RAG (Gemini `gemini-3.5-flash-lite` chat/vision + direct Gemini SSE + Ollama `nomic-embed-text` 768d + `PgVectorStore`) + MinIO | **Yes** — 15m MinIO PDF auto-sync (`KnowledgeSyncScheduler`) | `ai_conversations`, `knowledge_documents`, `vector_store` |
| **`billing/`** | **Yes** — Bakong KHQR (`direct` / Cambodia `proxy` / `mock`) | No | `subscription_plans`, `user_subscriptions`, `payment_transactions` |

---

## 1. `location/` — Cambodia Admin Hierarchy & Search

* **Purpose:** Single source of truth for Cambodia's 2025 administrative hierarchy (`Province` → `District` → `Commune` → `Village`) with bilingual Khmer/English names and decimal coordinates.
* **Internal Components:**
  * `client/DataEfLocationClient`: Uses `RestClient` to download DataEF's `/file` bulk CSV endpoint (1 HTTP request per dataset, ~300 ms) with automatic fallback to paginated `/json` (`1800ms` adaptive pacing + `Retry-After` retry) for the 4 hierarchy datasets and 25 provincial coordinate datasets.
  * `domain/`: `Province`, `District`, `Commune`, `Village` (with `code`, `nameKh`, `nameEn`, `lat`, `lng`, `coordSource`, and `weatherApiProvince` on `Province`), plus `LocationSyncReport`.
  * `repository/`: Spring Data JPA repositories with indexed lookups by parent code and case-insensitive Khmer/English search.
  * `service/LocationSyncService`: Runs `common/cleaning/DataCleaner` (DMS → decimal `lat`/`lng`, Cambodia bounds `9.5..15.5` & `101.5..108.5`, leading-zero padding, deduplication, centroid fallbacks, orphan flagging), bulk-saves into PostgreSQL, records `LocationSyncReport`, and warms the Caffeine cache.
  * `scheduler/LocationScheduler`: Runs async on startup if `provinces` is empty, plus monthly `@Scheduled(cron = "0 0 3 1 * *")`.
  * `service/LocationService`: Serves hierarchy dropdowns, search, and Haversine nearest-location lookup from Caffeine cache.
  * `controller/LocationController`: Public REST endpoints.
* **Data Flow:**
  1. App starts → `LocationScheduler` checks if `provinces` table is empty → triggers `LocationSyncService` asynchronously in the background.
  2. `DataEfLocationClient` fetches DataEF datasets → `DataCleaner` cleans & validates → saves clean rows to PostgreSQL + `location_sync_reports`.
  3. Browser/mobile requests are served from Caffeine in < 1 ms without hitting PostgreSQL.
* **API Endpoints:**
  * `GET /api/v1/locations/provinces` — all 25 provinces
  * `GET /api/v1/locations/provinces/{provinceCode}/districts` — districts in a province
  * `GET /api/v1/locations/districts/{districtCode}/communes` — communes in a district
  * `GET /api/v1/locations/communes/{communeCode}/villages` — villages in a commune
  * `GET /api/v1/locations/search?q={text}&limit=20` — searches Khmer & English names across all levels
  * `GET /api/v1/locations/nearest?lat={lat}&lng={lng}` — returns nearest village/commune/district/province from GPS
  * `GET /api/v1/locations/sync-report` — returns latest DataEF sync & `DataQualityReport` metrics
* **Connects to:** Every other feature (`weather`, `map`, `agriculture`, `alerts`, `analytics`, `auth`) resolves codes and coordinates through `LocationService`.

---

## 2. `weather/` — Real-Time External Fetching, Forecasts, History & SSE

* **Purpose:** The **only** feature that fetches weather data from **DataEF** and **Open-Meteo**. It stores snapshots in PostgreSQL, keeps latest data in Caffeine, streams live updates via SSE, and notifies `alerts/`.
* **Internal Components:**
  * `config/`: `DataEfProperties` & `OpenMeteoProperties` (base URLs, timeouts, delay between requests).
  * `client/DataEfClient`: Uses `RestClient` (5s connect / 15s read timeout, `CircuitBreaker`, and `429`/`5xx`/`Retry-After` retries) to call:
    * `GET /api/v1/realtime-api/weather?province={weatherApiProvince}`
    * `GET /api/v1/realtime-api/aqi?province={weatherApiProvince}`
    * `GET /api/v1/realtime-api/uv?province={weatherApiProvince}`
  * `client/OpenMeteoClient`: Uses `RestClient` (with `CircuitBreaker` + retries) to fetch `/forecast`, `/air-quality`, `/flood`, `/marine`, and `/archive` including agricultural variables (`soil_temperature_0cm`, `soil_moisture_0_to_1cm`, `soil_moisture_3_to_9cm`, `vapour_pressure_deficit`, `et0_fao_evapotranspiration`, `precipitation_probability`, `wind_speed_10m`, `wind_gusts_10m`).
  * `scheduler/WeatherScheduler`: Runs `@Scheduled` jobs (`zone = "Asia/Phnom_Penh"`), with `AtomicBoolean` overlap guards and unchanged-data deduplication:
    * **Every 30 min (`0 */30 * * * *`):** Fetch DataEF current weather (25 provinces) → skip unchanged rows → save `weather_snapshots` → update cache → push SSE → trigger `alerts/`.
    * **Every 60 min (`0 5 * * * *`):** Fetch DataEF AQI (25 provinces) → skip unchanged rows → save `aqi_snapshots`.
    * **Every 60 min (`0 10 * * * *`):** Fetch DataEF UV (25 provinces) → skip unchanged rows → save `uv_snapshots`.
    * **Every 2 hours (`0 15 */2 * * *`):** Refresh Open-Meteo forecasts for all 25 provinces → save `forecast_snapshots` (districts, communes & villages are fetched on-demand by `(lat, lng)` and cached 30 min in Caffeine).
    * **Daily at 02:00 (`0 0 2 * * *`):** Delete snapshot rows older than 90 days.
  * `service/WeatherService`: Serves current weather, forecasts (fetches Open-Meteo on-demand for commune/village codes and caches in Caffeine for 30 min), and historical series. Falls back to the last saved PostgreSQL snapshot if an external API is down.
  * `service/SseBroadcastService` & `controller/WeatherSseController`: Manages `SseEmitter` connections and pushes updates to browsers in real time.
* **Database Tables:**
  * `weather_snapshots` (`id`, `province_code`, `temp_c`, `feelslike_c`, `humidity`, `precip_mm`, `wind_kph`, `wind_dir`, `pressure_mb`, `condition_text`, `condition_icon`, `last_updated`, `fetched_at`) — indexed on `(province_code, fetched_at)`.
  * `aqi_snapshots` (`id`, `province_code`, `pm2_5`, `pm10`, `co`, `no2`, `o3`, `so2`, `us_epa_index`, `fetched_at`).
  * `uv_snapshots` (`id`, `province_code`, `uv`, `fetched_at`).
  * `forecast_snapshots` (`id`, `location_code`, `payload_json`, `fetched_at`).
* **API Endpoints:**
  * `GET /api/v1/weather/current/{code}` — current province weather + AQI + UV (and `stale` indicator on DB fallback)
  * `GET /api/v1/weather/forecast/{code}` — hourly (48h) + daily (7-day) forecast for any province, district, commune, or village
  * `GET /api/v1/weather/history/{provinceCode}?days=7` — time-series from `weather_snapshots`
  * `GET /api/v1/weather/health-guide/{code}` — Khmer/English heatwave, UV & PM2.5 health guide
  * `GET /api/v1/weather/marine/{code}` — coastal wave & wind safety for Sihanoukville, Kampot, Kep & Koh Kong
  * `GET /api/v1/weather/stream` — SSE endpoint (`text/event-stream`) pushing live updates (capped at 1,000 subscribers)
* **Connects to:** `location/` (coordinates & `weather_api_province`), `agriculture/` (provides forecast + soil metrics), `map/` (provides latest province metrics), `alerts/` (triggers evaluation after sync), `analytics/` (provides snapshot history).

---

## 3. `map/` — Interactive GeoJSON Boundaries & Weather Overlays

* **Purpose:** Supplies Cambodia's geographic polygon boundaries and live metric values so Leaflet can render interactive, color-coded weather maps.
* **Internal Components:**
  * `service/MapService`: Loads and caches simplified Province (`1.07 MB`), District (`2.44 MB`), and Commune (`6.32 MB`) GeoJSON files (from DataEF `pd_66c2f42249eb6c00013c1383`, `pd_66c2f6a149eb6c00013c1384`, `pd_66c2f89949eb6c00013c1385`), and builds lightweight metric overlay maps from `WeatherService`.
  * `controller/MapController`: Serves boundaries (with HTTP cache headers) and overlay values.
* **API Endpoints:**
  * `GET /api/v1/map/boundaries/{level}` (`province` | `district` | `commune`, optional `?provinceCode=...` filter for district/commune to keep mobile payloads small)
  * `GET /api/v1/map/overlays?metric=temp|rain|aqi|uv` — returns `{ adminCode: value, colorLevel, label }` for map coloring
* **Connects to:** `location/` (admin codes) and `weather/` (latest snapshot metrics).

---

## 4. `agriculture/` — Farming & Crop Advisories

* **Purpose:** Core differentiator for Cambodian farmers and agricultural planners—translates commune/village weather and soil forecasts into clear, actionable advice in Khmer and English.
* **Internal Components:**
  * `domain/CropProfile`: Crop definitions (e.g., `RICE_WET`, `RICE_DRY`, `CASSAVA`, `VEGETABLES`, `CORN`, `PEPPER`) with min/max ideal temperature, max safe spraying wind speed, rain sensitivity, and water demand.
  * `domain/FarmingAdvisoryRule`: Rule thresholds for irrigation, spraying, heat stress, and flood/waterlogging risk.
  * `service/AgricultureAdvisoryService`: Combines `LocationService` (commune/village coordinates) + `WeatherService` (Open-Meteo precipitation, wind, humidity, soil moisture, evapotranspiration `ET0`) to compute:
    * **Irrigation advice:** Whether to irrigate today or wait for forecasted rain (`precipitation_sum` vs `ET0` water loss).
    * **Spray window:** Best 3-hour blocks in the next 48 hours where wind < 12 km/h, rain probability < 20%, and temperature < 33 °C.
    * **Field risk:** Heavy rain / flood risk or multi-day dry-spell warning.
  * `controller/AgricultureController`: Exposes advisory endpoints.
* **API Endpoints:**
  * `GET /api/v1/agriculture/crops` — list supported crops & Khmer/English names
  * `GET /api/v1/agriculture/advisory/{code}?crop={cropCode}` — full 7-day farming advisory aligned to current `Asia/Phnom_Penh` hour
  * `GET /api/v1/agriculture/spray-windows?code={code}` — candidate 3-hour spraying windows for the next 48h
  * `GET /api/v1/agriculture/drying-windows?code={code}` — 5-day solar drying & outdoor work windows
* **Connects to:** `location/` (commune/village coordinates) and `weather/` (Open-Meteo forecast & soil data).

---

## 5. `alerts/` — Weather, AQI & Farming Threshold Rules

* **Purpose:** Automatically detects hazardous weather or farming conditions and records active alerts.
* **Internal Components:**
  * `AlertService` evaluates TEMP_C, PRECIP_MM, PM25, WIND_KPH and UV using an inclusive threshold.
  * `AlertDispatch` atomically records a three-hour cooldown per rule, the alert and one queued delivery per eligible subscription. Only rules without an owner are public.
* **API Endpoints:**
  * `GET /api/v1/alerts?code={adminCode}` returns public warnings plus the authenticated caller's personal alerts.
  * `GET /api/v1/alerts/flood-risk?code={adminCode}` returns a preliminary seven-day estimate.
  * `POST /api/v1/alerts/rules` / `DELETE /api/v1/alerts/rules/{id}` — manage custom user alert rules (authenticated)
* **Connects to:** `weather/` (triggered on sync), `agriculture/` (crop risk rules), `notification/` (sends alerts), `auth/` (user-owned rules).

---

## 6. `notification/` — Telegram Bot, SMTP Email & Delivery Logs

* **Purpose:** Sends triggered alerts to users via **Telegram** (widely used in Cambodia) and **SMTP Email**, with per-user ownership checks and delivery logs.
* **Internal Components:**
  * `config/`: `TelegramProperties` (bot token, API URL) & `MailProperties` (from-address, enabled flag; uses Spring Boot `JavaMailSender`).
  * `client/TelegramBotClient`: Delivers messages via `RestClient` with bot-token redaction in error logs.
  * `domain/NotificationSubscription`: Stores `userId`, `channel` (`TELEGRAM`, `EMAIL`), `target` (Telegram `chatId` or email address), `locationCode`, `language` (`km`/`en`), `enabled`.
  * `domain/NotificationLog`: Tracks `alertId`, `subscriptionId`, `status` (`SENT`, `FAILED`, `SKIPPED`), `sentAt`, `errorMessage`.
  * `service/NotificationService`: Matches triggered `WeatherAlert`s to subscriptions by `locationCode`, formats the message in Khmer or English, sends asynchronously on virtual threads, and logs the result.
  * `controller/NotificationController`: Subscription management, delivery logs, and admin test trigger.
* **API Endpoints:**
  * `GET /api/v1/notifications/subscriptions` — list current user's subscriptions (or all for `ROLE_ADMIN`)
  * `POST /api/v1/notifications/subscribe` — register a Telegram `chatId` or Email subscription
  * `DELETE /api/v1/notifications/subscriptions/{id}` — disable/remove owned subscription
  * `GET /api/v1/notifications/logs` — delivery logs (`ROLE_ADMIN`)
  * `POST /api/v1/notifications/test` — send a test Telegram/Email notification (`ROLE_ADMIN`)
* **Connects to:** `alerts/` (receives new alerts) and `auth/` (links subscriptions to user accounts).

---

## 7. `analytics/` — Trends, Comparisons & Seasonal Summaries

* **Purpose:** Turns stored historical snapshots into insights—province rankings, 7/30-day temperature & AQI charts, and cumulative rainfall summaries for farmers.
* **Internal Components:**
  * `service/AnalyticsService`: Runs aggregated SQL queries (PostgreSQL `DATE_TRUNC`, `MIN`, `MAX`, `AVG`, `SUM`) over `weather_snapshots`, `aqi_snapshots`, and `uv_snapshots`, cached in Caffeine for 15–30 min.
  * `controller/AnalyticsController`: Exposes chart-ready JSON DTOs.
* **API Endpoints:**
  * `GET /api/v1/analytics/comparison?metric=temp|rain|aqi|uv` — ranks all 25 provinces (hottest, coolest, rainiest, cleanest air)
  * `GET /api/v1/analytics/trends?provinceCode={code}&range=7d|30d` — daily min/max/avg series for Chart.js
  * `GET /api/v1/analytics/rainfall-summary?provinceCode={code}&days=30` — total rainfall and rainy-day count
* **Connects to:** `weather/` (snapshot tables) and `location/` (province metadata).

---

## 8. `auth/` — User Accounts, JWT & Saved Locations/Farm Plots

* **Purpose:** Secures personal features (saved communes/villages, farm plots, custom alerts, notification preferences) and separates public users from admins.
* **Internal Components:**
  * `domain/User`: `id`, `email`, `phone`, `passwordHash`, `role` (`ROLE_USER`, `ROLE_FARMER`, `ROLE_ADMIN`), `preferredLang` (`km`/`en`).
  * `domain/FavoriteLocation`: `userId`, `locationCode`, `label` (e.g., `"My Rice Field"`), `cropCode` (optional).
  * `service/JwtService` & `service/AuthService`: Issues and validates stateless JWT tokens (integrates with `config/security/SecurityConfig`).
  * `controller/AuthController`: Registration, login, profile, and saved locations/plots.
* **API Endpoints:**
  * `POST /api/v1/auth/register` & `POST /api/v1/auth/login`
  * `GET /api/v1/auth/me`
  * `GET` / `POST` / `DELETE /api/v1/auth/favorites` — manage saved locations & farm plots
* **Connects to:** `config/security/`, `alerts/`, `notification/`, `agriculture/` (default crop/location), and `admin/` (`ROLE_ADMIN`).

---

## 9. `admin/` — Operations, Manual Triggers & System Health

* **Purpose:** Gives operators safe manual control and visibility over background jobs, database counts, and caches without restarting the app.
* **Internal Components:**
  * `service/AdminService`: Triggers `LocationSyncService` or `WeatherService` refresh on demand, reports database row counts, active SSE subscribers, circuit breaker states (`dataef`, `openmeteo`, `gemini`), and latest `LocationSyncReport`.
  * `controller/AdminController`: All endpoints require `ROLE_ADMIN` via Spring Security.
* **API Endpoints:**
  * `POST /api/v1/admin/locations/sync` — trigger live DataEF location sync
  * `POST /api/v1/admin/weather/refresh` — immediately run DataEF weather/AQI/UV sync
  * `GET /api/v1/admin/status` — returns DB counts, SSE subscriber count, circuit breaker states, and latest sync report
* **Connects to:** `location/` and `weather/` services, plus Spring Boot Actuator (`/actuator/health`).

---

## Value-Add Weather Features (Built Inside Existing Packages)

These stay strictly on-topic and reuse the existing 9 feature packages and open APIs (DataEF, Open-Meteo, ODC) without needing extra top-level packages:

| Add-On Feature | Lives Inside | Platform API URL (for Frontend) | Data Source Used | What It Provides |
| :--- | :--- | :--- | :--- | :--- |
| **Mekong / Tonle Sap Flood Risk Monitor** | `alerts/` + `map/` | `GET /api/v1/alerts/flood-risk?code={adminCode}`<br>`GET /api/v1/map/overlays?metric=flood` | Open-Meteo `/v1/flood` (`river_discharge`) + `precipitation_sum` + ODC flood-prone layers | Tracks river discharge and warns flood-prone provinces (Stung Treng, Kratie, Kampong Cham, Phnom Penh, Kandal, Prey Veng, Takeo) early. |
| **Heatwave, UV & Air Quality Health Guide** | `weather/` + `alerts/` | `GET /api/v1/weather/health-guide?code={adminCode}` | DataEF `/aqi` & `/uv` + Open-Meteo `/v1/air-quality` (`pm2_5`, `pm10`) + `apparent_temperature` | Plain-language Khmer/English health & outdoor-work advisories (heatstroke, high UV, PM2.5 mask warnings). |
| **Coastal & Fishing Safety** | `weather/` or `agriculture/` | `GET /api/v1/weather/marine?code={adminCode}` | Open-Meteo `/v1/marine` (`wave_height`) + `wind_gusts_10m` | **Safe / Caution / Dangerous** sea conditions for fishermen and coastal tourism in Sihanoukville, Kampot, Kep, and Koh Kong. |
| **Solar Drying & Outdoor Work Window** | `agriculture/` | `GET /api/v1/agriculture/drying-windows?code={adminCode}` | Cached `/v1/forecast` (`precipitation_probability`, `relative_humidity_2m`, `wind_speed_10m`, `sunrise`, `sunset`, `daylight_duration`) | Best hours to dry rice, corn, cassava, or Kampot pepper outdoors, plus safe windows for travel/construction. |
| **Drought & Historical Climate Comparison** | `analytics/` | `GET /api/v1/analytics/climate-comparison?code={adminCode}&year=2025` | Open-Meteo `/v1/archive` vs current week/month | Compares current rainfall & temperature against last year / multi-year averages to detect early droughts or late monsoons. |
| **Cambodia Weather Leaderboard & Compare** | `analytics/` | `GET /api/v1/analytics/comparison?metric=temp\|rain\|aqi\|uv`<br>`GET /api/v1/analytics/compare?codes=12,17,02` | DataEF 25-province snapshots in PostgreSQL | Ranks hottest, coolest, rainiest, and cleanest-air provinces right now, plus side-by-side comparison of 2–3 locations. |

---

## Phase 4: Commercial / Business & AI Expansion (`ai/`, `billing/`)

Add these when turning the platform into a paid SaaS product *(note: Open-Meteo requires a paid commercial plan once monetized)*:

### 10. `ai/` — Enterprise AI Weather & Farming Advisor (Spring AI 2.0 Hybrid Dual-RAG + Live SSE + Vision)
* **Purpose:** ChatGPT-style Khmer/English Multimodal AI Advisor grounded in **both** live PostgreSQL weather/AQI/UV/soil/flood data **and** unlimited Cambodia research PDFs (`MinIO` → `Ollama nomic-embed-text` 768d → `PostgreSQL pgvector`), with strict on-topic guardrails, pure Cambodian Khmer prompt polish, dynamic province & crop auto-detection (no required dropdowns), 15-minute MinIO auto-sync for the companion Python PDF scraper (`pdfwraping/`), and dynamic LLM switching (`AI_PROVIDER=gemini | openai_compatible`). See [AI_ADVISOR.md](AI_ADVISOR.md) for full details.
* **Internal Components:**
  * `config/`: `AiProperties` (`gemini-3.5-flash-lite`, `nomic-embed-text`, `ragTopK=4`, `ragSimilarityThreshold=0.55`) & `MinioProperties`.
  * `client/GeminiClient`: Spring AI `ChatClient` (joining all multi-part `Generation` results) for JSON `/ask`, direct JDK `HttpClient` Gemini `:streamGenerateContent?alt=sse` for true live token streaming on `/ask-stream`, plus OpenAI-compatible `/chat/completions` switch, protected by `"gemini"` `CircuitBreaker`.
  * `service/MinioStorageService` & `service/KnowledgeIngestionService`: Uploads/syncs PDFs via MinIO ETag dedup, extracts pages via Spring AI `PagePdfDocumentReader` with automatic Apache PDFBox `PDFTextStripper` fallback + UTF-8 `\u0000` sanitizer, chunks via `TokenTextSplitter`, and embeds into `PgVectorStore`.
  * `scheduler/KnowledgeSyncScheduler`: Runs `syncFromMinio()` every 15 min (`Asia/Phnom_Penh`).
  * `service/AiAdvisorService`: Dynamic Khmer/English province & crop auto-detection from PostgreSQL, clarifying prompt when live local weather is asked without a location, in-memory `ImageIO` photo compression (`<= 10 MB` magic-byte check → `1024px` 82% JPEG), daily plan quotas + in-flight burst guard, `<user_question>` prompt isolation, live SSE `SseEmitter` streaming on Java 21 virtual threads (`meta` → `chunk` → `done`), rule-based fallback, and conversation persistence.
  * `controller/`: `AiAdvisorController` & `KnowledgeDocumentController`.
* **API Endpoints:**
  * `POST /api/v1/ai/ask` — Text, optional crop/field photo (`JPEG/PNG/WebP <= 10 MB`), or both (`code` & `crop` optional) → complete JSON (`answer`, `modelUsed`, `sources[]`).
  * `POST /api/v1/ai/ask-stream` — Same flexible inputs → true live **SSE (`text/event-stream;charset=UTF-8`)** streaming (`event: meta` → `event: chunk` → `event: done`).
  * `GET /api/v1/ai/history` — Authenticated user's last 20 AI conversations.
  * `POST /api/v1/ai/documents`, `POST /api/v1/ai/documents/sync-minio`, `GET /api/v1/ai/documents`, `DELETE /api/v1/ai/documents/{id}` — Admin PDF knowledge base management (`ROLE_ADMIN`).

### 11. `billing/` — Subscriptions & Bakong KHQR Payments
* **Purpose:** Monetizes the platform with **Free**, **Pro / Farm**, and **Business / Agribusiness** tiers using **Bakong KHQR** (supporting dynamic `direct` and Cambodia `proxy` mode).
* **Internal Components:** `BakongProperties`, `BakongClient` (EMVCo CRC-16 KHQR generator + MD5 verification), `SubscriptionPlan`, `UserSubscription`, `PaymentTransaction`, `BillingService`, `BillingController`.
* **API Endpoints:** `GET /api/v1/billing/plans`, `GET /api/v1/billing/subscription`, `POST /api/v1/billing/checkout`, `GET /api/v1/billing/verify/{md5}`
* **When Bakong gives no answer** (its limit of 100 requests a day is reached, or it is down): a buyer can still pay. After they press "I've paid" (`verify?ask=true`), every administrator with a linked Telegram account or a confirmed email address gets a message, and the payment is first in the list on the Admin page. The plan starts when an administrator confirms the payment (`POST /api/v1/admin/payments/{id}/confirm`) or when Bakong answers later. The buyer's word alone never starts a plan.

| Feature | **FREE** (\$0) | **PRO / FARM** (\$2.99 / mo) | **BUSINESS** (\$19.99 / mo) |
| :--- | :---: | :---: | :---: |
| **Live Weather, 7-Day Forecast & Map** | Yes | Yes | Yes |
| **Basic Health, Marine & Farming Advice** | Yes | Yes | Yes |
| **Saved Locations / Farm Plots** | Up to **2** | Up to **25** | Up to **200** |
| **AI Weather, Farming & Photo Advisor (`/ai/ask`, `/ai/ask-stream`)** | **5** questions / day | **100** questions / day | **1,000** questions / day |
| **Custom Alerts & Telegram / Email Alerts** | Basic | Full (multiple plots) | Full (team-wide) |
| **Commercial API Access & Bulk Exports** | No | No | **Yes** |

*(Seeded in `src/main/resources/db/migration/V6__init_billing.sql`.)*

---

## Implementation Status (All 6 Steps + Billing Complete)

1. **Step 1 — Foundation & Cambodia Locations (`common/`, `config/`, `location/`):** ✅ Complete (`V1`, `DataCleaner`, bulk CSV `/file` + `/json` fallback, `JdbcTemplate.batchUpdate`, `CircuitBreaker`, `RateLimitFilter`).
2. **Step 2 — Real-Time Weather, Forecasts & SSE (`weather/`):** ✅ Complete (`V2`, `DataEfClient`, `OpenMeteoClient`, `WeatherScheduler`, unchanged-data dedup, `SseBroadcastService`).
3. **Step 3 — Interactive Maps & Admin Controls (`map/`, `admin/`):** ✅ Complete (DataEF GeoJSON borders + live overlays + `/api/v1/admin/*`).
4. **Step 4 — Agriculture & Farming Advisories (`agriculture/`):** ✅ Complete (`V3`, 6 seeded Cambodian crops, `Asia/Phnom_Penh` hour-aligned irrigation, spray & solar drying windows).
5. **Step 5 — Alerts, Telegram/Email Notifications & Analytics (`alerts/`, `notification/`, `analytics/`):** ✅ Complete (`V4`, `V8`, 3h cooldowns, Mekong/Tonle Sap flood risk, Telegram + SMTP Email, leaderboards & climate archive).
6. **Step 6 — Enterprise Spring AI 2.0 Hybrid Dual-RAG, Auth & Bakong KHQR Billing (`ai/`, `auth/`, `billing/`):** ✅ Complete (`V5`–`V10`, Gemini `gemini-3.5-flash-lite` text/vision + direct SSE streaming + dynamic Khmer/English province & crop auto-detect + Ollama `nomic-embed-text` + `pgvector` + MinIO 15m auto-sync PDF Knowledge Base + PDFBox fallback & UTF-8 sanitizer + HS256 JWT + Bakong KHQR, `pgvector/pgvector:pg17` Testcontainers suite passing).
