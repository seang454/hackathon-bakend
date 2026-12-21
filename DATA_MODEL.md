# Data Model & Data Dictionary (`weather_db` — PostgreSQL 17 + `pgvector`)

Complete **Entity-Relationship Diagram (ERD)** and **Data Dictionary** for the **Cambodia Weather & Agriculture Platform**, matching Flyway migrations `V1`–`V10` (**22 application tables** across 6 domains + `flyway_schema_history`).

---

## 1. Entity-Relationship Diagram (ERD)

```mermaid
erDiagram
    provinces ||--o{ districts : "province_code (logical)"
    districts ||--o{ communes : "district_code (logical)"
    communes ||--o{ villages : "commune_code (logical)"
    provinces ||--o{ weather_snapshots : "province_code"
    provinces ||--o{ aqi_snapshots : "province_code"
    provinces ||--o{ uv_snapshots : "province_code"

    users ||--o{ favorite_locations : "user_id (FK CASCADE)"
    users ||--o{ user_subscriptions : "user_id (FK CASCADE)"
    users ||--o{ payment_transactions : "user_id (FK CASCADE)"
    users ||--o{ ai_conversations : "user_id"
    users ||--o{ alert_rules : "user_id"
    users ||--o{ notification_subscriptions : "user_id"
    users ||--o{ knowledge_documents : "uploaded_by"

    subscription_plans ||--o{ user_subscriptions : "plan_code (FK)"
    subscription_plans ||--o{ payment_transactions : "plan_code (FK)"

    notification_subscriptions ||--o{ notification_logs : "subscription_id"
    crop_profiles ||--o{ favorite_locations : "crop_code"
    crop_profiles ||--o{ ai_conversations : "crop_code"
    crop_profiles ||--o{ knowledge_documents : "crop_code"
    knowledge_documents ||--o{ vector_store : "metadata.document_id"

    provinces {
        varchar_2 code PK
        varchar_150 name_kh
        varchar_150 name_en
        varchar_100 weather_api_province
        double lat
        double lng
        varchar_30 coord_source
    }

    districts {
        varchar_4 code PK
        varchar_2 province_code
        varchar_150 name_kh
        varchar_150 name_en
        double lat
        double lng
    }

    communes {
        varchar_6 code PK
        varchar_2 province_code
        varchar_4 district_code
        varchar_150 name_kh
        varchar_150 name_en
    }

    villages {
        varchar_8 code PK
        varchar_2 province_code
        varchar_4 district_code
        varchar_6 commune_code
        varchar_150 name_kh
        varchar_150 name_en
    }

    weather_snapshots {
        bigserial id PK
        varchar_2 province_code
        double temp_c
        int humidity
        double precip_mm
        double wind_kph
        double uv
        timestamptz fetched_at
    }

    aqi_snapshots {
        bigserial id PK
        varchar_2 province_code
        double pm2_5
        double pm10
        int us_epa_index
        timestamptz fetched_at
    }

    uv_snapshots {
        bigserial id PK
        varchar_2 province_code
        double uv
        timestamptz fetched_at
    }

    forecast_snapshots {
        varchar_8 location_code PK
        double lat
        double lng
        text payload_json
        timestamptz fetched_at
    }

    crop_profiles {
        varchar_32 code PK
        varchar_100 name_en
        varchar_100 name_kh
        double min_temp_c
        double max_temp_c
        double max_spray_wind_kph
        double daily_water_need_mm
        double min_soil_moisture
    }

    users {
        bigserial id PK
        varchar_150 email UK
        varchar_32 phone UK
        varchar_150 full_name
        varchar_30 role
        varchar_8 preferred_lang
        varchar_64 telegram_chat_id
    }

    favorite_locations {
        bigserial id PK
        bigint user_id FK
        varchar_8 location_code
        varchar_100 label
        varchar_32 crop_code
    }

    subscription_plans {
        varchar_32 code PK
        varchar_100 name_en
        double price_usd
        int duration_days
        int max_favorite_locations
        int ai_daily_limit
        boolean api_access
    }

    user_subscriptions {
        bigserial id PK
        bigint user_id FK
        varchar_32 plan_code FK
        varchar_20 status
        timestamptz starts_at
        timestamptz expires_at
    }

    payment_transactions {
        bigserial id PK
        bigint user_id FK
        varchar_32 plan_code FK
        double amount
        varchar_8 currency
        varchar_64 md5 UK
        varchar_20 status
        timestamptz paid_at
    }

    alert_rules {
        bigserial id PK
        bigint user_id
        varchar_8 location_code
        varchar_32 metric
        double threshold
        varchar_20 severity
        boolean active
    }

    weather_alerts {
        bigserial id PK
        varchar_8 location_code
        varchar_32 metric
        double observed_value
        varchar_20 severity
        timestamptz triggered_at
        boolean active
    }

    notification_subscriptions {
        bigserial id PK
        bigint user_id
        varchar_8 location_code
        varchar_20 channel
        varchar_255 target
        varchar_8 language
        boolean active
    }

    notification_logs {
        bigserial id PK
        bigint subscription_id
        varchar_20 channel
        varchar_255 target
        varchar_20 status
        timestamptz sent_at
    }

    ai_conversations {
        bigserial id PK
        bigint user_id
        varchar_64 client_key
        varchar_8 location_code
        varchar_32 crop_code
        text question
        text answer
        varchar_64 model_used
        timestamptz created_at
    }

    knowledge_documents {
        bigserial id PK
        varchar_255 title
        varchar_255 file_name
        varchar_64 category
        varchar_32 crop_code
        varchar_128 storage_bucket
        varchar_512 storage_key
        varchar_128 storage_etag
        int page_count
        int chunk_count
        varchar_32 status
        bigint uploaded_by
    }

    vector_store {
        uuid id PK
        text content
        jsonb metadata
        vector_768 embedding
    }
```

> **Note:** Strict FK on `villages.commune_code` is intentionally omitted because Cambodia's official DataEF dataset contains 13 Phnom Penh villages referencing missing commune `120913`.

---

## 2. Domain Summary (22 Tables)

| Domain | Tables | Source / Purpose |
| :--- | :--- | :--- |
| **1. Locations (`V1`)** | `provinces`, `districts`, `communes`, `villages`, `location_sync_reports` | Cambodia 4-level gazetteer synced from DataEF bulk CSV (25 provinces, ~16,400+ places) |
| **2. Live Weather & Forecasts (`V2`)** | `weather_snapshots`, `aqi_snapshots`, `uv_snapshots`, `forecast_snapshots` | DataEF real-time weather/AQI/UV + Open-Meteo 7-day/hourly forecasts |
| **3. Agriculture (`V3`)** | `crop_profiles` | 6 seeded Cambodian crop thresholds (temperature, spray wind, water need, soil moisture) |
| **4. Alerts & Notifications (`V4`, `V8`)** | `alert_rules`, `weather_alerts`, `notification_subscriptions`, `notification_logs` | Threshold-based weather alerts + Telegram & Email delivery logs |
| **5. Auth & Users (`V5`)** | `users`, `favorite_locations` | JWT authentication (`ROLE_USER` / `ROLE_ADMIN`), Telegram Chat ID, saved farm plots |
| **6. Billing / Bakong KHQR (`V6`)** | `subscription_plans`, `user_subscriptions`, `payment_transactions` | `FREE` / `PRO_FARM` (\$2.99) / `BUSINESS` (\$19.99) plans & Bakong KHQR MD5 verification |
| **7. Spring AI Dual-RAG (`V5`, `V7`, `V9`, `V10`)** | `ai_conversations`, `knowledge_documents`, `vector_store` | Chat history & daily quota tracking, MinIO PDF registry (ETag dedup), and `pgvector` 768d HNSW embeddings |

---

## 3. Data Dictionary

### Domain 1: Locations (`V1__init_locations.sql`)

#### `provinces`
| Column | Type | Constraints | Description |
| :--- | :--- | :--- | :--- |
| `code` | `VARCHAR(2)` | `PK` | Official 2-digit Cambodia province code (`"01"`–`"25"`, e.g. `"12"` Phnom Penh) |
| `name_kh` | `VARCHAR(150)` | `NOT NULL` | Khmer name (e.g. `រាជធានីភ្នំពេញ`) |
| `name_en` | `VARCHAR(150)` | `NOT NULL` | English name (e.g. `Phnom Penh`) |
| `weather_api_province` | `VARCHAR(100)` | `NOT NULL` | Exact province query parameter used for DataEF real-time weather APIs |
| `lat` | `DOUBLE PRECISION` | Nullable | Latitude (WGS84, Cambodia bounds `9.5..15.5`) |
| `lng` | `DOUBLE PRECISION` | Nullable | Longitude (WGS84, Cambodia bounds `101.5..108.5`) |
| `coord_source` | `VARCHAR(30)` | Nullable | Coordinate origin (e.g. `DATAEF`, `CENTROID`) |

#### `districts`
| Column | Type | Constraints | Description |
| :--- | :--- | :--- | :--- |
| `code` | `VARCHAR(4)` | `PK` | 4-digit district code (e.g. `"0201"`) |
| `province_code` | `VARCHAR(2)` | `NOT NULL`, Indexed | Parent province code |
| `name_kh` | `VARCHAR(150)` | `NOT NULL` | Khmer district name |
| `name_en` | `VARCHAR(150)` | `NOT NULL`, Indexed (lower) | English district name |
| `lat` | `DOUBLE PRECISION` | Nullable | District latitude |
| `lng` | `DOUBLE PRECISION` | Nullable | District longitude |
| `coord_source` | `VARCHAR(30)` | Nullable | Coordinate origin |

#### `communes`
| Column | Type | Constraints | Description |
| :--- | :--- | :--- | :--- |
| `code` | `VARCHAR(6)` | `PK` | 6-digit commune/sangkat code |
| `province_code` | `VARCHAR(2)` | `NOT NULL`, Indexed | Parent province code |
| `district_code` | `VARCHAR(4)` | `NOT NULL`, Indexed | Parent district code |
| `name_kh` | `VARCHAR(150)` | `NOT NULL` | Khmer commune name |
| `name_en` | `VARCHAR(150)` | `NOT NULL`, Indexed (lower) | English commune name |
| `lat` | `DOUBLE PRECISION` | Nullable | Commune latitude |
| `lng` | `DOUBLE PRECISION` | Nullable | Commune longitude |
| `coord_source` | `VARCHAR(30)` | Nullable | Coordinate origin |

#### `villages`
| Column | Type | Constraints | Description |
| :--- | :--- | :--- | :--- |
| `code` | `VARCHAR(8)` | `PK` | 8-digit village code |
| `province_code` | `VARCHAR(2)` | `NOT NULL`, Indexed | Parent province code |
| `district_code` | `VARCHAR(4)` | `NOT NULL`, Indexed | Parent district code |
| `commune_code` | `VARCHAR(6)` | `NOT NULL`, Indexed | Parent commune code (logical FK) |
| `name_kh` | `VARCHAR(150)` | `NOT NULL` | Khmer village name |
| `name_en` | `VARCHAR(150)` | `NOT NULL`, Indexed (lower) | English village name |
| `lat` | `DOUBLE PRECISION` | Nullable | Village latitude |
| `lng` | `DOUBLE PRECISION` | Nullable | Village longitude |
| `coord_source` | `VARCHAR(30)` | Nullable | Coordinate origin |

#### `location_sync_reports`
| Column | Type | Constraints | Description |
| :--- | :--- | :--- | :--- |
| `id` | `BIGSERIAL` | `PK` | Report ID |
| `synced_at` | `TIMESTAMPTZ` | `NOT NULL` | Sync execution timestamp |
| `status` | `VARCHAR(30)` | `NOT NULL` | Sync status (`SUCCESS`, `FAILED`, `PARTIAL`) |
| `provinces_saved` | `INT` | `NOT NULL DEFAULT 0` | Count of provinces upserted |
| `districts_saved` | `INT` | `NOT NULL DEFAULT 0` | Count of districts upserted |
| `communes_saved` | `INT` | `NOT NULL DEFAULT 0` | Count of communes upserted |
| `villages_saved` | `INT` | `NOT NULL DEFAULT 0` | Count of villages upserted |
| `duplicates_skipped` | `INT` | `NOT NULL DEFAULT 0` | Duplicate rows cleaned |
| `out_of_bounds_rejected` | `INT` | `NOT NULL DEFAULT 0` | Invalid coordinates rejected |
| `orphan_commune_villages` | `INT` | `NOT NULL DEFAULT 0` | Villages with missing parent commune |
| `centroids_computed` | `INT` | `NOT NULL DEFAULT 0` | Missing coordinates filled via centroid |
| `duration_ms` | `BIGINT` | `NOT NULL DEFAULT 0` | Sync duration in milliseconds |
| `error_message` | `TEXT` | Nullable | Error details if sync failed |

---

### Domain 2: Live Weather & Forecasts (`V2__init_weather.sql`)

#### `weather_snapshots`
| Column | Type | Constraints | Description |
| :--- | :--- | :--- | :--- |
| `id` | `BIGSERIAL` | `PK` | Snapshot ID |
| `province_code` | `VARCHAR(2)` | `NOT NULL`, Indexed (`DESC`) | Province code (`"01"`–`"25"`) |
| `temp_c` | `DOUBLE PRECISION` | Nullable | Air temperature (°C) |
| `feelslike_c` | `DOUBLE PRECISION` | Nullable | Feels-like temperature (°C) |
| `humidity` | `INT` | Nullable | Relative humidity (%) |
| `precip_mm` | `DOUBLE PRECISION` | Nullable | Precipitation (mm) |
| `wind_kph` | `DOUBLE PRECISION` | Nullable | Wind speed (km/h) |
| `wind_dir` | `VARCHAR(16)` | Nullable | Compass wind direction (e.g. `N`, `ENE`) |
| `gust_kph` | `DOUBLE PRECISION` | Nullable | Wind gusts (km/h) |
| `pressure_mb` | `DOUBLE PRECISION` | Nullable | Atmospheric pressure (mb) |
| `vis_km` | `DOUBLE PRECISION` | Nullable | Visibility (km) |
| `cloud` | `INT` | Nullable | Cloud cover (%) |
| `uv` | `DOUBLE PRECISION` | Nullable | UV index |
| `is_day` | `BOOLEAN` | Nullable | Daytime flag |
| `condition_text` | `VARCHAR(150)` | Nullable | Weather condition label (e.g. `Partly Cloudy`) |
| `condition_icon` | `VARCHAR(255)` | Nullable | Weather icon URL/code |
| `last_updated` | `VARCHAR(64)` | Nullable | Source observation timestamp string |
| `fetched_at` | `TIMESTAMPTZ` | `NOT NULL` | Time fetched by Spring Boot scheduler |

#### `aqi_snapshots`
| Column | Type | Constraints | Description |
| :--- | :--- | :--- | :--- |
| `id` | `BIGSERIAL` | `PK` | Snapshot ID |
| `province_code` | `VARCHAR(2)` | `NOT NULL`, Indexed (`DESC`) | Province code |
| `pm2_5` | `DOUBLE PRECISION` | Nullable | Fine particulate matter PM2.5 (µg/m³) |
| `pm10` | `DOUBLE PRECISION` | Nullable | Coarse particulate matter PM10 (µg/m³) |
| `co` | `DOUBLE PRECISION` | Nullable | Carbon monoxide (µg/m³) |
| `no2` | `DOUBLE PRECISION` | Nullable | Nitrogen dioxide (µg/m³) |
| `o3` | `DOUBLE PRECISION` | Nullable | Ozone (µg/m³) |
| `so2` | `DOUBLE PRECISION` | Nullable | Sulfur dioxide (µg/m³) |
| `us_epa_index` | `INT` | Nullable | US EPA AQI category (`1`=Good .. `6`=Hazardous) |
| `gb_defra_index` | `INT` | Nullable | UK DEFRA AQI index (`1`–`10`) |
| `fetched_at` | `TIMESTAMPTZ` | `NOT NULL` | Fetch timestamp |

#### `uv_snapshots`
| Column | Type | Constraints | Description |
| :--- | :--- | :--- | :--- |
| `id` | `BIGSERIAL` | `PK` | Snapshot ID |
| `province_code` | `VARCHAR(2)` | `NOT NULL`, Indexed (`DESC`) | Province code |
| `uv` | `DOUBLE PRECISION` | Nullable | UV index value |
| `last_updated` | `VARCHAR(64)` | Nullable | Source observation timestamp |
| `fetched_at` | `TIMESTAMPTZ` | `NOT NULL` | Fetch timestamp |

#### `forecast_snapshots`
| Column | Type | Constraints | Description |
| :--- | :--- | :--- | :--- |
| `location_code` | `VARCHAR(8)` | `PK` | Admin code (`2/4/6/8` digits) |
| `lat` | `DOUBLE PRECISION` | Nullable | Forecast latitude |
| `lng` | `DOUBLE PRECISION` | Nullable | Forecast longitude |
| `payload_json` | `TEXT` | `NOT NULL` | Full Open-Meteo hourly + 7-day daily JSON (soil moisture, ET0, VPD, rain, wind) |
| `fetched_at` | `TIMESTAMPTZ` | `NOT NULL`, Indexed (`DESC`) | Cache refresh timestamp |

---

### Domain 3: Agriculture (`V3__init_agriculture.sql`)

#### `crop_profiles`
| Column | Type | Constraints | Description |
| :--- | :--- | :--- | :--- |
| `code` | `VARCHAR(32)` | `PK` | Crop code (`RICE_WET`, `RICE_DRY`, `CASSAVA`, `PEPPER`, `CORN`, `VEGETABLES`) |
| `name_en` | `VARCHAR(100)` | `NOT NULL` | English crop name |
| `name_kh` | `VARCHAR(100)` | `NOT NULL` | Khmer crop name |
| `min_temp_c` | `DOUBLE PRECISION` | `NOT NULL` | Minimum optimal temperature (°C) |
| `max_temp_c` | `DOUBLE PRECISION` | `NOT NULL` | Maximum optimal temperature (°C) |
| `max_spray_wind_kph` | `DOUBLE PRECISION` | `NOT NULL` | Max safe wind speed for pesticide/foliar spraying (km/h) |
| `daily_water_need_mm` | `DOUBLE PRECISION` | `NOT NULL` | Reference daily water requirement (mm/day) |
| `min_soil_moisture` | `DOUBLE PRECISION` | `NOT NULL` | Minimum root-zone soil moisture threshold (m³/m³) |
| `description_en` | `TEXT` | Nullable | English agronomic description |
| `description_kh` | `TEXT` | Nullable | Khmer agronomic description |

---

### Domain 4: Alerts & Notifications (`V4`, `V8`)

#### `alert_rules`
| Column | Type | Constraints | Description |
| :--- | :--- | :--- | :--- |
| `id` | `BIGSERIAL` | `PK` | Rule ID |
| `user_id` | `BIGINT` | Nullable, Indexed | Owner user ID (`NULL` for system-wide default rules) |
| `location_code` | `VARCHAR(8)` | `NOT NULL`, Indexed | Monitored Cambodia location code |
| `metric` | `VARCHAR(32)` | `NOT NULL` | Monitored metric (`TEMP_C`, `PRECIP_MM`, `UV`, `PM25`, `WIND_KPH`) |
| `threshold` | `DOUBLE PRECISION` | `NOT NULL` | Trigger threshold value |
| `severity` | `VARCHAR(20)` | `NOT NULL` | Alert level (`LOW`, `MEDIUM`, `HIGH`, `CRITICAL`) |
| `active` | `BOOLEAN` | `NOT NULL DEFAULT TRUE` | Whether rule is enabled |
| `created_at` | `TIMESTAMPTZ` | `NOT NULL` | Rule creation timestamp |

#### `weather_alerts`
| Column | Type | Constraints | Description |
| :--- | :--- | :--- | :--- |
| `id` | `BIGSERIAL` | `PK` | Triggered alert ID |
| `location_code` | `VARCHAR(8)` | `NOT NULL`, Indexed (`DESC`) | Affected location code |
| `metric` | `VARCHAR(32)` | `NOT NULL` | Triggered metric |
| `observed_value` | `DOUBLE PRECISION` | Nullable | Actual measured value |
| `threshold` | `DOUBLE PRECISION` | Nullable | Threshold that was exceeded |
| `severity` | `VARCHAR(20)` | `NOT NULL` | Alert severity |
| `message_en` | `TEXT` | `NOT NULL` | Alert message in English |
| `message_kh` | `TEXT` | `NOT NULL` | Alert message in Khmer |
| `triggered_at` | `TIMESTAMPTZ` | `NOT NULL` | Trigger timestamp |
| `active` | `BOOLEAN` | `NOT NULL DEFAULT TRUE` | Active alert flag |

#### `notification_subscriptions`
| Column | Type | Constraints | Description |
| :--- | :--- | :--- | :--- |
| `id` | `BIGSERIAL` | `PK` | Subscription ID |
| `user_id` | `BIGINT` | Nullable, Indexed | Owner user ID |
| `location_code` | `VARCHAR(8)` | `NOT NULL`, Indexed | Subscribed location code |
| `channel` | `VARCHAR(20)` | `NOT NULL` | Delivery channel (`TELEGRAM`, `EMAIL`) |
| `target` | `VARCHAR(255)` | `NOT NULL` | Telegram Chat ID or email address |
| `language` | `VARCHAR(8)` | `NOT NULL DEFAULT 'km'` | Preferred alert language (`km`, `en`) |
| `active` | `BOOLEAN` | `NOT NULL DEFAULT TRUE` | Active subscription flag |
| `created_at` | `TIMESTAMPTZ` | `NOT NULL` | Created timestamp |

#### `notification_logs`
| Column | Type | Constraints | Description |
| :--- | :--- | :--- | :--- |
| `id` | `BIGSERIAL` | `PK` | Delivery log ID |
| `subscription_id` | `BIGINT` | Nullable | Related `notification_subscriptions.id` |
| `channel` | `VARCHAR(20)` | `NOT NULL` | Channel used (`TELEGRAM`, `EMAIL`) |
| `target` | `VARCHAR(255)` | `NOT NULL` | Recipient Chat ID / email |
| `message` | `TEXT` | `NOT NULL` | Delivered message body |
| `status` | `VARCHAR(20)` | `NOT NULL` | Delivery status (`SENT`, `FAILED`, `SKIPPED`) |
| `sent_at` | `TIMESTAMPTZ` | `NOT NULL` | Attempt timestamp |
| `error_message` | `TEXT` | Nullable | Failure reason if any |

---

### Domain 5: Auth & Users (`V5__init_auth_ai.sql`)

#### `users`
| Column | Type | Constraints | Description |
| :--- | :--- | :--- | :--- |
| `id` | `BIGSERIAL` | `PK` | User ID |
| `email` | `VARCHAR(150)` | `UNIQUE`, Nullable | Login email address |
| `phone` | `VARCHAR(32)` | `UNIQUE`, Nullable | Login phone number |
| `full_name` | `VARCHAR(150)` | `NOT NULL` | User display name |
| `password_hash` | `VARCHAR(255)` | `NOT NULL` | BCrypt password hash |
| `role` | `VARCHAR(30)` | `NOT NULL DEFAULT 'ROLE_USER'` | Security role (`ROLE_USER`, `ROLE_ADMIN`) |
| `preferred_lang` | `VARCHAR(8)` | `NOT NULL DEFAULT 'km'` | UI/alert language (`km`, `en`) |
| `telegram_chat_id` | `VARCHAR(64)` | Nullable | Linked Telegram Chat ID for alerts |
| `created_at` | `TIMESTAMPTZ` | `NOT NULL` | Registration timestamp |

#### `favorite_locations`
| Column | Type | Constraints | Description |
| :--- | :--- | :--- | :--- |
| `id` | `BIGSERIAL` | `PK` | Saved location/farm plot ID |
| `user_id` | `BIGINT` | `NOT NULL`, `FK -> users(id) ON DELETE CASCADE`, Indexed | Owner user |
| `location_code` | `VARCHAR(8)` | `NOT NULL` | Cambodia location code |
| `label` | `VARCHAR(100)` | `NOT NULL` | Custom label (e.g. `"My Battambang Rice Plot"`) |
| `crop_code` | `VARCHAR(32)` | Nullable | Associated crop profile code |
| `created_at` | `TIMESTAMPTZ` | `NOT NULL` | Created timestamp |

---

### Domain 6: Billing & Bakong KHQR (`V6__init_billing.sql`)

#### `subscription_plans`
| Column | Type | Constraints | Description |
| :--- | :--- | :--- | :--- |
| `code` | `VARCHAR(32)` | `PK` | Plan code (`FREE`, `PRO_FARM`, `BUSINESS`) |
| `name_en` | `VARCHAR(100)` | `NOT NULL` | English plan name |
| `name_kh` | `VARCHAR(100)` | `NOT NULL` | Khmer plan name |
| `price_usd` | `DOUBLE PRECISION` | `NOT NULL` | Monthly price in USD (`0.00`, `2.99`, `19.99`) |
| `duration_days` | `INT` | `NOT NULL` | Validity in days (`3650`, `30`, `30`) |
| `max_favorite_locations` | `INT` | `NOT NULL` | Max saved locations (`2`, `25`, `200`) |
| `ai_daily_limit` | `INT` | `NOT NULL` | Daily AI questions + photo diagnoses (`5`, `100`, `1000`) |
| `api_access` | `BOOLEAN` | `NOT NULL DEFAULT FALSE` | API access entitlement |
| `active` | `BOOLEAN` | `NOT NULL DEFAULT TRUE` | Plan availability flag |

#### `user_subscriptions`
| Column | Type | Constraints | Description |
| :--- | :--- | :--- | :--- |
| `id` | `BIGSERIAL` | `PK` | Subscription record ID |
| `user_id` | `BIGINT` | `NOT NULL`, `FK -> users(id) ON DELETE CASCADE`, Indexed | Subscribed user |
| `plan_code` | `VARCHAR(32)` | `NOT NULL`, `FK -> subscription_plans(code)` | Active plan code |
| `status` | `VARCHAR(20)` | `NOT NULL` | Status (`ACTIVE`, `EXPIRED`, `CANCELLED`) |
| `starts_at` | `TIMESTAMPTZ` | `NOT NULL` | Start timestamp |
| `expires_at` | `TIMESTAMPTZ` | `NOT NULL` | Expiration timestamp |
| `created_at` | `TIMESTAMPTZ` | `NOT NULL` | Created timestamp |

#### `payment_transactions`
| Column | Type | Constraints | Description |
| :--- | :--- | :--- | :--- |
| `id` | `BIGSERIAL` | `PK` | Transaction ID |
| `user_id` | `BIGINT` | `NOT NULL`, `FK -> users(id) ON DELETE CASCADE`, Indexed | Paying user |
| `plan_code` | `VARCHAR(32)` | `NOT NULL`, `FK -> subscription_plans(code)` | Purchased plan |
| `amount` | `DOUBLE PRECISION` | `NOT NULL` | Charged amount |
| `currency` | `VARCHAR(8)` | `NOT NULL` | Currency (`USD` or `KHR`) |
| `khqr_string` | `TEXT` | `NOT NULL` | EMVCo Bakong KHQR payload string |
| `md5` | `VARCHAR(64)` | `NOT NULL UNIQUE` | MD5 hash of `khqr_string` used for NBC Bakong verification |
| `status` | `VARCHAR(20)` | `NOT NULL` | Payment status (`PENDING`, `PAID`, `EXPIRED`, `FAILED`) |
| `bakong_response` | `TEXT` | Nullable | Raw Bakong API verification JSON |
| `created_at` | `TIMESTAMPTZ` | `NOT NULL` | Checkout timestamp |
| `paid_at` | `TIMESTAMPTZ` | Nullable | Payment confirmation timestamp |
| `expires_at` | `TIMESTAMPTZ` | `NOT NULL` | QR expiration timestamp |

---

### Domain 7: Spring AI Dual-RAG & Knowledge Base (`V5`, `V7`, `V9`, `V10`)

#### `ai_conversations`
| Column | Type | Constraints | Description |
| :--- | :--- | :--- | :--- |
| `id` | `BIGSERIAL` | `PK` | Conversation turn ID |
| `user_id` | `BIGINT` | Nullable | Authenticated user ID (`NULL` for anonymous guests) |
| `client_key` | `VARCHAR(64)` | Nullable, Indexed (`DESC`) | Quota key (`user:<id>` or `ip:<addr>`) for daily AI limits |
| `location_code` | `VARCHAR(8)` | `NOT NULL` | Detected/selected Cambodia location code (`"KH"` for Cambodia-wide) |
| `crop_code` | `VARCHAR(32)` | Nullable | Detected/selected crop code (`NULL` for non-crop weather/AQI/flood queries) |
| `question` | `TEXT` | `NOT NULL` | User prompt (prefixed `[Image] ` when a crop/field photo was attached) |
| `answer` | `TEXT` | `NOT NULL` | Complete generated AI answer (or rule-based fallback) |
| `model_used` | `VARCHAR(64)` | `NOT NULL` | Model identifier (e.g. `gemini:gemini-3.5-flash-lite`, `gemini:gemini-3.5-flash-lite:vision`, `rule-based-fallback`) |
| `created_at` | `TIMESTAMPTZ` | `NOT NULL`, Indexed (`DESC`) | Turn timestamp |

#### `knowledge_documents`
| Column | Type | Constraints | Description |
| :--- | :--- | :--- | :--- |
| `id` | `BIGSERIAL` | `PK` | Document ID |
| `title` | `VARCHAR(255)` | `NOT NULL` | Human-readable document title shown in AI citations |
| `file_name` | `VARCHAR(255)` | `NOT NULL` | Original PDF filename |
| `category` | `VARCHAR(64)` | `NOT NULL DEFAULT 'AGRICULTURE'` | Domain category (`AGRICULTURE`, `FLOOD`, `CLIMATE`, `WEATHER`, `MARINE`) |
| `crop_code` | `VARCHAR(32)` | Nullable, Indexed | Optional associated crop code |
| `storage_bucket` | `VARCHAR(128)` | Nullable | MinIO bucket name (e.g. `weather-knowledge`) |
| `storage_key` | `VARCHAR(512)` | Nullable, Unique with `storage_bucket` | MinIO object key/path |
| `storage_etag` | `VARCHAR(128)` | Nullable | Normalized MinIO ETag for idempotent auto-sync deduplication |
| `file_size_bytes` | `BIGINT` | `NOT NULL DEFAULT 0` | Original PDF size in bytes |
| `page_count` | `INT` | `NOT NULL DEFAULT 0` | Total extracted PDF pages |
| `chunk_count` | `INT` | `NOT NULL DEFAULT 0` | Number of text chunks indexed in `vector_store` |
| `status` | `VARCHAR(32)` | `NOT NULL DEFAULT 'INDEXED'` | Ingestion status (`INDEXED`, `FAILED`) |
| `uploaded_by` | `BIGINT` | Nullable | Admin `users.id` (`NULL` when synced automatically from MinIO) |
| `uploaded_at` | `TIMESTAMPTZ` | `NOT NULL DEFAULT NOW()` | Upload / sync timestamp |

#### `vector_store` (Spring AI `PgVectorStore`)
| Column | Type | Constraints | Description |
| :--- | :--- | :--- | :--- |
| `id` | `UUID` | `PK DEFAULT uuid_generate_v4()` | Vector chunk UUID |
| `content` | `TEXT` | Nullable | Extracted & UTF-8 sanitized PDF paragraph chunk |
| `metadata` | `JSONB` | Nullable, `GIN` Indexed | Chunk metadata (`document_id`, `title`, `file_name`, `category`, `crop_code`, `page_number`) |
| `embedding` | `vector(768)` | `HNSW (vector_cosine_ops)` Indexed | 768-dimension semantic vector from local Ollama `nomic-embed-text` |

---

## 4. PostgreSQL Extensions & Key Performance Indexes

- **Extensions (`V9`):** `vector` (`pgvector`), `hstore`, `uuid-ossp`.
- **Vector Semantic Search:** `idx_vector_store_embedding_hnsw` (`HNSW` cosine distance) — searches 100,000+ PDF chunks in ~5–15 ms.
- **Metadata Filtering:** `idx_vector_store_metadata_gin` (`GIN` on `JSONB`) — fast filtering/deletion by `document_id`, `category`, or `crop_code`.
- **Idempotent MinIO Sync:** `uq_knowledge_documents_bucket_key` (`UNIQUE` partial index on `(storage_bucket, storage_key)`) + `storage_etag` ensures unchanged PDFs are never re-embedded.
- **Time-Series Snapshots:** Composite `(province_code, fetched_at DESC)` indexes on `weather_snapshots`, `aqi_snapshots`, and `uv_snapshots`.
- **AI Quota Counting:** `idx_ai_conv_client_created` on `(client_key, created_at DESC)` for fast daily limit checks.
