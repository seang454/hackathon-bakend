CREATE TABLE weather_snapshots (
    id BIGSERIAL PRIMARY KEY,
    province_code VARCHAR(2) NOT NULL,
    temp_c DOUBLE PRECISION,
    feelslike_c DOUBLE PRECISION,
    humidity INT,
    precip_mm DOUBLE PRECISION,
    wind_kph DOUBLE PRECISION,
    wind_dir VARCHAR(16),
    gust_kph DOUBLE PRECISION,
    pressure_mb DOUBLE PRECISION,
    vis_km DOUBLE PRECISION,
    cloud INT,
    uv DOUBLE PRECISION,
    is_day BOOLEAN,
    condition_text VARCHAR(150),
    condition_icon VARCHAR(255),
    last_updated VARCHAR(64),
    fetched_at TIMESTAMPTZ NOT NULL
);

CREATE TABLE aqi_snapshots (
    id BIGSERIAL PRIMARY KEY,
    province_code VARCHAR(2) NOT NULL,
    pm2_5 DOUBLE PRECISION,
    pm10 DOUBLE PRECISION,
    co DOUBLE PRECISION,
    no2 DOUBLE PRECISION,
    o3 DOUBLE PRECISION,
    so2 DOUBLE PRECISION,
    us_epa_index INT,
    gb_defra_index INT,
    fetched_at TIMESTAMPTZ NOT NULL
);

CREATE TABLE uv_snapshots (
    id BIGSERIAL PRIMARY KEY,
    province_code VARCHAR(2) NOT NULL,
    uv DOUBLE PRECISION,
    last_updated VARCHAR(64),
    fetched_at TIMESTAMPTZ NOT NULL
);

CREATE TABLE forecast_snapshots (
    location_code VARCHAR(8) PRIMARY KEY,
    lat DOUBLE PRECISION,
    lng DOUBLE PRECISION,
    payload_json TEXT NOT NULL,
    fetched_at TIMESTAMPTZ NOT NULL
);

CREATE INDEX idx_weather_snapshots_prov_time ON weather_snapshots(province_code, fetched_at DESC);
CREATE INDEX idx_aqi_snapshots_prov_time ON aqi_snapshots(province_code, fetched_at DESC);
CREATE INDEX idx_uv_snapshots_prov_time ON uv_snapshots(province_code, fetched_at DESC);
CREATE INDEX idx_forecast_snapshots_fetched ON forecast_snapshots(fetched_at DESC);
