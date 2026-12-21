package rupp.co.weather.features.location.client;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestClient;
import rupp.co.weather.features.location.config.DataEfLocationProperties;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Fetches location hierarchy and provincial coordinate datasets from DataEF.
 * Uses single-request bulk CSV download (/file) for speed and zero rate-limit churn,
 * with automatic fallback to paginated /json if a dataset is not CSV.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DataEfLocationClient {

    private static final int MAX_ATTEMPTS = 6;
    private static final long MAX_ADAPTIVE_DELAY_MS = 3_000L;
    private static final long BULK_FILE_DELAY_MS = 600L;

    private final RestClient dataEfRestClient;
    private final DataEfLocationProperties properties;
    private final ObjectMapper objectMapper;

    public List<JsonNode> fetchAllPages(String datasetId, String label) {
        List<JsonNode> bulkRows = tryFetchBulkCsv(datasetId, label);
        if (bulkRows != null) {
            sleepQuietly(BULK_FILE_DELAY_MS);
            return bulkRows;
        }

        return fetchPaginatedJson(datasetId, label);
    }

    private List<JsonNode> tryFetchBulkCsv(String datasetId, String label) {
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            try {
                byte[] raw = dataEfRestClient.get()
                        .uri("/api/v1/public-datasets/{id}/file", datasetId)
                        .retrieve()
                        .body(byte[].class);

                if (raw == null || raw.length == 0) {
                    return null;
                }
                // Guard against ZIP/XLSX (PK..) or JSON error payloads
                if ((raw.length >= 2 && raw[0] == 'P' && raw[1] == 'K') || raw[0] == '{' || raw[0] == '[') {
                    log.debug("DataEF /file for {} is non-CSV — falling back to paginated /json", label);
                    return null;
                }

                String csvText = new String(raw, StandardCharsets.UTF_8);
                List<JsonNode> parsed = parseCsvToJsonNodes(csvText);
                if (parsed.isEmpty()) {
                    return null;
                }
                log.info("Fetched {} rows for {} via bulk CSV ({})", parsed.size(), label, datasetId);
                return parsed;
            } catch (HttpStatusCodeException ex) {
                int status = ex.getStatusCode().value();
                if ((status == 429 || status >= 500) && attempt < MAX_ATTEMPTS) {
                    long retryAfterMs = parseRetryAfterMs(ex);
                    long waitMs = retryAfterMs > 0 ? retryAfterMs : Math.min(30_000L, 3_000L * attempt);
                    log.debug("DataEF /file HTTP {} on {} — pausing {} ms ({}/{})",
                            status, label, waitMs, attempt, MAX_ATTEMPTS);
                    sleepQuietly(waitMs);
                    continue;
                }
                log.debug("DataEF /file returned HTTP {} for {} — falling back to paginated /json", status, label);
                return null;
            } catch (Exception ex) {
                log.debug("DataEF /file failed for {} ({}) — falling back to paginated /json", label, ex.getMessage());
                return null;
            }
        }
        return null;
    }

    private List<JsonNode> fetchPaginatedJson(String datasetId, String label) {
        List<JsonNode> allRows = new ArrayList<>();
        int page = 1;
        int totalPages = 1;
        int pageSize = Math.min(200, Math.max(1, properties.getPageSize()));
        AtomicLong pacingDelayMs = new AtomicLong(Math.max(0L, properties.getRequestDelayMs()));

        while (page <= totalPages) {
            JsonNode body = fetchPageWithRetry(datasetId, page, pageSize, label, pacingDelayMs);
            if (body == null || body.isNull()) {
                break;
            }

            if (body.isArray()) {
                body.forEach(allRows::add);
                break;
            }

            JsonNode rowsNode = body.has("items") ? body.get("items")
                    : (body.has("data") ? body.get("data") : null);
            if (rowsNode == null || !rowsNode.isArray() || rowsNode.isEmpty()) {
                break;
            }
            rowsNode.forEach(allRows::add);

            if (body.has("total_pages") && body.get("total_pages").isInt()) {
                totalPages = body.get("total_pages").asInt(1);
            } else if (rowsNode.size() < pageSize) {
                break;
            }

            if (totalPages > 10 && page % 20 == 0) {
                log.info("Syncing {}: page {}/{} ({} rows so far, pacing {} ms)",
                        label, page, totalPages, allRows.size(), pacingDelayMs.get());
            }

            page++;
            if (page <= totalPages) {
                sleepQuietly(pacingDelayMs.get());
            }
        }

        log.info("Fetched {} rows for {} ({})", allRows.size(), label, datasetId);
        return allRows;
    }

    /**
     * Lightweight RFC-4180 CSV parser converting rows into Jackson ObjectNodes
     * with normalized lowercase header keys (matching DataEF's /json field names).
     */
    List<JsonNode> parseCsvToJsonNodes(String csvText) {
        List<List<String>> records = parseCsvRecords(csvText);
        if (records.size() < 2) {
            return List.of();
        }

        List<String> rawHeaders = records.get(0);
        List<String> headers = new ArrayList<>(rawHeaders.size());
        for (int i = 0; i < rawHeaders.size(); i++) {
            String h = rawHeaders.get(i);
            if (i == 0 && !h.isEmpty() && h.charAt(0) == '\uFEFF') {
                h = h.substring(1);
            }
            headers.add(h.trim().toLowerCase(Locale.ROOT));
        }

        List<JsonNode> rows = new ArrayList<>(records.size() - 1);
        for (int r = 1; r < records.size(); r++) {
            List<String> cols = records.get(r);
            if (cols.isEmpty() || (cols.size() == 1 && cols.get(0).isBlank())) {
                continue;
            }
            ObjectNode node = objectMapper.createObjectNode();
            int limit = Math.min(headers.size(), cols.size());
            for (int c = 0; c < limit; c++) {
                String key = headers.get(c);
                if (!key.isEmpty()) {
                    node.put(key, cols.get(c));
                }
            }
            rows.add(node);
        }
        return rows;
    }

    private List<List<String>> parseCsvRecords(String text) {
        List<List<String>> records = new ArrayList<>();
        List<String> currentRow = new ArrayList<>();
        StringBuilder field = new StringBuilder();
        boolean inQuotes = false;
        int len = text.length();

        for (int i = 0; i < len; i++) {
            char ch = text.charAt(i);
            if (inQuotes) {
                if (ch == '"') {
                    if (i + 1 < len && text.charAt(i + 1) == '"') {
                        field.append('"');
                        i++;
                    } else {
                        inQuotes = false;
                    }
                } else {
                    field.append(ch);
                }
            } else {
                if (ch == '"') {
                    inQuotes = true;
                } else if (ch == ',') {
                    currentRow.add(field.toString());
                    field.setLength(0);
                } else if (ch == '\r') {
                    currentRow.add(field.toString());
                    field.setLength(0);
                    records.add(currentRow);
                    currentRow = new ArrayList<>();
                    if (i + 1 < len && text.charAt(i + 1) == '\n') {
                        i++;
                    }
                } else if (ch == '\n') {
                    currentRow.add(field.toString());
                    field.setLength(0);
                    records.add(currentRow);
                    currentRow = new ArrayList<>();
                } else {
                    field.append(ch);
                }
            }
        }

        if (field.length() > 0 || !currentRow.isEmpty()) {
            currentRow.add(field.toString());
            records.add(currentRow);
        }
        return records;
    }

    private JsonNode fetchPageWithRetry(String datasetId, int page, int pageSize, String label,
                                        AtomicLong pacingDelayMs) {
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            try {
                return dataEfRestClient.get()
                        .uri("/api/v1/public-datasets/{id}/json?page={page}&page_size={size}",
                                datasetId, page, pageSize)
                        .retrieve()
                        .body(JsonNode.class);
            } catch (HttpStatusCodeException ex) {
                int status = ex.getStatusCode().value();
                if ((status == 429 || status >= 500) && attempt < MAX_ATTEMPTS) {
                    long retryAfterMs = parseRetryAfterMs(ex);
                    long waitMs = retryAfterMs > 0 ? retryAfterMs : Math.min(30_000L, 3_000L * attempt);
                    if (status == 429) {
                        long updatedDelay = Math.min(MAX_ADAPTIVE_DELAY_MS, pacingDelayMs.get() + 400L);
                        pacingDelayMs.set(updatedDelay);
                    }
                    log.debug("DataEF HTTP {} on {} page {} — pausing {} ms ({}/{}, pacing {} ms)",
                            status, label, page, waitMs, attempt, MAX_ATTEMPTS, pacingDelayMs.get());
                    sleepQuietly(waitMs);
                    continue;
                }
                throw ex;
            } catch (Exception ex) {
                if (attempt == MAX_ATTEMPTS) {
                    throw ex;
                }
                long waitMs = Math.min(20_000L, 2_000L * attempt);
                log.warn("DataEF error on {} page {} ({}) — retrying in {} ms ({}/{})",
                        label, page, ex.getMessage(), waitMs, attempt, MAX_ATTEMPTS);
                sleepQuietly(waitMs);
            }
        }
        return null;
    }

    private long parseRetryAfterMs(HttpStatusCodeException ex) {
        if (ex.getResponseHeaders() == null) {
            return -1L;
        }
        String header = ex.getResponseHeaders().getFirst("Retry-After");
        if (header == null || header.isBlank()) {
            return -1L;
        }
        try {
            long seconds = Long.parseLong(header.trim());
            return Math.min(60_000L, Math.max(1_000L, seconds * 1_000L));
        } catch (NumberFormatException ignored) {
            return -1L;
        }
    }

    private void sleepQuietly(long millis) {
        if (millis <= 0) {
            return;
        }
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
