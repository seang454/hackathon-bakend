package rupp.co.weather.features.location.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Externalized DataEF dataset IDs and sync pacing settings from application.yaml.
 */
@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "app.dataef")
public class DataEfLocationProperties {

    private String baseUrl = "https://data.mef.gov.kh";
    private long requestDelayMs = 500;
    private int pageSize = 200;
    private boolean syncOnStartup = true;
    private Datasets datasets = new Datasets();

    @Getter
    @Setter
    public static class Datasets {
        private String provinces = "pd_66a8603700604c000123e144";
        private String districts = "pd_66a8603800604c000123e145";
        private String communes = "pd_66a8603900604c000123e146";
        private String villages = "pd_66a8603a00604c000123e147";
        private String provinceBoundaries = "pd_66c2f42249eb6c00013c1383";
        private String districtBoundaries = "pd_66c2f6a149eb6c00013c1384";
        private String communeBoundaries = "pd_66c2f89949eb6c00013c1385";
        private Map<String, String> provinceCoords = new LinkedHashMap<>();
    }
}
