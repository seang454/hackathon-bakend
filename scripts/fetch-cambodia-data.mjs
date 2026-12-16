#!/usr/bin/env node
/**
 * Fetches Cambodia's 2025 administrative hierarchy (Provinces, Districts,
 * Communes, Villages) and the 25 provincial coordinate datasets from DataEF
 * (https://data.mef.gov.kh/), converts DMS coordinates to decimal lat/lng,
 * merges them with automatic centroid/parent fallbacks, and writes:
 *   - src/main/resources/data/cambodia-locations.json
 *   - data/cambodia-locations.db (SQLite)
 *
 * Usage:
 *   node scripts/fetch-cambodia-data.mjs
 */

import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { DatabaseSync } from "node:sqlite";

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const ROOT = path.resolve(__dirname, "..");

const JSON_OUT = path.join(ROOT, "src", "main", "resources", "data", "cambodia-locations.json");
const SQLITE_OUT = path.join(ROOT, "data", "cambodia-locations.db");
const CACHE_DIR = path.join(__dirname, ".cache");

const BASE_URL = "https://data.mef.gov.kh/api/v1/public-datasets";
const PAGE_SIZE = 200;
const REQUEST_DELAY_MS = 450;

const HIERARCHY_DATASETS = {
  provinces: "pd_66a8603700604c000123e144",
  districts: "pd_66a8603800604c000123e145",
  communes: "pd_66a8603900604c000123e146",
  villages: "pd_66a8603a00604c000123e147",
};

const COORD_DATASETS = [
  { name: "Banteay Meanchey", id: "pd_66ab60f1bcc3db0001df6701" },
  { name: "Battambang", id: "pd_66ab60f2bcc3db0001df6702" },
  { name: "Kampong Cham", id: "pd_66ab60f2bcc3db0001df6703" },
  { name: "Kampong Chhnang", id: "pd_66ab60f3bcc3db0001df6704" },
  { name: "Kampong Speu", id: "pd_66ab60f4bcc3db0001df6705" },
  { name: "Kampong Thom", id: "pd_66ab60f5bcc3db0001df6706" },
  { name: "Kampot", id: "pd_66ab60f5bcc3db0001df6707" },
  { name: "Kandal", id: "pd_66ab60f6bcc3db0001df6708" },
  { name: "Kep", id: "pd_66ab60f7bcc3db0001df6709" },
  { name: "Koh Kong", id: "pd_66ab60f8bcc3db0001df670a" },
  { name: "Kratie", id: "pd_66ab60f8bcc3db0001df670b" },
  { name: "Mondulkiri", id: "pd_66ab60f9bcc3db0001df670c" },
  { name: "Oddar Meanchey", id: "pd_66ab60fabcc3db0001df670d" },
  { name: "Pailin", id: "pd_66ab60fbbcc3db0001df670e" },
  { name: "Phnom Penh", id: "pd_66ab60fbbcc3db0001df670f" },
  { name: "Preah Vihear", id: "pd_66ab60fcbcc3db0001df6710" },
  { name: "Prey Veng", id: "pd_66ab60fdbcc3db0001df6711" },
  { name: "Pursat", id: "pd_66ab60febcc3db0001df6712" },
  { name: "Ratanakiri", id: "pd_66ab60febcc3db0001df6713" },
  { name: "Siem Reap", id: "pd_66ab60ffbcc3db0001df6714" },
  { name: "Sihanoukville", id: "pd_66ab6100bcc3db0001df6715" },
  { name: "Stung Treng", id: "pd_66ab6100bcc3db0001df6716" },
  { name: "Svay Rieng", id: "pd_66ab6101bcc3db0001df6717" },
  { name: "Takeo", id: "pd_66ab6102bcc3db0001df6718" },
  { name: "Tboung Khmum", id: "pd_66ab6103bcc3db0001df6719" },
];

// Exact `province` enum strings accepted by DataEF /realtime-api/{weather,aqi,uv}
const WEATHER_API_PROVINCE_BY_CODE = {
  "01": "Banteay Meanchey",
  "02": "Battambang",
  "03": "Kampong Cham",
  "04": "Kampong Chhnang",
  "05": "Kampong Speu",
  "06": "Kampong Thom",
  "07": "Kampot",
  "08": "Kandal",
  "09": "Koh Kong",
  "10": "Kratie",
  "11": "Mondulkiri",
  "12": "Phnom Penh",
  "13": "Preah Vihear",
  "14": "Prey Veng",
  "15": "Pursat",
  "16": "Ratanakiri",
  "17": "Siem Reap",
  "18": "Sihanoukville",
  "19": "Strung Treng", // DataEF API uses "Strung Treng"
  "20": "Svay Rieng",
  "21": "Takeo",
  "22": "Oddar Meanchey",
  "23": "Kep",
  "24": "Pailin",
  "25": "Tboung Khmum",
};

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

async function fetchJsonWithRetry(url, retries = 6) {
  for (let attempt = 1; attempt <= retries; attempt++) {
    try {
      const res = await fetch(url);
      if (!res.ok) {
        if ((res.status === 429 || res.status >= 500) && attempt < retries) {
          const retryAfter = Number(res.headers.get("retry-after"));
          const waitMs = Number.isFinite(retryAfter) && retryAfter > 0
            ? retryAfter * 1000
            : Math.min(60000, 5000 * attempt);
          console.log(`    HTTP ${res.status} on ${url} — waiting ${(waitMs / 1000).toFixed(0)}s (attempt ${attempt}/${retries})...`);
          await sleep(waitMs);
          continue;
        }
        throw new Error(`HTTP ${res.status} for ${url}`);
      }
      const contentType = res.headers.get("content-type") || "";
      if (!contentType.includes("application/json")) {
        throw new Error(`Unexpected content-type "${contentType}" for ${url}`);
      }
      return await res.json();
    } catch (err) {
      if (attempt === retries) throw err;
      const waitMs = Math.min(30000, 3000 * attempt);
      await sleep(waitMs);
    }
  }
}

async function fetchAllPages(datasetId, label) {
  fs.mkdirSync(CACHE_DIR, { recursive: true });
  const cacheFile = path.join(CACHE_DIR, `${datasetId}.json`);
  if (fs.existsSync(cacheFile)) {
    const cached = JSON.parse(fs.readFileSync(cacheFile, "utf8"));
    console.log(`  Loaded ${label} from cache: ${cached.length} records`);
    return cached;
  }

  const first = await fetchJsonWithRetry(
    `${BASE_URL}/${datasetId}/json?page=1&page_size=${PAGE_SIZE}`
  );
  const totalPages = first.total_pages || 1;
  const items = [...(first.items || [])];

  for (let page = 2; page <= totalPages; page++) {
    await sleep(REQUEST_DELAY_MS);
    const data = await fetchJsonWithRetry(
      `${BASE_URL}/${datasetId}/json?page=${page}&page_size=${PAGE_SIZE}`
    );
    items.push(...(data.items || []));
    if (totalPages >= 10 && page % 15 === 0) {
      console.log(`    ${label}: page ${page}/${totalPages} (${items.length} records)`);
    }
  }
  await sleep(REQUEST_DELAY_MS);

  fs.writeFileSync(cacheFile, JSON.stringify(items), "utf8");
  console.log(`  Fetched ${label}: ${items.length} records (${totalPages} pages)`);
  return items;
}

/**
 * Parses DMS string (e.g. `N11° 34' 33.951""` or `E104° 55' 01.162`) or decimal string
 * into a rounded decimal degree number. Returns null if unparseable or out of Cambodia bounds.
 */
function parseCoordinate(value, axis) {
  if (value === null || value === undefined) return null;
  if (typeof value === "number" && Number.isFinite(value)) {
    return round6(value);
  }
  const str = String(value).trim();
  if (!str) return null;

  // Try plain decimal number first
  if (/^-?\d+(\.\d+)?$/.test(str)) {
    return validateCoord(Number(str), axis);
  }

  // DMS format: optional leading or trailing N/S/E/W + deg + min + sec
  const dms = str.match(/([NSEW])?\s*(\d+)\D+(\d+)\D+([\d.]+)\D*([NSEW])?/i);
  if (!dms) return null;

  const hemi = (dms[1] || dms[5] || "").toUpperCase();
  const deg = Number(dms[2]);
  const min = Number(dms[3]);
  const sec = Number(dms[4]);
  if (!Number.isFinite(deg) || !Number.isFinite(min) || !Number.isFinite(sec)) return null;

  let dec = deg + min / 60 + sec / 3600;
  if (hemi === "S" || hemi === "W") dec = -dec;
  return validateCoord(dec, axis);
}

function validateCoord(val, axis) {
  if (!Number.isFinite(val)) return null;
  // Sanity bounds for Cambodia: lat 9.5..15.5, lng 101.5..108.5
  if (axis === "lat" && (val < 9.5 || val > 15.5)) return null;
  if (axis === "lng" && (val < 101.5 || val > 108.5)) return null;
  return round6(val);
}

const round6 = (n) => Math.round(n * 1e6) / 1e6;

function normalizeAdminCode(zipVal) {
  if (zipVal === null || zipVal === undefined) return null;
  const digits = String(zipVal).trim().replace(/\D/g, "");
  if (!digits) return null;
  // Province=2, District=4, Commune=6, Village=8 -> odd length means leading 0 was stripped
  return digits.length % 2 === 1 ? "0" + digits : digits;
}

function getFieldInsensitive(obj, candidates) {
  for (const key of candidates) {
    if (obj[key] !== undefined) return obj[key];
  }
  const lowerMap = new Map(Object.entries(obj).map(([k, v]) => [k.toLowerCase().trim(), v]));
  for (const key of candidates) {
    const val = lowerMap.get(key.toLowerCase());
    if (val !== undefined) return val;
  }
  return undefined;
}

function averageCoords(list) {
  const valid = list.filter((x) => x.lat !== null && x.lng !== null);
  if (valid.length === 0) return null;
  const lat = valid.reduce((s, x) => s + x.lat, 0) / valid.length;
  const lng = valid.reduce((s, x) => s + x.lng, 0) / valid.length;
  return { lat: round6(lat), lng: round6(lng) };
}

function dedupeByCode(items, label) {
  const seen = new Map();
  let dupes = 0;
  for (const item of items) {
    if (seen.has(item.code)) {
      dupes++;
      continue;
    }
    seen.set(item.code, item);
  }
  if (dupes > 0) {
    console.log(`  Deduplicated ${dupes} duplicate ${label} code(s) from source data.`);
  }
  return Array.from(seen.values()).sort((a, b) => a.code.localeCompare(b.code));
}

function writeSqlite(dbPath, data) {
  fs.mkdirSync(path.dirname(dbPath), { recursive: true });
  if (fs.existsSync(dbPath)) fs.unlinkSync(dbPath);

  const db = new DatabaseSync(dbPath);
  db.exec(`
    PRAGMA journal_mode = OFF;
    PRAGMA synchronous = OFF;

    CREATE TABLE metadata (
      key TEXT PRIMARY KEY,
      value TEXT NOT NULL
    );

    CREATE TABLE provinces (
      code TEXT PRIMARY KEY,
      name_kh TEXT NOT NULL,
      name_en TEXT NOT NULL,
      weather_api_province TEXT NOT NULL,
      lat REAL,
      lng REAL,
      coord_source TEXT
    );

    CREATE TABLE districts (
      code TEXT PRIMARY KEY,
      province_code TEXT NOT NULL,
      name_kh TEXT NOT NULL,
      name_en TEXT NOT NULL,
      lat REAL,
      lng REAL,
      coord_source TEXT
    );

    CREATE TABLE communes (
      code TEXT PRIMARY KEY,
      province_code TEXT NOT NULL,
      district_code TEXT NOT NULL,
      name_kh TEXT NOT NULL,
      name_en TEXT NOT NULL,
      lat REAL,
      lng REAL,
      coord_source TEXT
    );

    CREATE TABLE villages (
      code TEXT PRIMARY KEY,
      province_code TEXT NOT NULL,
      district_code TEXT NOT NULL,
      commune_code TEXT NOT NULL,
      name_kh TEXT NOT NULL,
      name_en TEXT NOT NULL,
      lat REAL,
      lng REAL,
      coord_source TEXT
    );

    CREATE INDEX idx_districts_province ON districts(province_code);
    CREATE INDEX idx_communes_district ON communes(district_code);
    CREATE INDEX idx_communes_province ON communes(province_code);
    CREATE INDEX idx_villages_commune ON villages(commune_code);
    CREATE INDEX idx_villages_district ON villages(district_code);
    CREATE INDEX idx_villages_province ON villages(province_code);
  `);

  db.exec("BEGIN");
  try {
    const insMeta = db.prepare("INSERT INTO metadata (key, value) VALUES (?, ?)");
    for (const [k, v] of Object.entries(data.metadata)) {
      insMeta.run(k, typeof v === "string" ? v : JSON.stringify(v));
    }

    const insProv = db.prepare(
      "INSERT INTO provinces (code, name_kh, name_en, weather_api_province, lat, lng, coord_source) VALUES (?, ?, ?, ?, ?, ?, ?)"
    );
    for (const p of data.provinces) {
      insProv.run(p.code, p.name_kh, p.name_en, p.weather_api_province, p.lat, p.lng, p.coord_source);
    }

    const insDist = db.prepare(
      "INSERT INTO districts (code, province_code, name_kh, name_en, lat, lng, coord_source) VALUES (?, ?, ?, ?, ?, ?, ?)"
    );
    for (const d of data.districts) {
      insDist.run(d.code, d.province_code, d.name_kh, d.name_en, d.lat, d.lng, d.coord_source);
    }

    const insComm = db.prepare(
      "INSERT INTO communes (code, province_code, district_code, name_kh, name_en, lat, lng, coord_source) VALUES (?, ?, ?, ?, ?, ?, ?, ?)"
    );
    for (const c of data.communes) {
      insComm.run(c.code, c.province_code, c.district_code, c.name_kh, c.name_en, c.lat, c.lng, c.coord_source);
    }

    const insVill = db.prepare(
      "INSERT INTO villages (code, province_code, district_code, commune_code, name_kh, name_en, lat, lng, coord_source) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)"
    );
    for (const v of data.villages) {
      insVill.run(
        v.code,
        v.province_code,
        v.district_code,
        v.commune_code,
        v.name_kh,
        v.name_en,
        v.lat,
        v.lng,
        v.coord_source
      );
    }

    db.exec("COMMIT");
  } catch (err) {
    db.exec("ROLLBACK");
    throw err;
  } finally {
    db.close();
  }
}

async function main() {
  const started = Date.now();
  console.log("1/4 Fetching 2025 official administrative lists from DataEF...");
  const rawProvinces = await fetchAllPages(HIERARCHY_DATASETS.provinces, "Provinces 2025");
  const rawDistricts = await fetchAllPages(HIERARCHY_DATASETS.districts, "Districts 2025");
  const rawCommunes = await fetchAllPages(HIERARCHY_DATASETS.communes, "Communes 2025");
  const rawVillages = await fetchAllPages(HIERARCHY_DATASETS.villages, "Villages 2025");

  console.log("\n2/4 Fetching 25 provincial coordinate datasets from DataEF...");
  const coordMap = new Map(); // normalized admin code -> { lat, lng }
  let totalCoordRows = 0;
  let validCoordRows = 0;

  for (const ds of COORD_DATASETS) {
    const rows = await fetchAllPages(ds.id, `Coords: ${ds.name}`);
    totalCoordRows += rows.length;
    for (const row of rows) {
      const code = normalizeAdminCode(getFieldInsensitive(row, ["zip code", "zip_code", "code"]));
      const lat = parseCoordinate(getFieldInsensitive(row, ["latitude", "lat"]), "lat");
      const lng = parseCoordinate(getFieldInsensitive(row, ["longtitude", "longitude", "lng", "lon"]), "lng");
      if (code && lat !== null && lng !== null) {
        validCoordRows++;
        if (!coordMap.has(code)) {
          coordMap.set(code, { lat, lng });
        }
      }
    }
  }
  console.log(`  Parsed ${validCoordRows}/${totalCoordRows} valid coordinates (${coordMap.size} unique admin codes).`);

  console.log("\n3/4 Merging hierarchy with coordinates and computing fallbacks...");
  const provinces = dedupeByCode(
    rawProvinces.map((p) => {
      const code = String(p.province_code).trim().padStart(2, "0");
      const exact = coordMap.get(code);
      return {
        code,
        name_kh: String(p.province_kh || "").trim(),
        name_en: String(p.province_en || "").trim(),
        weather_api_province: WEATHER_API_PROVINCE_BY_CODE[code] || String(p.province_en || "").trim(),
        lat: exact ? exact.lat : null,
        lng: exact ? exact.lng : null,
        coord_source: exact ? "exact" : null,
      };
    }),
    "province"
  );

  const districts = dedupeByCode(
    rawDistricts.map((d) => {
      const code = String(d.district_code).trim().padStart(4, "0");
      const province_code = String(d.province_code).trim().padStart(2, "0");
      const exact = coordMap.get(code);
      return {
        code,
        province_code,
        name_kh: String(d.district_kh || "").trim(),
        name_en: String(d.district_en || "").trim(),
        lat: exact ? exact.lat : null,
        lng: exact ? exact.lng : null,
        coord_source: exact ? "exact" : null,
      };
    }),
    "district"
  );

  const communes = dedupeByCode(
    rawCommunes.map((c) => {
      const code = String(c.commune_code).trim().padStart(6, "0");
      const district_code = String(c.district_code).trim().padStart(4, "0");
      const province_code = String(c.province_code).trim().padStart(2, "0");
      const exact = coordMap.get(code);
      return {
        code,
        province_code,
        district_code,
        name_kh: String(c.commune_kh || "").trim(),
        name_en: String(c.commune_en || "").trim(),
        lat: exact ? exact.lat : null,
        lng: exact ? exact.lng : null,
        coord_source: exact ? "exact" : null,
      };
    }),
    "commune"
  );

  const villages = dedupeByCode(
    rawVillages.map((v) => {
      const code = String(v.village_code).trim().padStart(8, "0");
      const commune_code = String(v.commune_code).trim().padStart(6, "0");
      const district_code = String(v.district_code).trim().padStart(4, "0");
      const province_code = String(v.province_code).trim().padStart(2, "0");
      const exact = coordMap.get(code);
      return {
        code,
        province_code,
        district_code,
        commune_code,
        name_kh: String(v.village_kh || "").trim(),
        name_en: String(v.village_en || "").trim(),
        lat: exact ? exact.lat : null,
        lng: exact ? exact.lng : null,
        coord_source: exact ? "exact" : null,
      };
    }),
    "village"
  );

  // Bottom-up centroid fill for any missing commune/district/province coordinates
  const villagesByCommune = new Map();
  for (const v of villages) {
    if (!villagesByCommune.has(v.commune_code)) villagesByCommune.set(v.commune_code, []);
    villagesByCommune.get(v.commune_code).push(v);
  }
  for (const c of communes) {
    if (c.lat === null) {
      const avg = averageCoords(villagesByCommune.get(c.code) || []);
      if (avg) {
        c.lat = avg.lat;
        c.lng = avg.lng;
        c.coord_source = "children_avg";
      }
    }
  }

  const communesByDistrict = new Map();
  for (const c of communes) {
    if (!communesByDistrict.has(c.district_code)) communesByDistrict.set(c.district_code, []);
    communesByDistrict.get(c.district_code).push(c);
  }
  for (const d of districts) {
    if (d.lat === null) {
      const avg = averageCoords(communesByDistrict.get(d.code) || []);
      if (avg) {
        d.lat = avg.lat;
        d.lng = avg.lng;
        d.coord_source = "children_avg";
      }
    }
  }

  const districtsByProvince = new Map();
  for (const d of districts) {
    if (!districtsByProvince.has(d.province_code)) districtsByProvince.set(d.province_code, []);
    districtsByProvince.get(d.province_code).push(d);
  }
  for (const p of provinces) {
    if (p.lat === null) {
      const avg = averageCoords(districtsByProvince.get(p.code) || []);
      if (avg) {
        p.lat = avg.lat;
        p.lng = avg.lng;
        p.coord_source = "children_avg";
      }
    }
  }

  // Top-down parent fallback for any remaining missing records
  const provByCode = new Map(provinces.map((p) => [p.code, p]));
  const distByCode = new Map(districts.map((d) => [d.code, d]));
  const commByCode = new Map(communes.map((c) => [c.code, c]));

  for (const d of districts) {
    if (d.lat === null) {
      const parent = provByCode.get(d.province_code);
      if (parent && parent.lat !== null) {
        d.lat = parent.lat;
        d.lng = parent.lng;
        d.coord_source = "parent_fallback";
      }
    }
  }
  for (const c of communes) {
    if (c.lat === null) {
      const parent = distByCode.get(c.district_code) || provByCode.get(c.province_code);
      if (parent && parent.lat !== null) {
        c.lat = parent.lat;
        c.lng = parent.lng;
        c.coord_source = "parent_fallback";
      }
    }
  }
  for (const v of villages) {
    if (v.lat === null) {
      const parent =
        commByCode.get(v.commune_code) ||
        distByCode.get(v.district_code) ||
        provByCode.get(v.province_code);
      if (parent && parent.lat !== null) {
        v.lat = parent.lat;
        v.lng = parent.lng;
        v.coord_source = "parent_fallback";
      }
    }
  }

  const stats = (arr) => ({
    total: arr.length,
    exact: arr.filter((x) => x.coord_source === "exact").length,
    children_avg: arr.filter((x) => x.coord_source === "children_avg").length,
    parent_fallback: arr.filter((x) => x.coord_source === "parent_fallback").length,
    missing: arr.filter((x) => x.lat === null).length,
  });

  const payload = {
    metadata: {
      source: "DataEF (https://data.mef.gov.kh/)",
      generated_at: new Date().toISOString(),
      counts: {
        provinces: provinces.length,
        districts: districts.length,
        communes: communes.length,
        villages: villages.length,
      },
      coordinate_coverage: {
        provinces: stats(provinces),
        districts: stats(districts),
        communes: stats(communes),
        villages: stats(villages),
      },
    },
    provinces,
    districts,
    communes,
    villages,
  };

  console.log("\n4/4 Writing JSON and SQLite outputs...");
  fs.mkdirSync(path.dirname(JSON_OUT), { recursive: true });
  fs.writeFileSync(JSON_OUT, JSON.stringify(payload, null, 2), "utf8");
  writeSqlite(SQLITE_OUT, payload);

  const jsonMb = (fs.statSync(JSON_OUT).size / (1024 * 1024)).toFixed(2);
  const dbMb = (fs.statSync(SQLITE_OUT).size / (1024 * 1024)).toFixed(2);
  const elapsed = ((Date.now() - started) / 1000).toFixed(1);

  console.log(`\nDone in ${elapsed}s!`);
  console.log(`  JSON:   ${JSON_OUT} (${jsonMb} MB)`);
  console.log(`  SQLite: ${SQLITE_OUT} (${dbMb} MB)`);
  console.log("  Coverage:", JSON.stringify(payload.metadata.coordinate_coverage, null, 2));
}

main().catch((err) => {
  console.error("Failed:", err);
  process.exit(1);
});
