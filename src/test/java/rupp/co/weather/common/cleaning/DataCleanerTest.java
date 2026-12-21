package rupp.co.weather.common.cleaning;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class DataCleanerTest {

    @Test
    void normalizeAdminCodeRestoresLeadingZero() {
        assertEquals("01", DataCleaner.normalizeAdminCode("1"));
        assertEquals("01020101", DataCleaner.normalizeAdminCode("1020101"));
        assertEquals("12010101", DataCleaner.normalizeAdminCode("12010101"));
    }

    @Test
    void parseCoordinateConvertsDmsAndChecksCambodiaBounds() {
        Double lat = DataCleaner.parseCoordinate("11° 33' 08\" N", DataCleaner.Axis.LAT);
        Double lng = DataCleaner.parseCoordinate("104° 55' 57\" E", DataCleaner.Axis.LNG);
        assertEquals(11.552222, lat);
        assertEquals(104.9325, lng);

        assertNull(DataCleaner.parseCoordinate("45.0", DataCleaner.Axis.LAT));
        assertNull(DataCleaner.parseCoordinate("10.0", DataCleaner.Axis.LNG));
    }

    @Test
    void cleanTextNormalizesSpacesAndMissingTokens() {
        assertEquals("Phnom Penh", DataCleaner.cleanText("  Phnom   Penh  "));
        assertNull(DataCleaner.cleanText("Not found"));
        assertNull(DataCleaner.cleanText("   "));
    }
}
