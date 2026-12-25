package rupp.co.weather.features.cropdata;

import org.junit.jupiter.api.Test;
import rupp.co.weather.features.cropdata.CropNumberService.Found;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

/** Small files in the format of the two sources. Nothing is downloaded. */
class CropDataImporterTest {

    private static final String WFP_HEAD = "date,admin1,market,commodity,unit,priceflag,pricetype,currency,price,usdprice\n";

    private static List<Found> prices(String rows) throws IOException {
        return CropDataImporter.marketPrices(new ByteArrayInputStream((WFP_HEAD + rows).getBytes(StandardCharsets.UTF_8)));
    }

    private static String day(String date, String crop, String type, int... prices) {
        StringBuilder rows = new StringBuilder();
        for (int p : prices) rows.append(date).append(",Battambang,Market,").append(crop).append(",KG,aggregate,").append(type).append(",KHR,").append(p).append(",0.5\n");
        return rows.toString();
    }

    @Test void theNewestWholesalePriceOfAllMarketsIsUsed() throws IOException {
        var found = prices(day("2026-06-15", "Bananas (ripe)", "Wholesale", 2000, 2100, 2200)
                + day("2026-09-15", "Bananas (ripe)", "Wholesale", 3500, 1250, 2000, 2400)
                + day("2026-09-15", "Bananas (ripe)", "Retail", 9000, 9000, 9000)
                + day("2026-09-15", "\"Rice (mixed, low quality)\"", "Wholesale", 1650, 2000, 2300));
        assertEquals(1, found.size());
        Found banana = found.getFirst();
        assertEquals(CropItem.BANANA, banana.item());
        assertEquals(LocalDate.of(2026, 9, 15), banana.date());
        assertEquals(List.of("1250", "2200.00", "3500"), List.of(banana.low().toString(), banana.middle().toString(), banana.high().toString()));
        assertEquals(4, banana.places());
        assertNull(banana.note());
    }

    @Test void strangePricesWaitAndFewMarketsAreSkipped() throws IOException {
        var jump = prices(day("2026-06-15", "Eggplants", "Wholesale", 2000, 2000, 2000) + day("2026-09-15", "Eggplants", "Wholesale", 20000, 20000, 20000));
        assertTrue(jump.getFirst().note().contains("2000 to 20000"), jump.getFirst().note());
        var fall = prices(day("2026-06-15", "Eggplants", "Wholesale", 2000, 2000, 2000) + day("2026-09-15", "Eggplants", "Wholesale", 500, 500, 500));
        assertNotNull(fall.getFirst().note());
        assertNotNull(prices(day("2026-09-15", "Eggplants", "Wholesale", 1, 2, 3)).getFirst().note());
        // Two markets say little, so the older survey with three markets is used.
        var few = prices(day("2026-06-15", "Eggplants", "Wholesale", 2000, 2100, 2200) + day("2026-09-15", "Eggplants", "Wholesale", 2500, 2600));
        assertEquals(LocalDate.of(2026, 6, 15), few.getFirst().date());
    }

    @Test void badLinesAreSkippedAndAnUnknownFormatIsRefused() throws IOException {
        assertEquals(3, prices("broken\n" + day("2026-09-15", "Eggplants", "Wholesale", 2000, 2100, 2200)
                + "not-a-date,x,m,Eggplants,KG,a,Wholesale,KHR,2000,1\n2026-09-15,x,m,Eggplants,KG,a,Wholesale,KHR,,1\n2999-01-01,x,m,Eggplants,KG,a,Wholesale,KHR,2000,1\n")
                .getFirst().places());
        for (String file : List.of("", "<html>error</html>", "date,commodity\n1,2\n")) {
            assertThrows(IOException.class, () -> CropDataImporter.marketPrices(new ByteArrayInputStream(file.getBytes(StandardCharsets.UTF_8))));
        }
        assertEquals(List.of("a", "b, \"c\"", "", "d"), CropDataImporter.cells("a,\"b, \"\"c\"\"\",,d"));
    }

    private static List<Found> averages(String table) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry("Production_Crops_Livestock_E_Flags.csv"));
            zip.write("Flag,Description\n".getBytes(StandardCharsets.UTF_8));
            zip.putNextEntry(new ZipEntry("Production_Crops_Livestock_E_Asia.csv"));
            zip.write(("Area Code,Area,Item Code,Item,Element,Unit,Y2024,Y2024F,Y2024N,Y2025,Y2025F,Y2025N\n" + table).getBytes(StandardCharsets.UTF_8));
        }
        return CropDataImporter.averages(new ByteArrayInputStream(bytes.toByteArray()));
    }

    @Test void onlyRealFaoNumbersForCambodiaAreProposed() throws IOException {
        var found = averages("""
                115,Cambodia,236,"Soya beans",Yield,kg/ha,1457.1,X,,1500.5,X,
                115,Cambodia,242,"Groundnuts, excluding shelled",Yield,kg/ha,1200,X,,2400,E,
                115,Cambodia,289,Sesame seed,Yield,kg/ha,769.2,E,,,,
                115,Cambodia,125,"Cassava, fresh",Yield,kg/ha,23839.6,X,,23900,X,
                115,Cambodia,236,"Soya beans",Production,t,9,X,,9,X,
                216,Thailand,236,"Soya beans",Yield,kg/ha,1700,X,,1700,X,
                """);
        assertEquals(2, found.size(), found.toString());
        assertEquals(new BigDecimal("1500.5"), found.get(0).low());
        assertEquals(LocalDate.of(2025, 12, 31), found.get(0).date());
        assertEquals(new BigDecimal("1200"), found.get(1).low(), "the estimate of 2025 is skipped");
        assertTrue(found.stream().allMatch(f -> f.note() != null), "an average always waits for an administrator");
        assertThrows(IOException.class, () -> CropDataImporter.averages(new ByteArrayInputStream("not a zip".getBytes())));
    }
}
