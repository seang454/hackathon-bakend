package rupp.co.weather.features.cropdata;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import rupp.co.weather.common.exceptions.ApiException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Average harvests, prices and the dollar rate. Every number has a date and a source, and old ones are kept. */
@Service
@RequiredArgsConstructor
public class CropNumberService {

    static final ZoneId CAMBODIA = ZoneId.of("Asia/Phnom_Penh");
    /** The website stops filling in a price after this time, and the AI does not get it any more. */
    static final int MAX_PRICE_AGE_DAYS = 365;

    private final JdbcTemplate jdbc;

    /** MARKET is what shoppers and traders pay in towns, PRICE is what a farmer gets. */
    public enum Kind {
        AVERAGE(50, 200_000), PRICE(10, 1_000_000), MARKET(10, 1_000_000), USD_RATE(3_000, 6_000);

        /** Outside these limits a number is a typing mistake, for example dollars instead of riel. */
        final int min;
        final int max;

        Kind(int min, int max) {
            this.min = min;
            this.max = max;
        }

        boolean fits(BigDecimal value) {
            return value.compareTo(BigDecimal.valueOf(min)) >= 0 && value.compareTo(BigDecimal.valueOf(max)) <= 0;
        }
    }

    public record Value(BigDecimal low, BigDecimal high, BigDecimal middle, Integer places, LocalDate date,
                        String whereEn, String whereKh, String sourceEn, String sourceKh, String url) {}

    /** averageUnclear: the source does not say in which form the crop was weighed, so it must not be multiplied by a price. */
    public record Item(String code, String crop, String nameEn, String nameKh, boolean averageUnclear, Value average, Value price, Value market) {}

    public record Numbers(List<Item> items, Value usdRate) {}

    public record Soil(String locationCode, BigDecimal ph, Integer clayPct, Integer sandPct) {}

    public record Row(long id, String kind, String item, String nameEn, String nameKh, Value value, String origin, String status, String note,
                      String createdBy, OffsetDateTime createdAt) {}

    public record Check(String source, OffsetDateTime checkedAt, boolean ok, String message) {}

    public record Choice(String code, String nameEn, String nameKh, List<String> kinds) {}

    public record AdminView(List<Row> current, List<Row> waiting, List<Check> checks, List<Choice> choices) {}

    public record NewValue(String kind, String item, BigDecimal low, BigDecimal high, LocalDate date, String whereEn, String whereKh,
                           String sourceEn, String sourceKh, String url) {}

    // ------------------------------------------------------------------ for everybody

    public Numbers numbers() {
        Map<Kind, Map<CropItem, Value>> now = current();
        List<Item> items = new ArrayList<>();
        for (CropItem item : CropItem.values()) {
            if (!item.sold) continue;
            items.add(new Item(item.name(), item.crop, item.nameEn, item.nameKh, item.averageItem() == CropItem.CORN,
                    now.get(Kind.AVERAGE).get(item.averageItem()), now.get(Kind.PRICE).get(item), now.get(Kind.MARKET).get(item)));
        }
        return new Numbers(items, now.get(Kind.USD_RATE).get(CropItem.USD));
    }

    /** Null values when the map has nothing sure for this commune. A district or province has no single soil. */
    public Soil soil(String code) {
        if (code == null || !code.matches("\\d{2,8}")) throw ApiException.badRequest("Invalid location code");
        String commune = code.length() > 6 ? code.substring(0, 6) : code;
        return jdbc.query("SELECT ph, clay_pct, sand_pct FROM commune_soil WHERE commune_code = ?",
                (rs, i) -> new Soil(code, rs.getBigDecimal("ph"), rs.getInt("clay_pct"), rs.getInt("sand_pct")), commune)
                .stream().findFirst().orElse(new Soil(code, null, null, null));
    }

    /** The same numbers as text for the AI. */
    public String forAi() {
        Map<Kind, Map<CropItem, Value>> now = current();
        StringBuilder text = new StringBuilder("CROP AVERAGES (Cambodia, kg for each harvested hectare, not the user's field):\n");
        now.get(Kind.AVERAGE).forEach((item, v) -> text.append("- ").append(item.nameEn).append(": ").append(plain(v.low()))
                .append(item == CropItem.CORN ? " (the survey does not say grain or cobs)" : "")
                .append(" [").append(v.sourceEn()).append(", ").append(v.date().getYear()).append("]\n"));
        text.append("REPORTED PRICES (riel per kg, NOT today's price):\n");
        LocalDate oldest = today().minusDays(MAX_PRICE_AGE_DAYS);
        for (Kind kind : List.of(Kind.PRICE, Kind.MARKET)) {
            now.get(kind).forEach((item, v) -> {
                if (v.date().isBefore(oldest)) return;
                text.append("- ").append(item.nameEn).append(kind == Kind.PRICE ? ", paid to farmers: " : ", wholesale in town markets: ").append(plain(v.low()));
                if (v.high().compareTo(v.low()) != 0) text.append(" to ").append(plain(v.high()));
                text.append(" on ").append(v.date()).append(" [").append(v.sourceEn()).append("]\n");
            });
        }
        return text.toString();
    }

    // ------------------------------------------------------------------ for administrators

    public AdminView adminView() {
        List<Row> current = rows("""
                SELECT DISTINCT ON (v.kind, v.item) v.*, u.full_name FROM crop_values v LEFT JOIN users u ON u.id = v.created_by
                WHERE v.status = 'ACTIVE' ORDER BY v.kind, v.item, v.value_date DESC, v.id DESC
                """);
        List<Row> waiting = rows("""
                SELECT v.*, u.full_name FROM crop_values v LEFT JOIN users u ON u.id = v.created_by
                WHERE v.status = 'WAITING' ORDER BY v.id DESC LIMIT 100
                """);
        List<Check> checks = jdbc.query("SELECT source, checked_at, ok, message FROM crop_data_checks ORDER BY source",
                (rs, i) -> new Check(rs.getString("source"), rs.getObject("checked_at", OffsetDateTime.class), rs.getBoolean("ok"), rs.getString("message")));
        List<Choice> choices = new ArrayList<>();
        for (CropItem item : CropItem.values()) choices.add(new Choice(item.name(), item.nameEn, item.nameKh, kinds(item).stream().map(Enum::name).toList()));
        return new AdminView(current, waiting, checks, choices);
    }

    public void add(long adminId, NewValue in) {
        CropItem item = CropItem.of(in.item()).orElseThrow(() -> ApiException.badRequest("Choose what the number is about"));
        Kind kind = kinds(item).stream().filter(k -> k.name().equals(in.kind())).findFirst()
                .orElseThrow(() -> ApiException.badRequest("This kind of number does not fit " + item.nameEn));
        BigDecimal low = in.low();
        BigDecimal high = in.high() == null ? low : in.high();
        if (low == null || !kind.fits(low) || !kind.fits(high)) {
            throw ApiException.badRequest("The number must be between %d and %d. Check the unit: riel, or kg per hectare.".formatted(kind.min, kind.max));
        }
        if (high.compareTo(low) < 0) throw ApiException.badRequest("The highest number is below the lowest");
        if (in.date() == null || in.date().isAfter(today())) throw ApiException.badRequest("Choose the day the number is for, not a day in the future");
        if (in.date().isBefore(today().minusYears(10))) throw ApiException.badRequest("This date is more than 10 years ago");
        String source = text(in.sourceEn(), 200);
        if (source == null) throw ApiException.badRequest("Write where the number comes from");
        String sourceKh = text(in.sourceKh(), 200);
        String where = text(in.whereEn(), 120);
        String whereKh = text(in.whereKh(), 120);
        jdbc.update("""
                INSERT INTO crop_values (kind, item, low, high, value_date, where_en, where_kh, source_en, source_kh, source_url, origin, created_by)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'ADMIN', ?)
                """, kind.name(), item.name(), scaled(low), scaled(high), in.date(), where, whereKh == null ? where : whereKh,
                source, sourceKh == null ? source : sourceKh, link(in.url()), adminId);
    }

    public void accept(long adminId, long id) {
        decide(id, "UPDATE crop_values SET status = 'ACTIVE', decided_by = ?, decided_at = now() WHERE id = ? AND status = 'WAITING'", adminId);
    }

    /** Refuses a waiting number, or takes back one that is in use. The number before it is then shown again. */
    public void reject(long adminId, long id) {
        decide(id, "UPDATE crop_values SET status = 'REJECTED', decided_by = ?, decided_at = now() WHERE id = ? AND status <> 'REJECTED'", adminId);
    }

    // ------------------------------------------------------------------ for the imports

    /** One number that an import found. It waits for an administrator when {@code note} says why. */
    record Found(Kind kind, CropItem item, BigDecimal low, BigDecimal high, BigDecimal middle, Integer places, LocalDate date, String note) {}

    /** Returns true when the number is new. One that was refused before does not come back. */
    boolean store(String origin, String source, String url, Found f) {
        Value now = current().get(f.kind()).get(f.item());
        // An older or the same number tells nothing new.
        if (now != null && (now.date().isAfter(f.date()) || (now.date().equals(f.date()) && now.low().compareTo(scaled(f.low())) == 0))) return false;
        return jdbc.update("""
                INSERT INTO crop_values (kind, item, low, high, middle, places, value_date, source_en, source_kh, source_url, origin, status, note)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT DO NOTHING
                """, f.kind().name(), f.item().name(), scaled(f.low()), scaled(f.high()), f.middle() == null ? null : scaled(f.middle()), f.places(), f.date(),
                source, source, url, origin, f.note() == null ? "ACTIVE" : "WAITING", f.note()) == 1;
    }

    void checked(String source, boolean ok, String message) {
        jdbc.update("""
                INSERT INTO crop_data_checks (source, checked_at, ok, message) VALUES (?, now(), ?, ?)
                ON CONFLICT (source) DO UPDATE SET checked_at = EXCLUDED.checked_at, ok = EXCLUDED.ok, message = EXCLUDED.message
                """, source, ok, message.length() > 300 ? message.substring(0, 300) : message);
    }

    boolean neverChecked(String source) {
        return Boolean.FALSE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM crop_data_checks WHERE source = ? AND ok)", Boolean.class, source));
    }

    // ------------------------------------------------------------------ helpers

    private Map<Kind, Map<CropItem, Value>> current() {
        Map<Kind, Map<CropItem, Value>> all = new EnumMap<>(Kind.class);
        for (Kind kind : Kind.values()) all.put(kind, new EnumMap<>(CropItem.class));
        jdbc.query("SELECT DISTINCT ON (kind, item) * FROM crop_values WHERE status = 'ACTIVE' ORDER BY kind, item, value_date DESC, id DESC",
                rs -> {
                    CropItem.of(rs.getString("item")).ifPresent(item -> {
                        try {
                            all.get(Kind.valueOf(rs.getString("kind"))).put(item, value(rs));
                        } catch (java.sql.SQLException ex) {
                            throw new IllegalStateException(ex);
                        }
                    });
                });
        return all;
    }

    private List<Row> rows(String sql) {
        return jdbc.query(sql, (rs, i) -> {
            CropItem item = CropItem.of(rs.getString("item")).orElse(null);
            return new Row(rs.getLong("id"), rs.getString("kind"), rs.getString("item"), item == null ? rs.getString("item") : item.nameEn,
                    item == null ? rs.getString("item") : item.nameKh, value(rs), rs.getString("origin"), rs.getString("status"), rs.getString("note"),
                    rs.getString("full_name"), rs.getObject("created_at", OffsetDateTime.class));
        });
    }

    private static Value value(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new Value(rs.getBigDecimal("low"), rs.getBigDecimal("high"), rs.getBigDecimal("middle"), rs.getObject("places", Integer.class),
                rs.getObject("value_date", LocalDate.class), rs.getString("where_en"), rs.getString("where_kh"),
                rs.getString("source_en"), rs.getString("source_kh"), rs.getString("source_url"));
    }

    private void decide(long id, String sql, long adminId) {
        if (jdbc.update(sql, adminId, id) != 1) throw new ApiException(HttpStatus.CONFLICT, "This number was already decided");
    }

    /** What an administrator can type for an item. Market prices only come from WFP. */
    private static List<Kind> kinds(CropItem item) {
        if (item == CropItem.USD) return List.of(Kind.USD_RATE);
        List<Kind> kinds = new ArrayList<>();
        if (item.sold) kinds.add(Kind.PRICE);
        if (item.averageItem() == item) kinds.add(Kind.AVERAGE);
        return kinds;
    }

    private static String text(String value, int max) {
        if (value == null || value.isBlank()) return null;
        String clean = value.strip().replaceAll("[\\p{Cntrl}]+", " ");
        if (clean.length() > max) throw ApiException.badRequest("This text is too long (at most " + max + " characters)");
        return clean;
    }

    private static String link(String url) {
        try {
            URI uri = URI.create(url == null ? "" : url.strip());
            if ("https".equals(uri.getScheme() == null ? null : uri.getScheme().toLowerCase(Locale.ROOT)) && uri.getHost() != null && uri.toString().length() <= 500) {
                return "https" + uri.toString().substring(5);
            }
        } catch (IllegalArgumentException notALink) {
            // same answer as below
        }
        throw ApiException.badRequest("Paste the full link to the source. It starts with https://");
    }

    private static BigDecimal scaled(BigDecimal value) {
        return value.setScale(2, RoundingMode.HALF_UP);
    }

    private static String plain(BigDecimal value) {
        return value.setScale(0, RoundingMode.HALF_UP).toPlainString();
    }

    static LocalDate today() {
        return LocalDate.now(CAMBODIA);
    }
}
