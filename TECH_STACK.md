# Tech Stack: Cambodia Weather App

Built on what the project already has: **Spring Boot 4.2, Java 21, Web MVC, `RestClient`, Thymeleaf and Lombok**.

## Recommended stack

| Purpose | Technology | Why |
| :--- | :--- | :--- |
| REST API | **Spring Web MVC** (already added) | Serves your endpoints to the frontend |
| Calling DataEF and Open-Meteo | **`RestClient`** (already added) | Confirmed working with DataEF |
| Database | **Spring Data JPA + PostgreSQL** | Repositories mean you don't hand-write SQL for everyday queries |
| Database tables | **Flyway** | Creates and versions your tables from SQL files, so it's safer than letting JPA generate them |
| Speed | **Spring Cache + Caffeine** | Keeps locations and the latest weather in memory |
| Background jobs | **`@Scheduled`** (built in) | Fetches new weather every 15–30 minutes |
| Real-time updates | **`SseEmitter`** (built into Web MVC) | Pushes new weather to the browser as soon as it arrives |
| Retrying failed calls | **`@Retryable`** (built into Spring Framework 7) | Retries automatically when DataEF returns 429 or times out, with no extra library |
| Performance | **Virtual threads** (Java 21) | One setting: `spring.threads.virtual.enabled=true`. Slow API calls stop tying up server threads |
| Input checks | **Bean Validation** | Rejects bad input such as an invalid location code |
| API docs | **springdoc-openapi** (Swagger UI) | Browser page listing every endpoint; useful while you build the frontend and for a competition demo |
| Health checks | **Actuator** | `/actuator/health` shows the app and database are running |
| Running PostgreSQL locally | **Docker Compose support** | Spring starts the PostgreSQL container automatically with the app |
| Testing | **Testcontainers** | Tests run against a real PostgreSQL |
| AI Chat & Embeddings (Hybrid RAG) | **Spring AI 2.0 (`ChatClient` + `PgVectorStore`)** | **Google Gemini (`gemini-3.5-flash-lite`)** writes & live-streams (SSE) Khmer/English text + crop photo diagnoses grounded in live weather + PDFs; **Ollama `nomic-embed-text`** (274 MB, 768 dims) embeds unlimited PDFs & search queries locally/on CPU at \$0 cost with zero rate limits |
| Object Storage | **MinIO (S3-compatible)** | Stores uploaded & Python-scraped PDFs; auto-synced into `pgvector` every 15 min via ETag |
| Less boilerplate | **Lombok** (already added) | Removes getters, setters and constructors |

## Dependencies for `build.gradle`

```gradle
dependencies {
    // Already in your project
    implementation 'org.springframework.boot:spring-boot-starter-webmvc'
    implementation 'org.springframework.boot:spring-boot-starter-restclient'
    implementation 'org.springframework.boot:spring-boot-starter-thymeleaf'
    compileOnly 'org.projectlombok:lombok'
    annotationProcessor 'org.projectlombok:lombok'

    // Add
    implementation 'org.springframework.boot:spring-boot-starter-data-jpa'
    implementation 'org.springframework.boot:spring-boot-starter-flyway'
    implementation 'org.flywaydb:flyway-database-postgresql'
    runtimeOnly 'org.postgresql:postgresql'

    implementation 'org.springframework.boot:spring-boot-starter-cache'
    implementation 'com.github.ben-manes.caffeine:caffeine'

    implementation 'org.springframework.boot:spring-boot-starter-validation'
    implementation 'org.springframework.boot:spring-boot-starter-actuator'
    implementation 'org.springframework.boot:spring-boot-starter-mail'
    implementation 'org.springframework.boot:spring-boot-starter-security'
    implementation 'org.springdoc:springdoc-openapi-starter-webmvc-ui:3.0.0'
    implementation platform('org.springframework.ai:spring-ai-bom:2.0.0')
    implementation 'org.springframework.ai:spring-ai-starter-model-google-genai'
    implementation 'org.springframework.ai:spring-ai-starter-model-ollama'
    implementation 'org.springframework.ai:spring-ai-starter-vector-store-pgvector'
    implementation 'org.springframework.ai:spring-ai-pdf-document-reader'
    implementation 'io.minio:minio:8.5.17'

    developmentOnly 'org.springframework.boot:spring-boot-docker-compose'
    testImplementation 'org.springframework.boot:spring-boot-testcontainers'
    testImplementation 'org.testcontainers:testcontainers-junit-jupiter'
    testImplementation 'org.testcontainers:testcontainers-postgresql'
}
```

## Monolith production setup

For a single-server monolith (**one Spring Boot app, one PostgreSQL database, one VPS**), keep it simple. Skip multi-server tools until you actually need to scale out.

### What to use vs. skip

| Area | Use | Skip for now |
| :--- | :--- | :--- |
| App | One Spring Boot app serving both the API and the SSE stream | Microservices, separate services |
| Database | **PostgreSQL** | Redis |
| Cache | **Caffeine** (in memory) | A shared cache across servers |
| Scheduled jobs | Plain `@Scheduled` | **ShedLock** (not needed on one server) |
| Real-time | `SseEmitter` | Redis Pub/Sub, a message broker |
| Resilience | `RestClient` connect/read timeouts + retry with `Retry-After` + built-in `CircuitBreaker` (`common/resilience/`) + `stale: true` DB fallback | Heavy external **Resilience4j** (not needed at single-server scale) |
| Security | **Spring Security (HS256 JWT + BCrypt)** for user-scoped routes, admin endpoints, and Actuator | — |
| Rate limiting | Built-in Caffeine **`RateLimitFilter`** (`120/min` general, `20/min` strict) + optional **Cloudflare** at the edge | Distributed **Bucket4j + Redis** |
| Secrets and config | Local `.env` (gitignored, imported via `spring.config.import`) + **platform environment variables** in production | HashiCorp Vault (overkill for single server) |
| Error responses | `@RestControllerAdvice` returning **`ProblemDetail`** | — |
| API versioning & CORS | `/api/v1/...` + allow only your frontend domain | — |
| Health & deploys | Actuator liveness/readiness probes + `server.shutdown=graceful` | — |
| Database maintenance | Index snapshot tables on `(province_code, fetched_at)`; clean up rows older than 90 days | — |
| Deploy | **Docker Compose** on one VPS (app + PostgreSQL + **Caddy** for HTTPS) | Kubernetes |
| CI/CD | **GitHub Actions** (test, build image, deploy) | — |
| Monitoring | Actuator + **Sentry** (free tier) + **UptimeRobot** + structured JSON logs | **Prometheus + Grafana** (add later if you want dashboards) |
| Backups | Managed PostgreSQL, or a daily `pg_dump` | — |

### Code quality & testing

| Purpose | Technology |
| :--- | :--- |
| Formatting | **Spotless** |
| Dependency updates | **Dependabot** or **Renovate** |
| Static analysis | **SonarCloud** |
| Vulnerability scanning | **OWASP Dependency-Check** or **Trivy** |
| Load testing | **k6** |

### Extra dependencies for production

```gradle
// Recommended for single-server production
implementation 'org.springframework.boot:spring-boot-starter-security'
implementation 'io.sentry:sentry-spring-boot-starter-jakarta:<version>'

// Optional — only add if you scale to multiple servers or need Prometheus dashboards
// implementation 'io.github.resilience4j:resilience4j-spring-boot3:<version for Boot 4>'
// implementation 'net.javacrumbs.shedlock:shedlock-spring:<version>'
// implementation 'net.javacrumbs.shedlock:shedlock-provider-jdbc-template:<version>'
// implementation 'com.bucket4j:bucket4j_jdk17-core:<version>'
// implementation 'io.micrometer:micrometer-registry-prometheus'
```

> **Note:** Check that each library's version supports Spring Boot 4 before adding it.

### Licensing

- **Open-Meteo:** the free plan is for non-commercial use only. Use their paid API plan if the app makes money.
- **DataEF / WeatherAPI.com:** show attribution and follow DataEF's terms of use.

## Suggested project layout (Feature + MVC)

Following your `common` / `config` / `features` package convention, with **11 feature packages** organized using MVC (`controller`, `domain` / `dto`, `repository`, `service`):

### Feature overview

See [FEATURES.md](FEATURES.md) for the full breakdown (tables, endpoints, and connections) of each feature, and [ARCHITECTURE.md](ARCHITECTURE.md) for the system and data-flow diagrams.

| Phase | Feature | Responsibility |
| :--- | :--- | :--- |
| **MVP** | `location/` | Provinces, districts, communes, villages, Khmer/English search, GPS nearest-location lookup, and automatic DataEF `/file` bulk CSV sync (with `/json` fallback) |
| **MVP** | `weather/` | Current weather, AQI, UV (DataEF), hourly/7-day forecasts & soil/rain metrics (Open-Meteo), historical snapshots, `@Scheduled` fetchers, and SSE live updates |
| **MVP** | `map/` | Simplified Province / District / Commune GeoJSON boundaries and temperature/AQI/rainfall/flood map overlay data for Leaflet |
| **MVP** | `admin/` | Manual data refresh/sync triggers, circuit breaker status, SSE count, and system health/stats endpoints (`ROLE_ADMIN`) |
| **Core / Stand-out** | `agriculture/` | Commune/village farming advisories (rice, cassava, vegetables, corn, pepper): irrigation need, 48h spraying windows, 5-day solar drying windows, flood/dry-spell risk |
| **Growth** | `alerts/` | Threshold rules (heavy rain, extreme heat, unhealthy AQI/UV, Mekong/Tonle Sap flood risk) evaluated after each scheduled fetch with 3h cooldowns |
| **Growth** | `notification/` | Delivery channels (**Telegram Bot**, **SMTP Email**) and per-user subscription preferences + delivery logs |
| **Growth** | `analytics/` | Aggregated trends (province leaderboards, side-by-side compare, Open-Meteo `/archive` historical climate comparison) |
| **Growth** | `auth/` | User accounts, HS256 JWT login, plan-limited saved favorite locations/farm plots, and admin roles |
| **AI & SaaS** | `ai/` | Google Gemini AI Weather & Farming Advisor grounded in live PostgreSQL weather/agriculture data with daily tier quotas |
| **AI & SaaS** | `billing/` | `FREE` / `PRO_FARM` / `BUSINESS` subscriptions & **Bakong KHQR** payments (`direct`, Cambodia `proxy`/relay, `test-mode`, `mock-mode`) |

### Folder structure

```
src/main/java/rupp/co/weather
├── common/
│   ├── cleaning/                DataCleaner, DataQualityReport (DMS→lat/lng, bounds, zero-padding, dedup)
│   ├── exceptions/              ApiException, GlobalExceptionHandler (ProblemDetail)
│   └── resilience/              CircuitBreaker, CircuitBreakerRegistry (dataef, openmeteo, gemini)
├── config/
│   ├── ratelimit/               Rate-limit filter/config (if enabled in-app)
│   ├── security/                SecurityConfig, JWT / admin endpoint protection
│   ├── CacheConfig.java         Caffeine cache configuration
│   ├── OpenApiConfig.java       Swagger / OpenAPI configuration
│   ├── RestClientConfig.java    RestClient beans with connect/read timeouts
│   └── SchedulingConfig.java    @Scheduled & async/virtual-thread executor config
└── features/
    ├── location/                Cambodia admin hierarchy (Province → District → Commune → Village)
    │   ├── client/              DataEfLocationClient (RestClient calls to DataEF location & coord APIs)
    │   ├── controller/          LocationController
    │   ├── domain/              Province, District, Commune, Village
    │   ├── dto/                 ProvinceDto, DistrictDto, CommuneDto, VillageDto
    │   ├── repository/          ProvinceRepository, DistrictRepository, CommuneRepository, VillageRepository
    │   ├── scheduler/           LocationScheduler (startup + monthly @Scheduled DataEF sync)
    │   └── service/             LocationService, LocationSyncService
    ├── weather/                 Current weather, AQI, UV, forecast, history & SSE
    │   ├── config/              DataEfProperties, OpenMeteoProperties
    │   ├── client/              DataEfClient, OpenMeteoClient (RestClient calls)
    │   ├── controller/          WeatherController, WeatherSseController
    │   ├── domain/              WeatherSnapshot, AqiSnapshot, UvSnapshot
    │   ├── dto/                 CurrentWeatherDto, ForecastDto, WeatherHistoryDto, DataEf/OpenMeteo DTOs
    │   ├── repository/          WeatherSnapshotRepository, AqiSnapshotRepository, UvSnapshotRepository
    │   ├── scheduler/           WeatherScheduler (@Scheduled jobs)
    │   └── service/             WeatherService, SseBroadcastService
    ├── map/                     GeoJSON boundaries & weather map overlays
    │   ├── controller/          MapController
    │   ├── dto/                 MapOverlayDto, GeoJsonFeatureDto
    │   └── service/             MapService
    ├── agriculture/             Farming & crop advisories by commune/village
    │   ├── controller/          AgricultureController
    │   ├── domain/              CropProfile, FarmingAdvisoryRule
    │   ├── dto/                 FarmingAdvisoryDto, SprayWindowDto, IrrigationAdviceDto
    │   ├── repository/          CropProfileRepository, FarmingAdvisoryRuleRepository
    │   └── service/             AgricultureAdvisoryService
    ├── alerts/                  Weather/AQI/UV/farming threshold rules & triggered alerts
    │   ├── controller/          AlertController
    │   ├── domain/              AlertRule, WeatherAlert
    │   ├── dto/                 AlertRuleDto, WeatherAlertDto
    │   ├── repository/          AlertRuleRepository, WeatherAlertRepository
    │   └── service/             AlertEvaluationService, AlertService
    ├── notification/            Telegram Bot, SMTP Email & notification delivery
    │   ├── config/              TelegramProperties, MailProperties
    │   ├── client/              TelegramBotClient
    │   ├── controller/          NotificationController
    │   ├── domain/              NotificationSubscription, NotificationLog
    │   ├── dto/                 SubscriptionRequestDto, NotificationSubscriptionDto, NotificationLogDto
    │   ├── repository/          NotificationSubscriptionRepository, NotificationLogRepository
    │   └── service/             NotificationService
    ├── analytics/               Aggregated weather/rainfall trends & comparisons
    │   ├── controller/          AnalyticsController
    │   ├── dto/                 ProvinceComparisonDto, RainfallSummaryDto, TrendDto
    │   └── service/             AnalyticsService
    ├── auth/                    User accounts, JWT login & saved favorite locations
    │   ├── controller/          AuthController
    │   ├── domain/              User, FavoriteLocation
    │   ├── dto/                 LoginRequestDto, RegisterRequestDto, AuthResponseDto
    │   ├── repository/          UserRepository, FavoriteLocationRepository
    │   └── service/             AuthService, JwtService
    ├── admin/                   Manual refresh / re-sync & operational endpoints
    │   ├── controller/          AdminController
    │   ├── dto/                 ImportStatusDto, RefreshResultDto
    │   └── service/             AdminService
    ├── ai/                      Enterprise Spring AI 2.0 Dual-RAG Advisor + PDF Knowledge Base
    │   ├── config/              AiProperties, MinioProperties
    │   ├── client/              GeminiClient (Spring AI ChatClient + openai_compatible switch)
    │   ├── controller/          AiAdvisorController, KnowledgeDocumentController
    │   ├── domain/              AiConversation, KnowledgeDocument
    │   ├── dto/                 AiAskRequestDto, AiAskResponseDto, KnowledgeDocumentDto
    │   ├── repository/          AiConversationRepository, KnowledgeDocumentRepository
    │   └── service/             AiAdvisorService, KnowledgeIngestionService, MinioStorageService
    └── billing/                 Paid tiers (FREE / PRO_FARM / BUSINESS) & Bakong KHQR
        ├── config/              BakongProperties (direct, proxy/relay, test-mode, mock-mode)
        ├── client/              BakongClient (EMVCo CRC-16 KHQR generator + MD5 verify)
        ├── controller/          BillingController
        ├── domain/              SubscriptionPlan, UserSubscription, PaymentTransaction
        ├── dto/                 PlanDto, CheckoutRequestDto, CheckoutResponseDto, SubscriptionStatusDto
        ├── repository/          SubscriptionPlanRepository, UserSubscriptionRepository, PaymentTransactionRepository
        └── service/             BillingService

src/main/resources/templates     (Views if using Thymeleaf)
├── location/                    Location explorer / search fragments
├── weather/                     Dashboard, province detail, forecast views
├── map/                         Interactive Leaflet map views
├── agriculture/                 Farmer advisory & crop dashboard views
├── alerts/                      Alert rules & history views
└── admin/                       Admin operational dashboard
```

## Frontend

- **Thymeleaf** (already set up): fine if you want one app with no CORS setup. Add **Leaflet** for maps and **Chart.js** for charts.
- **React or Vue with Vite**: better if you want a modern single-page app. Spring then only serves the JSON API, and you'd need CORS settings.
- **Either way, add a map with Leaflet** and load the DataEF province, district and commune boundary GeoJSON files. A map coloured by temperature would look good in a competition.

## External Open APIs Used

| Provider | Base URL | Auth / Key | Rate Limit / Notes | Used By |
| :--- | :--- | :--- | :--- | :--- |
| **DataEF (MEF Cambodia)** | `https://data.mef.gov.kh` | None | Pace requests (~600 ms delay) & retry on HTTP `429`; province names must match exact API strings (e.g. `Strung Treng`) | `weather/`, `location/`, `map/` |
| **Open-Meteo** | `https://api.open-meteo.com` | None (non-commercial free tier) | Batch multiple `lat`/`lng` values per request; commercial plan required if monetized | `weather/`, `agriculture/` |
| **Telegram Bot API** *(optional)* | `https://api.telegram.org` | Free Bot Token (`@BotFather`) | Standard Telegram bot limits (~30 msgs/sec) | `notification/` |

### 1. DataEF Endpoints (`https://data.mef.gov.kh`)

* **Real-time Weather (25 provinces — polled every 30 min):**
  `GET /api/v1/realtime-api/weather?province={Province}`
* **Real-time Air Quality Index (25 provinces — polled every 60 min):**
  `GET /api/v1/realtime-api/aqi?province={Province}`
* **Real-time UV Index (25 provinces — polled every 60 min):**
  `GET /api/v1/realtime-api/uv?province={Province}`
* **Administrative Hierarchy (2025 — JSON API, `page_size` max 200):**
  * Provinces: `GET /api/v1/public-datasets/pd_66a8603700604c000123e144/json`
  * Districts: `GET /api/v1/public-datasets/pd_66a8603800604c000123e145/json`
  * Communes: `GET /api/v1/public-datasets/pd_66a8603900604c000123e146/json`
  * Villages: `GET /api/v1/public-datasets/pd_66a8603a00604c000123e147/json`
* **25 Provincial Coordinate Datasets (Village-level DMS lat/lng):**
  `GET /api/v1/public-datasets/{dataset_id}/json` (`pd_66ab60f1bcc3db0001df6701` through `pd_66ab6103bcc3db0001df6719`)
* **GeoJSON Map Boundaries (WGS 84):**
  * Province Boundaries: `GET /api/v1/public-datasets/pd_66c2f42249eb6c00013c1383/map-data`
  * District Boundaries: `GET /api/v1/public-datasets/pd_66c2f6a149eb6c00013c1384/map-data`
  * Commune Boundaries: `GET /api/v1/public-datasets/pd_66c2f89949eb6c00013c1385/map-data`

### 2. Open-Meteo Endpoints (`https://*.open-meteo.com`)

* **Hourly & 7-Day Weather + Agriculture (Soil Moisture, ET0, VPD & Daylight):**
  ```text
  https://api.open-meteo.com/v1/forecast?latitude={lat}&longitude={lng}&hourly=temperature_2m,apparent_temperature,relative_humidity_2m,precipitation_probability,precipitation,weather_code,wind_speed_10m,wind_gusts_10m,soil_temperature_0cm,soil_moisture_0_to_1cm,soil_moisture_3_to_9cm,vapour_pressure_deficit&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_sum,precipitation_probability_max,et0_fao_evapotranspiration,uv_index_max,sunrise,sunset,daylight_duration&timezone=Asia%2FPhnom_Penh
  ```
* **Historical Weather / Archive API (past years for `analytics/` rainfall & temperature trends):**
  ```text
  https://archive-api.open-meteo.com/v1/archive?latitude={lat}&longitude={lng}&start_date=2025-01-01&end_date=2025-12-31&daily=temperature_2m_max,temperature_2m_min,precipitation_sum&timezone=Asia%2FPhnom_Penh
  ```
* **Flood / River Discharge API (GloFAS — Mekong/Tonle Sap flood alerts):**
  ```text
  https://flood-api.open-meteo.com/v1/flood?latitude={lat}&longitude={lng}&daily=river_discharge
  ```
* **Air Quality & UV Forecast API (CAMS — commune/village-level PM2.5/PM10/AQI/UV fallback):**
  ```text
  https://air-quality-api.open-meteo.com/v1/air-quality?latitude={lat}&longitude={lng}&hourly=pm10,pm2_5,carbon_monoxide,nitrogen_dioxide,ozone,uv_index&timezone=Asia%2FPhnom_Penh
  ```
* **Marine Weather API (coastal wave height for Sihanoukville, Kampot, Kep & Koh Kong):**
  ```text
  https://marine-api.open-meteo.com/v1/marine?latitude={lat}&longitude={lng}&hourly=wave_height
  ```

### 3. Telegram Bot API (`https://api.telegram.org`) *(Growth / `notification/`)*

* **Send Khmer/English Alert Message:**
  `POST /bot{BOT_TOKEN}/sendMessage` with `{ "chat_id": "...", "text": "..." }`

### 4. Data Returned by Each Provider

| Provider | Scope | Time | Best Used For |
| :--- | :--- | :--- | :--- |
| **DataEF** | 25 Provinces + Map Boundaries + All 16,418 Location Names | **Right Now** (current) | Official current province weather, AQI, UV, location hierarchy, and Leaflet map shapes |
| **Open-Meteo** | **Any Village / Commune / District / Province** (`lat`, `lng`) | **Next 48 Hours & Next 7 Days** | Local hourly/daily forecasts, rain probability, and agricultural soil/irrigation/spraying advice |

* **From DataEF (`https://data.mef.gov.kh`):**
  * **Current Weather (25 provinces):** `temp_c`, `temp_f`, `feelslike_c`, `heatindex_c`, `dewpoint_c`, `windchill_c`, `condition` (`text`, `icon`, `code`), `is_day`, `cloud`, `precip_mm`, `humidity`, `pressure_mb`, `vis_km`, `wind_kph`, `wind_degree`, `wind_dir`, `gust_kph`, `uv`, `last_updated`.
  * **Air Quality Index (25 provinces):** `pm2_5`, `pm10`, `co`, `no2`, `o3`, `so2`, `us_epa_index`, `gb_defra_index`.
  * **UV Index (25 provinces):** `uv`, `last_updated`.
  * **Locations & Map Shapes:** Official 2025 Provinces (25), Districts (210), Communes (1,661), Villages (14,522) with Khmer/English names and `lat`/`lng`, plus GeoJSON boundaries for Provinces, Districts, and Communes.
* **From Open-Meteo (`https://api.open-meteo.com`):**
  * **Hourly Forecast (48h, any `lat`/`lng`):** `temperature_2m`, `relative_humidity_2m`, `precipitation_probability`, `precipitation`, `weather_code`, `wind_speed_10m` (used for spraying windows), `soil_temperature_0cm`, `soil_moisture_0_to_1cm` (used for irrigation/planting).
  * **Daily Forecast (7 days, any `lat`/`lng`):** `temperature_2m_max`, `temperature_2m_min`, `precipitation_sum`, `precipitation_probability_max`, `weather_code`, `uv_index_max`, `et0_fao_evapotranspiration` (daily water loss for irrigation advice).
