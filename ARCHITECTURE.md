# Application Architecture & Data Flow

End-to-end diagrams showing how the **Cambodia Weather & Agriculture Platform** works (see [TECH_STACK.md](TECH_STACK.md), [FEATURES.md](FEATURES.md), [DATA_MODEL.md](DATA_MODEL.md), and [AI_ADVISOR.md](AI_ADVISOR.md) for stack, feature, database, and AI details).

## 1. Overall System Architecture

```mermaid
flowchart TB
    subgraph Client["Frontend (Browser / Mobile / PWA)"]
        UI["UI + Leaflet Map + Chart.js"]
        SSE_C["Live SSE Listener"]
    end

    subgraph Spring["Spring Boot Monolith (rupp.co.weather)"]
        SEC["config/security + Rate Limit"]

        subgraph MVP["Core Features"]
            LOC["location/<br/>Provinces, Districts, Communes, Villages"]
            WEA["weather/<br/>Current, Forecast, History, SSE"]
            MAP["map/<br/>GeoJSON Boundaries & Overlays"]
            AGR["agriculture/<br/>Irrigation, Spray Window, Crop Advice"]
            ADM["admin/<br/>Manual Sync & Status"]
        end

        subgraph Growth["Growth, AI & Billing"]
            AUTH["auth/<br/>Users, JWT, Farm Plots"]
            ALE["alerts/<br/>Threshold Rules & Flood Risk"]
            NOT["notification/<br/>Telegram Bot & SMTP Email"]
            ANA["analytics/<br/>Leaderboards & Archive"]
            AI["ai/<br/>Spring AI 2.0 Dual-RAG + PDF KB"]
            BIL["billing/<br/>Bakong KHQR Subscriptions"]
        end

        CB["common/resilience/<br/>CircuitBreaker (dataef, openmeteo, gemini)"]
        CACHE[("Caffeine Cache<br/>6h Static + 30m Volatile")]
    end

    DB[("PostgreSQL 17 + pgvector<br/>Flyway V1–V10")]
    MINIO[("MinIO S3 Storage<br/>PDF Knowledge Docs (15m Auto-Sync)")]
    OLL["Ollama (nomic-embed-text)<br/>768d Local/CPU Embeddings"]

    subgraph Ext["External APIs"]
        DAEF["DataEF API<br/>Bulk CSV /file + Weather, AQI, UV"]
        OM["Open-Meteo API<br/>Forecast, Flood, Marine, Archive"]
        GEM["Google Gemini API"]
        BAK["Bakong KHQR (Direct / Relay)"]
        TG["Telegram Bot / SMTP Email"]
    end

    UI -->|REST API /api/v1/...| SEC
    SSE_C <-->|Server-Sent Events| WEA
    SEC --> MVP
    SEC --> Growth

    LOC <--> CACHE
    WEA <--> CACHE
    WEA <--> DB
    LOC --> DB
    ALE --> DB
    AUTH --> DB
    ANA --> DB
    AI --> DB
    AI --> MINIO
    AI --> OLL
    BIL --> DB
    AGR --> LOC
    AGR --> WEA
    MAP --> LOC
    MAP --> WEA

    WEA --> CB
    AI --> CB
    CB -->|"@Scheduled (30m/60m)"| DAEF
    CB -->|"@Scheduled (2h) + On-Demand"| OM
    CB -->|"Grounded Q&A"| GEM
    BIL -->|"KHQR MD5 Verify"| BAK
    ALE -->|New Alert| NOT
    NOT --> TG
```

---

## 2. Background Sync, Live SSE & Alert Flow (`@Scheduled`)

```mermaid
sequenceDiagram
    participant SCH as WeatherScheduler (@Scheduled)
    participant EF as DataEF API (25 Provinces)
    participant OM as Open-Meteo API (lat, lng)
    participant DB as PostgreSQL
    participant C as Caffeine Cache
    participant SSE as Browser (SSE)
    participant AL as alerts/ + notification/

    Note over SCH,EF: Every 30 min (Weather) / 60 min (AQI, UV) — 1800ms adaptive pacing between provinces
    SCH->>EF: GET /realtime-api/weather?province=...
    EF-->>SCH: Current temp, humidity, rain, wind, condition
    SCH->>DB: Save row to weather_snapshots (skips unchanged rows)
    SCH->>C: Update latest province weather
    SCH->>SSE: Push live update to open browsers
    SCH->>AL: Evaluate alert rules (heat, heavy rain, AQI — 3h cooldown)
    AL-->>TG: Send Khmer/English alert via Telegram / SMTP Email

    Note over SCH,OM: Every 2 hours (25 Provinces; Districts/Communes/Villages on-demand)
    SCH->>OM: GET /v1/forecast (hourly + 7-day + soil_moisture + ET0)
    OM-->>SCH: Forecast & agricultural JSON
    SCH->>DB: Save forecast_snapshots
    SCH->>C: Refresh forecast cache
```

---

## 3. User Request Flow (General User & Farmer)

```mermaid
sequenceDiagram
    participant U as User / Farmer
    participant LOC as location/
    participant WEA as weather/
    participant MAP as map/
    participant AGR as agriculture/

    U->>LOC: Pick Province → District → Commune → Village (or GPS)
    LOC-->>U: Location details + (lat, lng)

    par Load Weather, Map & Farming Advice
        U->>WEA: GET /api/v1/weather/current/{code}
        WEA-->>U: Latest province weather, AQI, UV (from Cache/DB)
    and
        U->>WEA: GET /api/v1/weather/forecast/{code}
        WEA-->>U: 48h hourly + 7-day forecast for exact (lat, lng)
    and
        U->>MAP: GET /api/v1/map/boundaries/commune + overlays
        MAP-->>U: GeoJSON polygons + color-coded temp/rain/AQI/flood
    and
        U->>AGR: GET /api/v1/agriculture/advisory/{code}?crop=RICE_WET
        AGR-->>U: Irrigation advice, 48h spray windows & 5-day drying windows
    end
```

---

## 4. How DataEF & Open-Meteo Work Together Without Conflicts

Think of **DataEF** and **Open-Meteo** as having **two completely different jobs**. Because they never do the same job, never write to the same database table, and never appear in the same UI card, their numbers **never overwrite or conflict with each other**.

```mermaid
flowchart LR
    subgraph L1["Lane 1: What is happening RIGHT NOW (Province)"]
        EF["DataEF API<br/>(25 Provinces)"] --> T1[("DataEF Tables<br/>weather_snapshots<br/>aqi_snapshots<br/>uv_snapshots")] --> UI1["UI Card: Right Now<br/>Province Temp, AQI, UV<br/>Label: Source = DataEF"]
    end

    subgraph L2["Lane 2: What will happen NEXT + FARMING (Village / Commune)"]
        OM["Open-Meteo API<br/>(Any Village lat/lng)"] --> T2[("Open-Meteo Table<br/>forecast_snapshots")] --> UI2["UI Card: Forecast & Farming<br/>48h / 7-Day Rain, Soil, Spray Window<br/>Label: Source = Open-Meteo"]
    end

    L1 -. "If DataEF is down,<br/>show last saved DataEF row" .- T1
    L2 -. "If Open-Meteo is down,<br/>show last saved forecast" .- T2
```

### Why There Is Never a Conflict (In Plain Terms)

| Question | DataEF's Job | Open-Meteo's Job |
| :--- | :--- | :--- |
| **What does it answer?** | *"What is the weather, AQI, and UV **right now** in this province?"* | *"What will the weather and soil be like **over the next 7 days** at this village?"* |
| **Where is it stored?** | `weather_snapshots`, `aqi_snapshots`, `uv_snapshots` (by `province_code`) | `forecast_snapshots` (by `location_code` + `lat/lng`) |
| **Where is it shown?** | **"Right Now (Province)"** card | **"7-Day Forecast & Farming Advice"** cards |

### Example: Why Different Numbers Are Still 100% Consistent
If a user in **Sangkat Tonle Basak (Phnom Penh)** opens the app:
- **Right Now (Phnom Penh Province — Source: DataEF):** `31.9°C`, AQI `Good`, UV `7`
- **Next 7 Days & Farming (Tonle Basak — Source: Open-Meteo):** `31.2°C` at 2:00 PM, `10%` rain chance, safe to spray fertilizer after 4:00 PM

Because both cards clearly show **where** the data is for (*Province* vs *Commune/Village*) and **who** provided it (*DataEF* vs *Open-Meteo*), the user never gets confused—and if one API goes offline, the backend simply shows the **last saved data** from that same lane's table with a `"Last updated"` timestamp.

---

## 5. How Real-Time + Hourly Updates Work Together (Timeline)

This diagram shows what happens **when a user opens the app** and **while they keep the page open**:

```mermaid
sequenceDiagram
    actor User as User / Farmer (Browser)
    participant API as Spring Boot API + SSE
    participant Cache as Caffeine Cache + PostgreSQL
    participant EF as DataEF API (Real-time)
    participant OM as Open-Meteo API (Hourly & 7-Day)

    Note over API,Cache: Background jobs keep Cache & DB warm
    loop Every 30 min (DataEF)
        API->>EF: Fetch current weather, AQI, UV (25 provinces)
        EF-->>API: Latest readings
        API->>Cache: Save to PostgreSQL + update Caffeine
    end
    loop Every 2 hours (Open-Meteo)
        API->>OM: Batch fetch 48h hourly + 7-day + soil data
        OM-->>API: Hourly & daily forecast
        API->>Cache: Save to PostgreSQL + update Caffeine
    end

    Note over User,API: 1. User opens app & picks a village/commune
    User->>API: GET current + hourly/7-day forecast
    API->>Cache: Read DataEF current (province)
    alt Village/Commune forecast in Cache?
        Cache-->>API: Hit! Instant (< 5 ms)
    else Not cached yet
        API->>OM: Fetch 48h hourly + 7-day for village (lat, lng)
        OM-->>API: Hourly + daily + soil data
        API->>Cache: Store in Caffeine (30 min TTL)
    end
    API-->>User: Combined view: Right Now (DataEF) + Hourly/7-Day & Farming (Open-Meteo)

    Note over User,API: 2. User stays on the page (Live Real-Time Updates)
    User->>API: Connect to SSE (/api/v1/weather/stream)
    Note over API,EF: 30 minutes later, DataEF job runs again
    API->>EF: Fetch fresh current weather
    EF-->>API: Updated reading (e.g. 32.4°C)
    API->>Cache: Save snapshot + update Cache
    API-->>User: SSE pushes new "Right Now" card live (no page refresh!)
```
