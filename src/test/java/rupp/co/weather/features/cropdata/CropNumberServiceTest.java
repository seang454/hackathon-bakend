package rupp.co.weather.features.cropdata;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import rupp.co.weather.common.exceptions.ApiException;
import rupp.co.weather.features.cropdata.CropNumberService.Found;
import rupp.co.weather.features.cropdata.CropNumberService.Item;
import rupp.co.weather.features.cropdata.CropNumberService.Kind;
import rupp.co.weather.features.cropdata.CropNumberService.NewValue;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.*;

@Testcontainers(disabledWithoutDocker = true)
class CropNumberServiceTest {

    @Container
    static PostgreSQLContainer postgres = new PostgreSQLContainer(DockerImageName.parse("pgvector/pgvector:pg17").asCompatibleSubstituteFor("postgres"));
    static JdbcTemplate db;
    static CropNumberService numbers;
    static long admin;

    @BeforeAll static void migrate() {
        var source = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        Flyway.configure().dataSource(source).locations("classpath:db/migration").load().migrate();
        db = new JdbcTemplate(source);
        numbers = new CropNumberService(db);
        admin = db.queryForObject("INSERT INTO users (full_name, email, password_hash, role, created_at) VALUES ('Boss', 'boss@example.test', 'x', 'ROLE_ADMIN', now()) RETURNING id", Long.class);
    }

    private static Item item(CropItem code) {
        return numbers.numbers().items().stream().filter(i -> i.code().equals(code.name())).findFirst().orElseThrow();
    }

    private static NewValue typed(String kind, CropItem item, Object low, Object high, LocalDate date, String source, String url) {
        return new NewValue(kind, item.name(), low == null ? null : new BigDecimal(low.toString()), high == null ? null : new BigDecimal(high.toString()), date, null, null, source, null, url);
    }

    @Test void theNumbersOfTheWebsiteAreThereFromTheStart() {
        assertEquals(6560, item(CropItem.MANGO).average().low().intValue());
        assertEquals(3200, item(CropItem.RICE_OM).average().low().intValue());
        assertEquals(2360, item(CropItem.RICE_SENKRAOB).average().low().intValue());
        assertEquals(12690, item(CropItem.CASSAVA_FAR).average().low().intValue());
        assertTrue(item(CropItem.CORN_COB).averageUnclear());
        assertNull(item(CropItem.PEPPER).average());
        assertEquals(4084, numbers.numbers().usdRate().low().intValue());
        assertTrue(numbers.numbers().items().stream().noneMatch(i -> i.code().equals("RICE_ORDINARY")), "only things that are sold");
        for (Item i : numbers.numbers().items()) {
            for (var v : new CropNumberService.Value[]{i.average(), i.price()}) if (v != null) assertTrue(v.url().startsWith("https://") && !v.sourceKh().isBlank() && v.date() != null, i.code());
        }
    }

    @Test void anAdministratorChangesANumberAndCanTakeItBack() {
        LocalDate today = CropNumberService.today();
        numbers.add(admin, typed("PRICE", CropItem.JACKFRUIT, 1500, 1800, today, "  My\nbuyer ", "https://example.test/a"));
        assertEquals(1500, item(CropItem.JACKFRUIT).price().low().intValue());
        assertEquals("My buyer", item(CropItem.JACKFRUIT).price().sourceKh());
        numbers.add(admin, typed("PRICE", CropItem.JACKFRUIT, 1600, null, today, "Second", "https://example.test/b"));
        assertEquals(1600, item(CropItem.JACKFRUIT).price().high().intValue());
        var row = numbers.adminView().current().stream().filter(r -> r.item().equals("JACKFRUIT") && r.kind().equals("PRICE")).findFirst().orElseThrow();
        assertEquals("Boss", row.createdBy());
        numbers.reject(admin, row.id());
        assertEquals(1500, item(CropItem.JACKFRUIT).price().low().intValue(), "the number before it is shown again");
        assertThrows(ApiException.class, () -> numbers.reject(admin, row.id()));
        assertThrows(ApiException.class, () -> numbers.accept(admin, row.id()));
    }

    @Test void typingMistakesAreRefused() {
        LocalDate today = CropNumberService.today();
        for (NewValue bad : new NewValue[]{
                typed("PRICE", CropItem.MANGO, 0.5, null, today, "s", "https://a.test"), typed("PRICE", CropItem.MANGO, null, null, today, "s", "https://a.test"),
                typed("PRICE", CropItem.MANGO, 2000, 1000, today, "s", "https://a.test"), typed("PRICE", CropItem.MANGO, 2000, null, today.plusDays(1), "s", "https://a.test"),
                typed("PRICE", CropItem.MANGO, 2000, null, null, "s", "https://a.test"), typed("PRICE", CropItem.MANGO, 2000, null, today, " ", "https://a.test"),
                typed("PRICE", CropItem.MANGO, 2000, null, today, "s", "javascript:alert(1)"), typed("PRICE", CropItem.MANGO, 2000, null, today, "s", "http://a.test"),
                typed("PRICE", CropItem.MANGO, 2000, null, today, "s", null), typed("MARKET", CropItem.MANGO, 2000, null, today, "s", "https://a.test"),
                typed("PRICE", CropItem.RICE_ORDINARY, 2000, null, today, "s", "https://a.test"), typed("AVERAGE", CropItem.RICE_OM, 2000, null, today, "s", "https://a.test"),
                typed("USD_RATE", CropItem.USD, 41, null, today, "s", "https://a.test"), typed("PRICE", CropItem.MANGO, 2000, null, today, "x".repeat(201), "https://a.test")}) {
            assertThrows(ApiException.class, () -> numbers.add(admin, bad), bad.toString());
        }
        assertNull(item(CropItem.MANGO).price());
    }

    @Test void anImportAddsOnlyWhatIsNewAndARefusedNumberStaysAway() {
        LocalDate day = LocalDate.of(2026, 9, 15);
        var good = new Found(Kind.MARKET, CropItem.BANANA, new BigDecimal(1250), new BigDecimal(3500), new BigDecimal(2200), 15, day, null);
        assertTrue(numbers.store("WFP", "WFP", "https://a.test", good));
        assertFalse(numbers.store("WFP", "WFP", "https://a.test", good));
        assertEquals(2200, item(CropItem.BANANA).market().middle().intValue());
        assertEquals(15, item(CropItem.BANANA).market().places());
        assertFalse(numbers.store("WFP", "WFP", "https://a.test", new Found(Kind.MARKET, CropItem.BANANA, BigDecimal.valueOf(900), BigDecimal.valueOf(900), null, 5, day.minusDays(90), null)));

        var same = new Found(Kind.AVERAGE, CropItem.SOYBEAN, new BigDecimal("1457.1"), new BigDecimal("1457.1"), null, null, LocalDate.of(2024, 12, 31), "FAO");
        assertFalse(numbers.store("FAOSTAT", "FAO", "https://a.test", same), "the number in use is not proposed again");
        var next = new Found(Kind.AVERAGE, CropItem.SOYBEAN, new BigDecimal("1600"), new BigDecimal("1600"), null, null, LocalDate.of(2025, 12, 31), "FAO");
        assertTrue(numbers.store("FAOSTAT", "FAO", "https://a.test", next));
        assertEquals(1457, item(CropItem.SOYBEAN).average().low().intValue(), "farmers do not see it yet");
        assertFalse(numbers.forAi().contains("1600"), "nor does the AI");
        long id = numbers.adminView().waiting().getFirst().id();
        numbers.reject(admin, id);
        assertFalse(numbers.store("FAOSTAT", "FAO", "https://a.test", next));
        assertTrue(numbers.adminView().waiting().isEmpty());
        numbers.store("FAOSTAT", "FAO", "https://a.test", new Found(Kind.AVERAGE, CropItem.SOYBEAN, new BigDecimal("1650"), new BigDecimal("1650"), null, null, LocalDate.of(2025, 12, 31), "FAO"));
        numbers.accept(admin, numbers.adminView().waiting().getFirst().id());
        assertEquals(1650, item(CropItem.SOYBEAN).average().low().intValue());
    }

    @Test void aSourceThatFailsChangesNothingAndIsReported() {
        var before = numbers.numbers();
        new CropDataImporter(numbers, "http://127.0.0.1:1/none", "http://127.0.0.1:1/none").importMarketPrices();
        var check = numbers.adminView().checks().stream().filter(c -> c.source().equals("WFP")).findFirst().orElseThrow();
        assertFalse(check.ok());
        assertTrue(numbers.neverChecked("WFP"), "it is tried again at the next start");
        assertEquals(before.usdRate(), numbers.numbers().usdRate());
    }

    @Test void theAiGetsAveragesAndPricesWithTheirDate() {
        numbers.add(admin, typed("PRICE", CropItem.ORANGE, 3000, null, CropNumberService.today().minusDays(CropNumberService.MAX_PRICE_AGE_DAYS + 1), "Old", "https://a.test"));
        String text = numbers.forAi();
        assertTrue(text.contains("- Mango: 6560 [Cambodia Agriculture Survey 2024"), text);
        assertTrue(text.contains("- Corn: 5720 (the survey does not say grain or cobs)"), text);
        assertTrue(text.contains("- OM, wet paddy, paid to farmers: 920 to 1020 on 2026-07-31"), text);
        assertFalse(text.contains("Orange, paid to farmers"), "a price older than a year is left out");
    }

    @Test void soilIsKnownPerCommuneOnly() {
        var bavel = numbers.soil("020401");
        assertEquals("6.0", bavel.ph().toString());
        assertEquals(32, bavel.clayPct());
        assertEquals(bavel.ph(), numbers.soil("02040101").ph(), "a village has the soil of its commune");
        assertNull(numbers.soil("0204").ph());
        assertNull(numbers.soil("120101").ph());
        assertThrows(ApiException.class, () -> numbers.soil("x' OR 1=1"));
        assertEquals(0, db.queryForObject("SELECT count(*) FROM commune_soil WHERE ph NOT BETWEEN 3 AND 9 OR clay_pct + sand_pct > 100", Integer.class));
        assertEquals(1554, db.queryForObject("SELECT count(*) FROM commune_soil", Integer.class));
    }
}
