# Feature Architecture: Cambodia Weather & Agriculture Platform

Detailed technical specification for the **9 features** under `src/main/java/rupp/co/weather/features/` (see [TECH_STACK.md](TECH_STACK.md) for the tech stack and folder layout).

---

## Quick Map: Where Each Responsibility Lives

| Feature | External APIs Used? | Scheduled Jobs? | Main Database Tables |
| :--- | :--- | :--- | :--- |
| **`location/`** | Optional monthly DataEF sync (primary source: `cambodia-locations.json`) | Startup (if empty) + optional monthly | `provinces`, `districts`, `communes`, `villages` |
| **`weather/`** | **Yes** — DataEF (`/weather`, `/aqi`, `/uv`) & Open-Meteo | **Yes** — 30m, 60m, 2h, daily cleanup | `weather_snapshots`, `aqi_snapshots`, `uv_snapshots`, `forecast_snapshots` |
| **`map/`** | Optional one-time DataEF GeoJSON download | No | `geo_boundaries` (or cached GeoJSON files) |
| **`agriculture/`** | No (reads `weather/` & `location/`) | No | `crop_profiles`, `farming_advisory_rules` |
| **`alerts/`** | No (evaluated after `weather/` syncs) | Triggered by `weather/` scheduler | `alert_rules`, `weather_alerts` |
| **`notification/`** | **Yes** — Telegram Bot API & Web Push | Async/event-driven from `alerts/` | `notification_subscriptions`, `notification_logs` |
| **`analytics/`** | No (queries `weather/` snapshots) | No (optional nightly summary) | Reads `weather_snapshots`, `aqi_snapshots`, `uv_snapshots` |
| **`auth/`** | No | No | `users`, `favorite_locations` |
| **`admin/`** | No (orchestrates `location/` & `weather/`) | No | Reads all tables / job metadata |

---

## 1. `location/` — Cambodia Admin Hierarchy & Search

* **Purpose:** Single source of truth for Cambodia's 2025 administrative hierarchy (`Province` → `District` → `Commune` → `Village`) with bilingual Khmer/English names and decimal coordinates.
* **Internal Components:**
  * `domain/`: `Province`, `District`, `Commune`, `Village` (with `code`, `nameKh`, `nameEn`, `lat`, `lng`, `coordSource`, and `weatherApiProvince` on `Province`).
  * `repository/`: Spring Data JPA repositories with indexed lookups by parent code and case-insensitive Khmer/English search.
  * `service/LocationImportService`: Reads `src/main/resources/data/cambodia-locations.json` on startup if `provinces` is empty, bulk-inserts all 16,418 records, and warms the Caffeine cache.
  * `service/LocationService`: Serves hierarchy dropdowns, search, and Haversine nearest-location lookup from Caffeine cache.
  * `controller/LocationController`: Public REST endpoints.
* **Data Flow:**
  1. App starts → `LocationImportService` checks if `provinces` table is empty → imports JSON (25 provinces, 210 districts, 1,661 communes, 14,522 villages).
  2. Browser/mobile requests are served from Caffeine in < 1 ms without hitting PostgreSQL.
* **API Endpoints:**
  * `GET /api/v1/locations/provinces` — all 25 provinces
  * `GET /api/v1/locations/provinces/{provinceCode}/districts` — districts in a province
  * `GET /api/v1/locations/districts/{districtCode}/communes` — communes in a district
  * `GET /api/v1/locations/communes/{communeCode}/villages` — villages in a commune
  * `GET /api/v1/locations/search?q={text}&limit=20` — searches Khmer & English names across all levels
  * `GET /api/v1/locations/nearest?lat={lat}&lng={lng}` — returns nearest village/commune/district/province from GPS
* **Connects to:** Every other feature (`weather`, `map`, `agriculture`, `alerts`, `analytics`, `auth`) resolves codes and coordinates through `LocationService`.

---

## 2. `weather/` — Real-Time External Fetching, Forecasts, History & SSE

* **Purpose:** The **only** feature that fetches weather data from **DataEF** and **Open-Meteo**. It stores snapshots in PostgreSQL, keeps latest data in Caffeine, streams live updates via SSE, and notifies `alerts/`.
* **Internal Components:**
  * `config/`: `DataEfProperties` & `OpenMeteoProperties` (base URLs, timeouts, delay between requests).
  * `client/DataEfClient`: Uses `RestClient` (with 5s connect / 10s read timeout and `@Retryable` for HTTP 429/5xx) to call:
    * `GET /api/v1/realtime-api/weather?province={weatherApiProvince}`
    * `GET /api/v1/realtime-api/aqi?province={weatherApiProvince}`
    * `GET /api/v1/realtime-api/uv?province={weatherApiProvince}`
  * `client/OpenMeteoClient`: Uses `RestClient` to fetch hourly & 7-day forecasts + agricultural variables (`soil_temperature_0cm`, `soil_moisture_0_to_1cm`, `et0_fao_evapotranspiration`, `precipitation_probability`, `wind_speed_10m`).
  * `scheduler/WeatherScheduler`: Runs `@Scheduled` jobs (`zone = "Asia/Phnom_Penh"`), looping sequentially through the 25 provinces with a ~600 ms delay between calls to avoid DataEF rate limits:
    * **Every 30 min (`0 */30 * * * *`):** Fetch DataEF current weather (25 calls) → save `weather_snapshots` → update cache → push SSE → trigger `alerts/`.
    * **Every 60 min (`0 5 * * * *`):** Fetch DataEF AQI (25 calls) → save `aqi_snapshots`.
    * **Every 60 min (`0 10 * * * *`):** Fetch DataEF UV (25 calls) → save `uv_snapshots`.
    * **Every 2 hours (`0 15 */2 * * *`):** Batch-fetch Open-Meteo forecasts for 25 provinces + 210 districts → save `forecast_snapshots`.
    * **Daily at 02:00 (`0 0 2 * * *`):** Delete snapshot rows older than 90 days.
  * `service/WeatherService`: Serves current weather, forecasts (fetches Open-Meteo on-demand for commune/village codes and caches in Caffeine for 30 min), and historical series. Falls back to the last saved PostgreSQL snapshot if an external API is down.
  * `service/SseBroadcastService` & `controller/WeatherSseController`: Manages `SseEmitter` connections and pushes updates to browsers in real time.
* **Database Tables:**
  * `weather_snapshots` (`id`, `province_code`, `temp_c`, `feelslike_c`, `humidity`, `precip_mm`, `wind_kph`, `wind_dir`, `pressure_mb`, `condition_text`, `condition_icon`, `last_updated`, `fetched_at`) — indexed on `(province_code, fetched_at)`.
  * `aqi_snapshots` (`id`, `province_code`, `pm2_5`, `pm10`, `co`, `no2`, `o3`, `so2`, `us_epa_index`, `fetched_at`).
  * `uv_snapshots` (`id`, `province_code`, `uv`, `fetched_at`).
  * `forecast_snapshots` (`id`, `location_code`, `payload_json`, `fetched_at`).
* **API Endpoints:**
  * `GET /api/v1/weather/current?code={adminCode}` — current province weather + AQI + UV (and local condition)
  * `GET /api/v1/weather/forecast?code={adminCode}` — hourly (48h) + daily (7-day) forecast for any province, district, commune, or village
  * `GET /api/v1/weather/history?provinceCode={code}&days=7` — time-series from `weather_snapshots`
  * `GET /api/v1/weather/stream` — SSE endpoint (`text/event-stream`) pushing live updates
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
  * `GET /api/v1/agriculture/advisory?code={communeOrVillageCode}&crop={cropCode}` — full 7-day farming advisory
  * `GET /api/v1/agriculture/spray-window?code={code}` — hourly safe/unsafe spraying schedule for the next 48h
  * `GET /api/v1/agriculture/irrigation?code={code}&crop={cropCode}` — water balance & irrigation recommendation
* **Connects to:** `location/` (commune/village coordinates) and `weather/` (Open-Meteo forecast & soil data).

---

## 5. `alerts/` — Weather, AQI & Farming Threshold Rules

* **Purpose:** Automatically detects hazardous weather or farming conditions and records active alerts.
* **Internal Components:**
  * `domain/AlertRule`: Configurable rule (`metric`: `TEMP_C`, `RAIN_MM`, `WIND_KPH`, `AQI`, `UV`, `FLOOD_RISK`, `DRY_SPELL`; `operator`: `GT`, `LT`; `threshold`; `severity`: `INFO`, `WARNING`, `CRITICAL`; `locationCode`; `cropCode`; `ownerId` nullable for global system rules).
  * `domain/WeatherAlert`: Triggered alert instances (`ruleId`, `locationCode`, `messageKh`, `messageEn`, `severity`, `triggeredAt`, `expiresAt`, `active`).
  * `service/AlertEvaluationService`: Called by `WeatherScheduler` right after new snapshots/forecasts are saved; evaluates rules, deduplicates active alerts (so the same alert isn't fired repeatedly every 30 min), and dispatches new alerts to `NotificationService`.
  * `controller/AlertController`: Public read of active alerts + authenticated CRUD for custom rules.
* **API Endpoints:**
  * `GET /api/v1/alerts/active?code={adminCode}` — currently active public alerts
  * `GET /api/v1/alerts/history?code={adminCode}&days=7` — recent past alerts
  * `POST /api/v1/alerts/rules` / `DELETE /api/v1/alerts/rules/{id}` — manage custom user alert rules (authenticated)
* **Connects to:** `weather/` (triggered on sync), `agriculture/` (crop risk rules), `notification/` (sends alerts), `auth/` (user-owned rules).

---

## 6. `notification/` — Web Push, Telegram Bot & Delivery Logs

* **Purpose:** Sends triggered alerts to users via **Telegram** (widely used in Cambodia), **Web Push** (browser/PWA notifications), and in-app feeds.
* **Internal Components:**
  * `config/`: `TelegramProperties` (bot token, webhook/API URL) & `WebPushProperties` (VAPID keys).
  * `client/TelegramBotClient` & `client/WebPushClient`: Deliver messages using `RestClient` / Web Push library.
  * `domain/NotificationSubscription`: Stores `userId`, `channel` (`TELEGRAM`, `WEB_PUSH`), `target` (Telegram `chatId` or push endpoint/keys), `locationCode`, `language` (`km`/`en`), `enabled`.
  * `domain/NotificationLog`: Tracks `alertId`, `subscriptionId`, `status` (`SENT`, `FAILED`), `sentAt`, `errorMessage` (prevents duplicate sends).
  * `service/NotificationService`: Matches triggered `WeatherAlert`s to subscriptions by `locationCode`, formats the message in Khmer or English, sends asynchronously on virtual threads, and logs the result.
  * `controller/NotificationController`: Subscription management & delivery history.
* **API Endpoints:**
  * `POST /api/v1/notifications/subscribe` — register Web Push subscription or link Telegram `chatId`
  * `DELETE /api/v1/notifications/unsubscribe/{id}` — disable/remove subscription
  * `GET /api/v1/notifications/history` — user's delivered notifications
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
  * `service/AdminService`: Triggers `LocationImportService` or `WeatherScheduler` methods on demand, inspects last-run timestamps/errors, and reports database row counts + Caffeine cache hit stats.
  * `controller/AdminController`: All endpoints require `ROLE_ADMIN` via Spring Security.
* **API Endpoints:**
  * `POST /api/v1/admin/locations/reimport` — reload location hierarchy from JSON/DataEF
  * `POST /api/v1/admin/weather/refresh` — immediately run DataEF weather/AQI/UV sync
  * `GET /api/v1/admin/status` — returns DB counts, last sync timestamps, and cache metrics
* **Connects to:** `location/` and `weather/` services, plus Spring Boot Actuator (`/actuator/health`).

---

## Recommended Build Order

1. **MVP:** `location/` → `weather/` → `map/` → `admin/`
2. **Stand-out differentiator:** `agriculture/`
3. **Growth & engagement:** `auth/` → `alerts/` → `notification/` → `analytics/`
