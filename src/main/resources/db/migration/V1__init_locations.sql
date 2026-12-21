CREATE TABLE provinces (
    code VARCHAR(2) PRIMARY KEY,
    name_kh VARCHAR(150) NOT NULL,
    name_en VARCHAR(150) NOT NULL,
    weather_api_province VARCHAR(100) NOT NULL,
    lat DOUBLE PRECISION,
    lng DOUBLE PRECISION,
    coord_source VARCHAR(30)
);

CREATE TABLE districts (
    code VARCHAR(4) PRIMARY KEY,
    province_code VARCHAR(2) NOT NULL,
    name_kh VARCHAR(150) NOT NULL,
    name_en VARCHAR(150) NOT NULL,
    lat DOUBLE PRECISION,
    lng DOUBLE PRECISION,
    coord_source VARCHAR(30)
);

CREATE TABLE communes (
    code VARCHAR(6) PRIMARY KEY,
    province_code VARCHAR(2) NOT NULL,
    district_code VARCHAR(4) NOT NULL,
    name_kh VARCHAR(150) NOT NULL,
    name_en VARCHAR(150) NOT NULL,
    lat DOUBLE PRECISION,
    lng DOUBLE PRECISION,
    coord_source VARCHAR(30)
);

-- Omit strict FK on commune_code because DataEF contains 13 Phnom Penh villages referencing missing commune 120913
CREATE TABLE villages (
    code VARCHAR(8) PRIMARY KEY,
    province_code VARCHAR(2) NOT NULL,
    district_code VARCHAR(4) NOT NULL,
    commune_code VARCHAR(6) NOT NULL,
    name_kh VARCHAR(150) NOT NULL,
    name_en VARCHAR(150) NOT NULL,
    lat DOUBLE PRECISION,
    lng DOUBLE PRECISION,
    coord_source VARCHAR(30)
);

CREATE TABLE location_sync_reports (
    id BIGSERIAL PRIMARY KEY,
    synced_at TIMESTAMPTZ NOT NULL,
    status VARCHAR(30) NOT NULL,
    provinces_saved INT NOT NULL DEFAULT 0,
    districts_saved INT NOT NULL DEFAULT 0,
    communes_saved INT NOT NULL DEFAULT 0,
    villages_saved INT NOT NULL DEFAULT 0,
    duplicates_skipped INT NOT NULL DEFAULT 0,
    out_of_bounds_rejected INT NOT NULL DEFAULT 0,
    orphan_commune_villages INT NOT NULL DEFAULT 0,
    centroids_computed INT NOT NULL DEFAULT 0,
    duration_ms BIGINT NOT NULL DEFAULT 0,
    error_message TEXT
);

CREATE INDEX idx_districts_province ON districts(province_code);
CREATE INDEX idx_communes_district ON communes(district_code);
CREATE INDEX idx_communes_province ON communes(province_code);
CREATE INDEX idx_villages_commune ON villages(commune_code);
CREATE INDEX idx_villages_district ON villages(district_code);
CREATE INDEX idx_villages_province ON villages(province_code);

CREATE INDEX idx_provinces_name_en ON provinces(LOWER(name_en));
CREATE INDEX idx_districts_name_en ON districts(LOWER(name_en));
CREATE INDEX idx_communes_name_en ON communes(LOWER(name_en));
CREATE INDEX idx_villages_name_en ON villages(LOWER(name_en));
