package rupp.co.weather.features.cropdata;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import rupp.co.weather.features.cropdata.CropNumberService.Found;
import rupp.co.weather.features.cropdata.CropNumberService.Kind;

import java.io.BufferedReader;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Reads the two open data files. When a source gives no answer or an unknown format, the numbers in use stay as they are. */
@Slf4j
@Service
public class CropDataImporter {

    static final String WFP = "WFP";
    static final String FAOSTAT = "FAOSTAT";
    private static final String WFP_SOURCE = "World Food Programme (WFP), licence CC BY-IGO";
    private static final String WFP_PAGE = "https://data.humdata.org/dataset/wfp-food-prices-for-cambodia";
    private static final String FAO_SOURCE = "FAO, FAOSTAT (CC BY 4.0)";
    private static final String FAO_PAGE = "https://www.fao.org/faostat/en/#data/QCL";
    /** Fewer markets than this say little about the country. */
    static final int MIN_MARKETS = 3;
    /** A middle price that moves more than this since the last survey is looked at by a person first. */
    private static final BigDecimal MAX_CHANGE = new BigDecimal("2.5");
    private static final long MAX_BYTES = 300L * 1024 * 1024;

    private final CropNumberService numbers;
    private final String wfpUrl;
    private final String faoUrl;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).followRedirects(HttpClient.Redirect.NORMAL).build();

    CropDataImporter(CropNumberService numbers, @Value("${app.crop-data.wfp-url}") String wfpUrl, @Value("${app.crop-data.faostat-url}") String faoUrl) {
        this.numbers = numbers;
        this.wfpUrl = wfpUrl;
        this.faoUrl = faoUrl;
    }

    /** New market prices are used at once, except when they look wrong. */
    public void importMarketPrices() {
        read(WFP, wfpUrl, in -> save(WFP, WFP_SOURCE, WFP_PAGE, marketPrices(in)));
    }

    /** A new average is only proposed. An administrator decides, because it changes what farmers expect. */
    public void checkAverages() {
        read(FAOSTAT, faoUrl, in -> save(FAOSTAT, FAO_SOURCE, FAO_PAGE, averages(in)));
    }

    private interface Reader {
        String read(InputStream in) throws IOException;
    }

    private void read(String source, String url, Reader reader) {
        try {
            var request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofMinutes(2)).header("User-Agent", "crop-data-import").GET().build();
            HttpResponse<InputStream> answer = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
            try (InputStream body = answer.body()) {
                if (answer.statusCode() != 200) throw new IOException("the source answered " + answer.statusCode());
                numbers.checked(source, true, reader.read(new Limited(body)));
            }
        } catch (InterruptedException stop) {
            Thread.currentThread().interrupt();
        } catch (IOException | RuntimeException ex) {
            log.warn("crop_data_import_failed source={} error={} message={}", source, ex.getClass().getSimpleName(), ex.getMessage());
            numbers.checked(source, false, "Not updated, the numbers in use stay. Reason: " + (ex instanceof IOException && ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName()));
        }
    }

    private String save(String origin, String source, String page, List<Found> found) throws IOException {
        if (found.isEmpty()) throw new IOException("none of our crops was found in the file");
        int added = 0;
        int waiting = 0;
        for (Found f : found) {
            if (!numbers.store(origin, source, page, f)) continue;
            if (f.note() == null) added++; else waiting++;
        }
        return "%d crops read, %d new, %d waiting for you".formatted(found.size(), added, waiting);
    }

    /** The newest wholesale price of each crop over all markets: lowest, middle and highest. */
    static List<Found> marketPrices(InputStream in) throws IOException {
        Map<String, CropItem> wanted = new HashMap<>();
        for (CropItem item : CropItem.values()) if (item.wfpName != null) wanted.put(item.wfpName, item);
        Map<CropItem, TreeMap<LocalDate, List<BigDecimal>>> prices = new EnumMap<>(CropItem.class);
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            Map<String, Integer> at = header(reader, "date", "commodity", "unit", "pricetype", "currency", "price");
            for (String line; (line = reader.readLine()) != null; ) {
                List<String> cells = cells(line);
                if (cells.size() < at.size()) continue;
                CropItem item = wanted.get(cells.get(at.get("commodity")));
                if (item == null || !"Wholesale".equals(cells.get(at.get("pricetype"))) || !"KHR".equals(cells.get(at.get("currency")))
                        || !"KG".equals(cells.get(at.get("unit")))) continue;
                try {
                    BigDecimal price = new BigDecimal(cells.get(at.get("price")));
                    LocalDate date = LocalDate.parse(cells.get(at.get("date")));
                    if (price.signum() > 0 && !date.isAfter(CropNumberService.today())) {
                        prices.computeIfAbsent(item, i -> new TreeMap<>()).computeIfAbsent(date, d -> new ArrayList<>()).add(price);
                    }
                } catch (RuntimeException unreadable) {
                    // One bad line must not stop the others.
                }
            }
        }
        List<Found> found = new ArrayList<>();
        prices.forEach((item, byDate) -> {
            byDate.values().removeIf(list -> list.size() < MIN_MARKETS);
            if (byDate.isEmpty()) return;
            var newest = byDate.lastEntry();
            List<BigDecimal> sorted = newest.getValue().stream().sorted().toList();
            BigDecimal middle = middle(sorted);
            var before = byDate.lowerEntry(newest.getKey());
            String note = null;
            if (!Kind.MARKET.fits(sorted.getFirst()) || !Kind.MARKET.fits(sorted.getLast())) {
                note = "This price is far outside the usual limits.";
            } else if (before != null) {
                BigDecimal old = middle(before.getValue().stream().sorted().toList());
                if (middle.compareTo(old.multiply(MAX_CHANGE)) > 0 || old.compareTo(middle.multiply(MAX_CHANGE)) > 0) {
                    note = "The middle price moved from %s to %s riel since %s.".formatted(old.setScale(0, RoundingMode.HALF_UP).toPlainString(),
                            middle.setScale(0, RoundingMode.HALF_UP).toPlainString(), before.getKey());
                }
            }
            found.add(new Found(Kind.MARKET, item, sorted.getFirst(), sorted.getLast(), middle, sorted.size(), newest.getKey(), note));
        });
        return found;
    }

    /** The newest yield for Cambodia. Numbers with the flag E are FAO estimates, up to twice the national survey, and are skipped. */
    static List<Found> averages(InputStream in) throws IOException {
        Map<String, CropItem> wanted = new HashMap<>();
        for (CropItem item : CropItem.values()) if (item.faoCode != null) wanted.put(item.faoCode, item);
        List<Found> found = new ArrayList<>();
        try (ZipInputStream zip = new ZipInputStream(in)) {
            for (ZipEntry entry; (entry = zip.getNextEntry()) != null; ) {
                if (!entry.getName().endsWith("_E_Asia.csv")) continue;
                BufferedReader reader = new BufferedReader(new InputStreamReader(new Limited(zip), StandardCharsets.UTF_8));
                Map<String, Integer> at = header(reader, "Area", "Item Code", "Element", "Unit");
                List<Integer> years = at.keySet().stream().filter(name -> name.matches("Y\\d{4}")).map(name -> Integer.parseInt(name.substring(1)))
                        .sorted(java.util.Comparator.reverseOrder()).toList();
                for (String line; (line = reader.readLine()) != null; ) {
                    if (!line.contains("Cambodia")) continue;
                    List<String> cells = cells(line);
                    if (cells.size() < at.size()) continue;
                    CropItem item = wanted.get(cells.get(at.get("Item Code")));
                    if (item == null || !"Cambodia".equals(cells.get(at.get("Area"))) || !"Yield".equals(cells.get(at.get("Element")))
                            || !"kg/ha".equals(cells.get(at.get("Unit")))) continue;
                    for (int year : years) {
                        String value = cells.get(at.get("Y" + year));
                        Integer flag = at.get("Y" + year + "F");
                        if (value.isBlank() || flag == null || !cells.get(flag).matches("[AX]")) continue;
                        BigDecimal yield = new BigDecimal(value);
                        String note = "FAO published this number for " + year + "." + (Kind.AVERAGE.fits(yield) ? "" : " It is far outside the usual limits.");
                        found.add(new Found(Kind.AVERAGE, item, yield, yield, null, null, LocalDate.of(year, 12, 31), note));
                        break;
                    }
                }
                return found;
            }
        }
        throw new IOException("the file has no table for Asia");
    }

    private static BigDecimal middle(List<BigDecimal> sorted) {
        int half = sorted.size() / 2;
        return sorted.size() % 2 == 1 ? sorted.get(half) : sorted.get(half - 1).add(sorted.get(half)).divide(BigDecimal.TWO, 2, RoundingMode.HALF_UP);
    }

    private static Map<String, Integer> header(BufferedReader reader, String... needed) throws IOException {
        String line = reader.readLine();
        List<String> names = cells(line == null ? "" : line.replace("\uFEFF", ""));
        Map<String, Integer> at = new HashMap<>();
        for (int i = 0; i < names.size(); i++) at.putIfAbsent(names.get(i), i);
        for (String name : needed) if (!at.containsKey(name)) throw new IOException("the file has no column " + name);
        return at;
    }

    /** One line of a CSV file. Neither source breaks a cell over two lines. */
    static List<String> cells(String line) {
        List<String> cells = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '"') {
                if (quoted && i + 1 < line.length() && line.charAt(i + 1) == '"') cell.append(line.charAt(++i));
                else quoted = !quoted;
            } else if (c == ',' && !quoted) {
                cells.add(cell.toString());
                cell.setLength(0);
            } else {
                cell.append(c);
            }
        }
        cells.add(cell.toString());
        return cells;
    }

    /** Stops a file that never ends. */
    private static final class Limited extends FilterInputStream {
        private long left = MAX_BYTES;

        Limited(InputStream in) {
            super(in);
        }

        @Override public int read() throws IOException {
            int b = super.read();
            if (b >= 0) count(1);
            return b;
        }

        @Override public int read(byte[] buffer, int offset, int length) throws IOException {
            int n = super.read(buffer, offset, length);
            if (n > 0) count(n);
            return n;
        }

        private void count(int n) throws IOException {
            if ((left -= n) < 0) throw new IOException("the file is too large");
        }
    }
}
