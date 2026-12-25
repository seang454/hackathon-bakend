# Open Data APIs Reference (DataEF, Open-Meteo & ODC)

Complete list of open data endpoints used by the **Cambodia Weather & Agriculture Forecast Platform**.

---

## 1. DataEF (`https://data.mef.gov.kh`)

> **Notes:**
> - No API key required.
> - DataEF blocks `curl.exe` via Cloudflare, but works with Java `RestClient` / `HttpClient`, Node `fetch`, and browsers.
> - Pace requests (bulk CSV `/file` uses 1 request per dataset; paginated `/json` fallback uses `1800ms` adaptive pacing) and retry on HTTP `429`.
> - Interactive API Docs (Swagger UI): `https://data.mef.gov.kh/api/docs`

### Catalog & Dataset Discovery (`public-datasets`)

#### 1. List & Search All Datasets

**URL:**
```text
https://data.mef.gov.kh/api/v1/public-datasets
```

This endpoint has **no path variables**—it uses **Query Parameters (`?key=value`)**:

| Query Param | Type | Required | Default / Limits | What It Is Used For |
| :--- | :--- | :--- | :--- | :--- |
| `keyword` | `string` | Optional | — | Search datasets by keyword (e.g. `?keyword=province`, `?keyword=weather`). |
| `categories` | `string` | Optional | — | Filter by category ID/slug. |
| `organizations` | `string` | Optional | — | Filter by publishing ministry/organization. |
| `data_formats` | `string` | Optional | — | Filter by format (e.g., `JSON`, `CSV`, `GEOJSON`, `PDF`). |
| `collection_id` | `string` | Optional | — | Filter datasets belonging to a specific collection (`pdc_...`). |
| `data_types` | `string` | Optional | — | Filter by dataset type. |
| `sort_by` | `string` | Optional | `MOST_RELEVANT` | Sort order of results. |
| `page` | `integer` | Optional | `1` (min `1`) | Page number to fetch. |
| `page_size` | `integer` | Optional | `20` (min `0`, max `10000`) | Number of datasets returned per page. |

**Example (search for province datasets):**
```text
https://data.mef.gov.kh/api/v1/public-datasets?keyword=province&page=1&page_size=20
```
*(Tip: Call `https://data.mef.gov.kh/api/v1/public-datasets/filter-options` to see all valid values for `categories`, `organizations`, `data_formats`, and `data_types`.)*

#### 2. Fetch a Specific Dataset (Path Variables `{id}` / `{collection_id}`)

Once you get an `id` (e.g. `pd_66a8603700604c000123e144`) from the list above, use these **Path Variables** and **Query Params**:

| Endpoint | Path Variable | Query Params | What It Is Used For |
| :--- | :--- | :--- | :--- |
| `GET /api/v1/public-datasets/{id}` | `id` *(required)* | `locale` *(optional)* | Get full metadata (title, description, columns, source) for one dataset. |
| `GET /api/v1/public-datasets/{id}/json` | `id` *(required)* | `page` *(int)*, `page_size` *(int)* | Fetch the dataset's table rows as paginated JSON. |
| `GET /api/v1/public-datasets/{id}/map-data` | `id` *(required)* | — | Fetch GeoJSON map polygons/boundaries for map datasets. |
| `GET /api/v1/public-datasets/{id}/file` | `id` *(required)* | `format`, `coverage_start`, `coverage_end`, `dataset_ids` | Download the raw file (CSV, Excel, PDF, etc.). |
| `GET /api/v1/public-datasets/{id}/realtime-api-spec` | `id` *(required)* | — | Get the API spec if the dataset has a real-time endpoint. |
| `GET /api/v1/public-datasets/{collection_id}/download-list` | `collection_id` *(required)* | `coverage_start`, `coverage_end` | List downloadable items inside a dataset collection (`pdc_...`). |

### A. Real-Time Weather, AQI & UV (25 Provinces)

> **Note:** All three are **live "right now" readings** for a province (updated roughly every 15–30 minutes by DataEF) — **not** future forecasts. For future hourly (48h) and 7-day forecasts at any village/commune, use **Open-Meteo** (Section 2).

1. **Real-time Weather:** `https://data.mef.gov.kh/api/v1/realtime-api/weather?province={Province}`
   * **What it is:** The current weather conditions right now in that province.
   * **Data returned:** `temp_c`, `temp_f`, `feelslike_c`, `heatindex_c`, `dewpoint_c`, `windchill_c`, `condition` (`text`, `icon`, `code`), `is_day`, `cloud`, `precip_mm`, `humidity`, `pressure_mb`, `vis_km`, `wind_kph`, `wind_degree`, `wind_dir`, `gust_kph`, `uv`, `last_updated`.
2. **Real-time Air Quality (AQI):** `https://data.mef.gov.kh/api/v1/realtime-api/aqi?province={Province}`
   * **What it is:** How clean or polluted the air is right now in that province (used for health warnings & AQI alerts).
   * **Data returned:** `pm2_5`, `pm10`, `co`, `no2`, `o3`, `so2`, `us_epa_index`, `gb_defra_index`.
3. **Real-time UV Index:** `https://data.mef.gov.kh/api/v1/realtime-api/uv?province={Province}`
   * **What it is:** How strong the sun's UV radiation is right now in that province (used for sun/outdoor-work safety alerts).
   * **Data returned:** `uv`, `last_updated`.

**Exact 25 `?province=` values accepted by DataEF:**

`Banteay Meanchey`, `Battambang`, `Kampong Cham`, `Kampong Chhnang`, `Kampong Speu`, `Kampong Thom`, `Kampot`, `Kandal`, `Kep`, `Koh Kong`, `Kratie`, `Mondulkiri`, `Oddar Meanchey`, `Pailin`, `Phnom Penh`, `Preah Vihear`, `Prey Veng`, `Pursat`, `Ratanakiri`, `Siem Reap`, `Sihanoukville`, `Strung Treng` *(note DataEF's spelling)*, `Svay Rieng`, `Takeo`, `Tboung Khmum`

> **How District, Commune & Village work:** DataEF's `realtime-api` only supports the **25 Provinces** (it does not accept District, Commune, or Village names). When a user selects a District, Commune, or Village:
> 1. **DataEF (Province-level "right now" reading):** Uses the location's `province_code` to show the official DataEF current weather, AQI, and UV of its **parent Province**.
> 2. **Open-Meteo (Exact local weather & forecast):** Uses that specific District, Commune, or Village's `(lat, lng)` to get **local** current-hour conditions, 48-hour & 7-day forecasts, soil moisture, and `air-quality-api` (PM2.5/PM10/UV) for that **exact spot**.

### B. 2025 Administrative Hierarchy (Bulk CSV `/file` + JSON fallback)

> **How our backend fetches these:** `DataEfLocationClient` calls `/api/v1/public-datasets/{id}/file` (1 HTTP request per dataset, ~300 ms each) and parses the CSV in memory, with automatic fallback to `/json?page=1&page_size=200` if a dataset is not CSV.

* **Provinces:** `https://data.mef.gov.kh/api/v1/public-datasets/pd_66a8603700604c000123e144/file` *(JSON fallback: `/json?page=1&page_size=200`)*
* **Districts:** `https://data.mef.gov.kh/api/v1/public-datasets/pd_66a8603800604c000123e145/file`
* **Communes:** `https://data.mef.gov.kh/api/v1/public-datasets/pd_66a8603900604c000123e146/file`
* **Villages:** `https://data.mef.gov.kh/api/v1/public-datasets/pd_66a8603a00604c000123e147/file`

### C. GeoJSON Map Boundaries (WGS 84, for Leaflet)

> **Note:** These are **static map border shapes** (not weather or real-time data) — fetch/cache them once. They are used to:
> 1. **Draw** province, district, and commune borders on Leaflet (and color them using weather/AQI data from your DB).
> 2. **Switch detail when zooming in/out** (Provinces when zoomed out → Districts/Communes when zoomed in).
> 3. **Make each area clickable** so clicking a shape reads its `code` and loads the weather/forecast for that area.

* **Province Boundaries:** `https://data.mef.gov.kh/api/v1/public-datasets/pd_66c2f42249eb6c00013c1383/map-data`
* **District Boundaries:** `https://data.mef.gov.kh/api/v1/public-datasets/pd_66c2f6a149eb6c00013c1384/map-data`
* **Commune Boundaries:** `https://data.mef.gov.kh/api/v1/public-datasets/pd_66c2f89949eb6c00013c1385/map-data`

### D. All 25 Provincial Village Coordinate Datasets (DMS Lat/Lng JSON)

> **Note:** These 25 datasets are **not** weather or forecasts — they are **static location/coordinate data** (only administrative codes, names, latitude, and longitude across province, district, commune, and village levels).
> - For **real-time weather / AQI / UV**, use **Section A** (`/api/v1/realtime-api/...`).
> - For **hourly & 7-day forecasts**, pass the `lat` & `lng` from these datasets to **Open-Meteo** (Section 2).
>
> *(Fetched automatically on first boot and monthly by `LocationScheduler` → `LocationSyncService` via `/file` bulk CSV with `/json?page=1&page_size=200` fallback, cleaned by `DataCleaner`, and batch-upserted into PostgreSQL — no local JSON files needed.)*

| Province | URL |
| :--- | :--- |
| Banteay Meanchey | `https://data.mef.gov.kh/api/v1/public-datasets/pd_66ab60f1bcc3db0001df6701/json` |
| Battambang | `https://data.mef.gov.kh/api/v1/public-datasets/pd_66ab60f2bcc3db0001df6702/json` |
| Kampong Cham | `https://data.mef.gov.kh/api/v1/public-datasets/pd_66ab60f2bcc3db0001df6703/json` |
| Kampong Chhnang | `https://data.mef.gov.kh/api/v1/public-datasets/pd_66ab60f3bcc3db0001df6704/json` |
| Kampong Speu | `https://data.mef.gov.kh/api/v1/public-datasets/pd_66ab60f4bcc3db0001df6705/json` |
| Kampong Thom | `https://data.mef.gov.kh/api/v1/public-datasets/pd_66ab60f5bcc3db0001df6706/json` |
| Kampot | `https://data.mef.gov.kh/api/v1/public-datasets/pd_66ab60f5bcc3db0001df6707/json` |
| Kandal | `https://data.mef.gov.kh/api/v1/public-datasets/pd_66ab60f6bcc3db0001df6708/json` |
| Kep | `https://data.mef.gov.kh/api/v1/public-datasets/pd_66ab60f7bcc3db0001df6709/json` |
| Koh Kong | `https://data.mef.gov.kh/api/v1/public-datasets/pd_66ab60f8bcc3db0001df670a/json` |
| Kratie | `https://data.mef.gov.kh/api/v1/public-datasets/pd_66ab60f8bcc3db0001df670b/json` |
| Mondulkiri | `https://data.mef.gov.kh/api/v1/public-datasets/pd_66ab60f9bcc3db0001df670c/json` |
| Oddar Meanchey | `https://data.mef.gov.kh/api/v1/public-datasets/pd_66ab60fabcc3db0001df670d/json` |
| Pailin | `https://data.mef.gov.kh/api/v1/public-datasets/pd_66ab60fbbcc3db0001df670e/json` |
| Phnom Penh | `https://data.mef.gov.kh/api/v1/public-datasets/pd_66ab60fbbcc3db0001df670f/json` |
| Preah Vihear | `https://data.mef.gov.kh/api/v1/public-datasets/pd_66ab60fcbcc3db0001df6710/json` |
| Prey Veng | `https://data.mef.gov.kh/api/v1/public-datasets/pd_66ab60fdbcc3db0001df6711/json` |
| Pursat | `https://data.mef.gov.kh/api/v1/public-datasets/pd_66ab60febcc3db0001df6712/json` |
| Ratanakiri | `https://data.mef.gov.kh/api/v1/public-datasets/pd_66ab60febcc3db0001df6713/json` |
| Siem Reap | `https://data.mef.gov.kh/api/v1/public-datasets/pd_66ab60ffbcc3db0001df6714/json` |
| Sihanoukville | `https://data.mef.gov.kh/api/v1/public-datasets/pd_66ab6100bcc3db0001df6715/json` |
| Stung Treng | `https://data.mef.gov.kh/api/v1/public-datasets/pd_66ab6100bcc3db0001df6716/json` |
| Svay Rieng | `https://data.mef.gov.kh/api/v1/public-datasets/pd_66ab6101bcc3db0001df6717/json` |
| Takeo | `https://data.mef.gov.kh/api/v1/public-datasets/pd_66ab6102bcc3db0001df6718/json` |
| Tboung Khmum | `https://data.mef.gov.kh/api/v1/public-datasets/pd_66ab6103bcc3db0001df6719/json` |

---

## 2. Open-Meteo (`https://*.open-meteo.com`)

> **Notes:**
> - Free for non-commercial use, no API key required.
> - Works for any Province, District, Commune, or Village using `latitude` & `longitude`.
> - **Interactive Documentation (check boxes to browse all available fields & build URLs):**
>   - Weather & Agriculture Forecast: `https://open-meteo.com/en/docs`
>   - Historical / Archive: `https://open-meteo.com/en/docs/historical-weather-api`
>   - Air Quality & UV: `https://open-meteo.com/en/docs/air-quality-api`
>   - Flood / River Discharge: `https://open-meteo.com/en/docs/flood-api`
>   - Marine / Coastal Waves: `https://open-meteo.com/en/docs/marine-weather-api`
> - **What are `lat` & `lng`?** GPS coordinates that pinpoint an exact spot on Earth:
>   - `lat` (**Latitude**): North–South position (Cambodia is roughly `9.5` to `15.5`).
>   - `lng` (**Longitude**, also written `lon`): East–West position (Cambodia is roughly `101.5` to `108.5`).
>   - *Example (Phnom Penh):* `lat = 11.5564`, `lng = 104.9282`. Open-Meteo and Leaflet use `(lat, lng)` because they don't understand Cambodian names or admin codes (`12010101`).

* **Hourly & 7-Day Weather + Agriculture (Soil Moisture, ET0, VPD & Daylight):**
  ```text
  https://api.open-meteo.com/v1/forecast?latitude={lat}&longitude={lng}&hourly=temperature_2m,apparent_temperature,relative_humidity_2m,precipitation_probability,precipitation,weather_code,wind_speed_10m,wind_gusts_10m,soil_temperature_0cm,soil_moisture_0_to_1cm,soil_moisture_3_to_9cm,vapour_pressure_deficit&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_sum,precipitation_probability_max,et0_fao_evapotranspiration,uv_index_max,sunrise,sunset,daylight_duration&timezone=Asia%2FPhnom_Penh
  ```
  *Includes `apparent_temperature` (feels-like), `wind_gusts_10m` (storm/spraying safety), `soil_moisture_3_to_9cm` & `vapour_pressure_deficit` (crop root moisture & heat stress), and `sunrise`, `sunset`, `daylight_duration`.*

* **Historical Weather / Archive API (past years for `analytics/` rainfall & temperature trends):**
  ```text
  https://archive-api.open-meteo.com/v1/archive?latitude={lat}&longitude={lng}&start_date=2025-01-01&end_date=2025-12-31&daily=temperature_2m_max,temperature_2m_min,precipitation_sum&timezone=Asia%2FPhnom_Penh
  ```

* **Flood / River Discharge API (GloFAS — useful for Mekong/Tonle Sap flood alerts):**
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

---

## 3. Open Development Cambodia — ODC (`https://data.opendevelopmentcambodia.net`)

> **Notes:**
> - Uses the CKAN Action API (no API key required for public datasets).
> - Useful for supplementary GIS layers, hydro-meteorological stations, flood-prone maps, and historical disaster/drought datasets.

* **CKAN API Root:**
  `https://data.opendevelopmentcambodia.net/api/3/action/`
* **Search Climate & Weather Datasets:**
  `https://data.opendevelopmentcambodia.net/api/3/action/package_search?q=climate+weather+cambodia`
* **Search Rainfall / Hydro-Meteorological Datasets:**
  `https://data.opendevelopmentcambodia.net/api/3/action/package_search?q=rainfall+meteorological+cambodia`
* **Search Flood / Drought / Disaster Datasets:**
  `https://data.opendevelopmentcambodia.net/api/3/action/package_search?q=flood+drought+cambodia`
* **Search Administrative / Watershed Boundary Datasets:**
  `https://data.opendevelopmentcambodia.net/api/3/action/package_search?q=boundary+cambodia`
* **Query Rows Inside a Specific ODC Dataset Table (once you have a `resource_id` from `package_search`):**
  `https://data.opendevelopmentcambodia.net/api/3/action/datastore_search?resource_id={RESOURCE_ID}&limit=100`

---

## 4. Crop numbers (table `crop_values`)

Averages, prices and the dollar rate live in one table, each with its date and source. The Crop weather page and the AI both read them there.

| Source | Gives | When | Shown at once? |
|---|---|---|---|
| [WFP food prices](https://data.humdata.org/dataset/wfp-food-prices-for-cambodia), CC BY-IGO | Wholesale market prices, 7 crops | Mondays 04:00, and at the first start | Yes, except a price that moved more than 2.5 times |
| [FAOSTAT](https://www.fao.org/faostat/en/#data/QCL), CC BY 4.0 | Average harvest of soybean, peanut and sesame | 1st of the month 04:30 | No, an administrator accepts it |
| Cambodia Agriculture Survey 2024 (PDF) | Average harvest, 12 products | Typed by an administrator | Yes |
| News and buyers | Prices paid to farmers | Typed by an administrator | Yes |
| National Bank of Cambodia | Dollar rate | Typed by an administrator | Yes |
| [SoilGrids](https://soilgrids.org), CC BY 4.0 | Topsoil pH, clay and sand per commune (`commune_soil`) | Once, in migration V26 | Yes |

FAOSTAT numbers with the flag E are estimates and are skipped: for Cambodia they are up to twice the national survey.
A source that fails changes nothing. The result of the last check is on the admin page.

---

## 5. Which API Powers Each Feature (Quick Mapping)

All external calls go through `DataEfClient` and `OpenMeteoClient` inside `features/weather/client/`. Features that only read PostgreSQL require **0 extra external API calls**.

| Feature | External API(s) Called | Already Cached / Stored in DB? |
| :--- | :--- | :--- |
| **Mekong / Tonle Sap Flood Risk Monitor** | Open-Meteo `/v1/flood` (`river_discharge`), ODC flood datasets (static) | Uses `precipitation_sum` from `/v1/forecast` |
| **Heatwave, UV & Air Quality Health Guide** | DataEF `/aqi` & `/uv`, Open-Meteo `/v1/air-quality` | Uses `apparent_temperature` from `/v1/forecast` |
| **Coastal & Fishing Safety** *(4 coastal provinces)* | Open-Meteo `/v1/marine` (`wave_height`) | Uses `wind_gusts_10m` from `/v1/forecast` |
| **Solar Drying & Outdoor Work Window** | **None (0 extra API calls)** | Reads `precipitation_probability`, `relative_humidity_2m`, `wind_speed_10m`, `sunrise`, `sunset`, `daylight_duration` from DB |
| **Drought & Historical Climate Comparison** | Open-Meteo `/v1/archive` *(cached long-term)* | Compares against current `weather_snapshots` & `/v1/forecast` |
| **Cambodia Weather Leaderboard & Compare** | **None (0 extra API calls)** | Queries `weather_snapshots`, `aqi_snapshots`, `uv_snapshots` in PostgreSQL |
