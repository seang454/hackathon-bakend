package rupp.co.weather.features.agriculture.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import rupp.co.weather.common.exceptions.ApiException;
import rupp.co.weather.features.agriculture.domain.CropProfile;
import rupp.co.weather.features.agriculture.dto.CropProfileDto;
import rupp.co.weather.features.agriculture.dto.DryingWindowDto;
import rupp.co.weather.features.agriculture.dto.FarmingAdvisoryDto;
import rupp.co.weather.features.agriculture.dto.IrrigationAdviceDto;
import rupp.co.weather.features.agriculture.dto.SprayWindowDto;
import rupp.co.weather.features.agriculture.repository.CropProfileRepository;
import rupp.co.weather.features.weather.dto.ForecastDto;
import rupp.co.weather.features.weather.service.WeatherService;
import tools.jackson.databind.JsonNode;

import java.time.LocalDateTime;
import static rupp.co.weather.features.weather.service.ForecastQuality.*;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

/**
 * Turns cached Open-Meteo weather, soil moisture, ET0, VPD, wind, and daylight forecasts
 * into Khmer & English farming advisories (0 extra external API calls).
 */
@Service
@RequiredArgsConstructor
public class AgricultureAdvisoryService {

    static final String NOTICE_EN = "Experimental estimate from a weather model. It does not know your crop's growth stage, your soil, or water you added. Check the field first. For any spray, follow the product label.";
    static final String NOTICE_KH = "ការប៉ាន់ស្មានពិសោធន៍ពីម៉ូដែលអាកាសធាតុ។ វាមិនដឹងពីវគ្គលូតលាស់របស់ដំណាំ ដីរបស់អ្នក ឬទឹកដែលអ្នកបានបញ្ចូលទេ។ សូមពិនិត្យស្រែចម្ការជាមុន។ ពេលបាញ់ថ្នាំ សូមធ្វើតាមស្លាកផលិតផល។";
    /** About 3 miles per hour. Below it, labels ask the user to rule out a temperature inversion, which a forecast cannot do. */
    private static final double CALM_KPH = 5;

    private final CropProfileRepository cropRepository;
    private final WeatherService weatherService;

    public List<CropProfileDto> getAllCrops() {
        return cropRepository.findAllByOrderByCodeAsc().stream()
                .map(CropProfileDto::from)
                .toList();
    }

    public FarmingAdvisoryDto getAdvisory(String locationCode, String cropCode) {
        CropProfile crop = resolveCrop(cropCode);
        ForecastDto forecastDto = weatherService.getForecast(locationCode);
        JsonNode root = checked(forecastDto);
        JsonNode hourly = root.get("hourly");
        JsonNode daily = root.get("daily");
        if (!dated(daily, 1)) daily = null;

        int currentHourIdx = currentHour(hourly);
        IrrigationAdviceDto irrigation = computeIrrigation(crop, hourly, daily, currentHourIdx);
        List<SprayWindowDto> sprayWindows = computeSprayWindows(crop, hourly, currentHourIdx);
        List<DryingWindowDto> dryingWindows = computeDryingWindows(hourly, daily);

        Double currentVpd = hourly == null ? null : value(hourly.get("vapour_pressure_deficit"), currentHourIdx);
        String stressLevel = vpdStressLevel(currentVpd);

        List<String> risksEn = new ArrayList<>();
        List<String> risksKh = new ArrayList<>();
        evaluateFieldRisks(crop, daily, currentVpd, risksEn, risksKh);

        return new FarmingAdvisoryDto(
                forecastDto.locationCode(),
                forecastDto.locationNameEn(),
                forecastDto.locationNameKh(),
                CropProfileDto.from(crop),
                forecastDto.fetchedAt(),
                irrigation,
                sprayWindows,
                dryingWindows,
                stressLevel,
                currentVpd,
                risksEn,
                risksKh,
                true,
                NOTICE_EN,
                NOTICE_KH
        );
    }

    public List<SprayWindowDto> getSprayWindows(String locationCode, String cropCode) {
        CropProfile crop = resolveCrop(cropCode);
        ForecastDto forecastDto = weatherService.getForecast(locationCode);
        JsonNode hourly = checked(forecastDto).get("hourly");
        return computeSprayWindows(crop, hourly, currentHour(hourly));
    }

    public List<DryingWindowDto> getDryingWindows(String locationCode) {
        ForecastDto forecastDto = weatherService.getForecast(locationCode);
        JsonNode root = checked(forecastDto);
        return computeDryingWindows(root.get("hourly"), root.get("daily"));
    }

    private CropProfile resolveCrop(String cropCode) {
        String key = (cropCode == null || cropCode.isBlank()) ? "RICE_WET" : cropCode.trim().toUpperCase();
        return cropRepository.findById(key)
                .orElseThrow(() -> ApiException.notFound("Unknown crop profile: " + key));
    }

    static Double next24HoursRain(JsonNode hourly, int start) {
        if (!continuous(hourly, start, 24)) return null;
        double sum = 0;
        for (int i = start; i < start + 24; i++) {
            Double rain = value(hourly.get("precipitation"), i);
            if (rain == null || rain < 0) return null;
            sum += rain;
        }
        return sum;
    }

    private IrrigationAdviceDto computeIrrigation(CropProfile crop, JsonNode hourly, JsonNode daily, int currentHourIdx) {
        Double todayEt0 = daily == null ? null : value(daily.get("et0_fao_evapotranspiration"), 0);
        Double todayRain = next24HoursRain(hourly, currentHourIdx);
        Double rootMoisture = hourly == null ? null : value(hourly.get("soil_moisture_3_to_9cm"), currentHourIdx);
        // ET0 is a calendar-day total, so the water balance uses rain for the same day, not the next 24 hours.
        Double sameDayRain = daily == null ? null : value(daily.get("precipitation_sum"), 0);
        if (todayRain == null || todayRain < 0 || todayEt0 == null || todayEt0 < 0
                || sameDayRain == null || sameDayRain < 0 || !inRange(rootMoisture, 0, 1)) {
            return new IrrigationAdviceDto("INSUFFICIENT_DATA", todayEt0, todayRain, sameDayRain, rootMoisture,
                    "Live soil data isn't ready yet — check back shortly for watering advice.",
                    "ទិន្នន័យដីផ្ទាល់មិនទាន់រួចរាល់ទេ — សូមពិនិត្យម្ដងទៀតបន្តិចទៀត។");
        }
        double rain = todayRain;
        double et0 = todayEt0;
        double moisture = rootMoisture;

        if (crop.getCode() != null && crop.getCode().startsWith("RICE")) {
            // The model describes open soil. It cannot see water standing in a paddy, so it must not say "water" or "do not water".
            return new IrrigationAdviceDto(
                    "CHECK_WATER_LEVEL", todayEt0, todayRain, sameDayRain, rootMoisture,
                    String.format("Check the water level in your rice field. We cannot see it. The model expects about %.1f mm of water loss today, and %.1f mm of rain in the next 24 hours. How deep the water should be depends on the growth stage: ask your local agriculture officer.", et0, rain),
                    String.format("សូមពិនិត្យកម្ពស់ទឹកក្នុងស្រែ។ យើងមើលមិនឃើញវាទេ។ ម៉ូដែលប៉ាន់ថាថ្ងៃនេះទឹកហួតប្រហែល %.1f ម.ម ហើយភ្លៀង %.1f ម.ម ក្នុង ២៤ ម៉ោងខាងមុខ។ កម្ពស់ទឹកដែលត្រូវការអាស្រ័យលើវគ្គលូតលាស់៖ សូមសួរមន្ត្រីកសិកម្មក្នុងតំបន់។", et0, rain)
            );
        }
        if (rain >= 10.0) {
            return new IrrigationAdviceDto(
                    "SKIP_RAIN_EXPECTED", todayEt0, todayRain, sameDayRain, rootMoisture,
                    String.format("About %.1f mm of rain is expected in the next 24 hours, so you may be able to wait. If the soil is already very dry, do not rely on the forecast.", rain),
                    String.format("ព្យាករណ៍ថានឹងមានភ្លៀងប្រហែល %.1f ម.ម ក្នុង ២៤ ម៉ោងខាងមុខ ដូច្នេះអ្នកអាចរង់ចាំបាន។ បើដីស្ងួតខ្លាំងហើយ កុំពឹងលើការព្យាករណ៍តែមួយមុខ។", rain)
            );
        }
        // A hot day alone is not a reason to water: only soil the model shows as dry is.
        if (moisture < crop.getMinSoilMoisture()) {
            return new IrrigationAdviceDto(
                    "IRRIGATE", todayEt0, todayRain, sameDayRain, rootMoisture,
                    String.format("The weather model shows dry soil, so your crop may need water: water loss today about %.1f mm against %.1f mm of rain, modelled soil moisture %.2f m³/m³. Check your field first, then water early morning or evening.", et0, sameDayRain, moisture),
                    String.format("ម៉ូដែលអាកាសធាតុបង្ហាញថាដីស្ងួត ដូច្នេះដំណាំរបស់អ្នកអាចត្រូវការទឹក៖ ថ្ងៃនេះទឹកហួតប្រហែល %.1f mm ធៀបនឹងភ្លៀង %.1f mm សំណើមដីតាមម៉ូដែល %.2f m³/m³។ សូមពិនិត្យស្រែចម្ការជាមុន រួចស្រោចទឹកពេលព្រឹកព្រលឹម ឬល្ងាច។", et0, sameDayRain, moisture)
            );
        }
        return new IrrigationAdviceDto(
                "OK", todayEt0, todayRain, sameDayRain, rootMoisture,
                "The model does not show dry soil today. It cannot see your field, so check the soil, above all when plants are young or flowering.",
                "ម៉ូដែលមិនបង្ហាញថាដីស្ងួតនៅថ្ងៃនេះទេ។ វាមើលមិនឃើញចម្ការរបស់អ្នកទេ ដូច្នេះសូមពិនិត្យដី ជាពិសេសពេលដំណាំនៅតូច ឬកំពុងចេញផ្កា។"
        );
    }

    /**
     * Three daylight hours that stay inside every limit we can check. Gusts must also stay under the crop's wind limit.
     * A missing value rules the hour out. No time is ever called the best one: the product label decides.
     */
    private List<SprayWindowDto> computeSprayWindows(CropProfile crop, JsonNode hourly, int startIdx) {
        List<SprayWindowDto> windows = new ArrayList<>();
        if (startIdx < 0 || hourly == null || !hourly.has("time")) {
            return windows;
        }
        JsonNode times = hourly.get("time");
        LocalDateTime now = LocalDateTime.now(CAMBODIA).truncatedTo(ChronoUnit.HOURS);
        int end = Math.min(startIdx + 48, times.size());
        int start = startIdx;
        for (int i = startIdx; i < end; i++) {
            if (!now.plusHours(i - startIdx).toString().equals(times.path(i).asString("")) || !sprayable(crop, hourly, i)) {
                start = i + 1;
                continue;
            }
            if (i - start < 2) continue;
            double windSum = 0, gust = 0, rain = 0, tempSum = 0;
            for (int h = start; h <= i; h++) {
                windSum += value(hourly.get("wind_speed_10m"), h);
                gust = Math.max(gust, value(hourly.get("wind_gusts_10m"), h));
                rain = Math.max(rain, value(hourly.get("precipitation_probability"), h));
                tempSum += value(hourly.get("temperature_2m"), h);
            }
            windows.add(new SprayWindowDto(times.get(start).asString(), now.plusHours(i - startIdx + 1).toString(),
                    round1(windSum / 3), round1(gust), rain, round1(tempSum / 3), "WITHIN_LIMITS"));
            start = i + 1;
        }
        return windows;
    }

    private static boolean sprayable(CropProfile crop, JsonNode hourly, int hour) {
        Double wind = value(hourly.get("wind_speed_10m"), hour);
        Double gust = value(hourly.get("wind_gusts_10m"), hour);
        Double rain = value(hourly.get("precipitation_probability"), hour);
        Double temp = value(hourly.get("temperature_2m"), hour);
        Double daylight = value(hourly.get("is_day"), hour);
        return inRange(wind, CALM_KPH, crop.getMaxSprayWindKph()) && inRange(gust, 0, crop.getMaxSprayWindKph())
                && inRange(rain, 0, 100) && rain < 20 && temp != null && temp <= crop.getMaxTempC()
                && daylight != null && daylight == 1;
    }

    private List<DryingWindowDto> computeDryingWindows(JsonNode hourly, JsonNode daily) {
        List<DryingWindowDto> result = new ArrayList<>();
        if (daily == null || !daily.has("time")) {
            return result;
        }
        JsonNode dates = daily.get("time");
        JsonNode sunrises = daily.get("sunrise");
        JsonNode sunsets = daily.get("sunset");
        JsonNode daylights = daily.get("daylight_duration");
        JsonNode rainProbs = daily.get("precipitation_probability_max");
        JsonNode rainSums = daily.get("precipitation_sum");
        JsonNode humidities = hourly != null ? hourly.get("relative_humidity_2m") : null;

        int days = Math.min(5, dates.size());
        day: for (int d = 0; d < days; d++) {
            if (!dated(daily, d + 1) || hourly == null) continue;
            Double rainProb = value(rainProbs, d);
            Double rainMm = value(rainSums, d);
            Double duration = value(daylights, d);
            if (!inRange(rainProb, 0, 100) || rainMm == null || rainMm < 0 || !inRange(duration, 1, 86400)) continue;
            double daylightHrs = round1(duration / 3600.0);
            double humSum = 0;
            LocalDateTime midnight = java.time.LocalDate.now(CAMBODIA).plusDays(d).atStartOfDay();
            for (int h = 9; h <= 16; h++) {
                int idx = d * 24 + h;
                Double humidity = value(humidities, idx);
                if (!inRange(humidity, 0, 100)
                        || !midnight.plusHours(h).toString().equals(hourly.path("time").path(idx).asString(""))) continue day;
                humSum += humidity;
            }
            double avgHum = round1(humSum / 8);
            String rating;
            String adviceEn;
            String adviceKh;
            if (rainMm < 0.5 && rainProb <= 15.0 && avgHum <= 65.0) {
                rating = "IDEAL";
                adviceEn = String.format("Good sun-drying day for rice, corn, cassava, or pepper (dry air, %.0f%% chance of rain).", rainProb);
                adviceKh = String.format("ថ្ងៃល្អសម្រាប់ហាលស្រូវ ពោត ដំឡូងមី ឬម្រេច (ខ្យល់ស្ងួត ឱកាសភ្លៀង %.0f%%)។", rainProb);
            } else if (rainMm < 2.0 && rainProb <= 35.0) {
                rating = "MODERATE";
                adviceEn = "Usable for drying, but keep tarps ready in case brief showers develop.";
                adviceKh = "អាចហាលកសិផលបាន ប៉ុន្តែគួរត្រៀមតង់គ្របការពារភ្លៀងរលឹម។";
            } else {
                rating = "POOR";
                adviceEn = String.format("Not a good day to dry crops outdoors: %.0f%% chance of rain, about %.1f mm.", rainProb, rainMm);
                adviceKh = String.format("មិនគួរហាលកសិផលក្រៅផ្ទះទេ៖ ឱកាសភ្លៀង %.0f%% ប្រហែល %.1f ម.ម។", rainProb, rainMm);
            }

            result.add(new DryingWindowDto(
                    dates.get(d).asString(),
                    stringAt(sunrises, d),
                    stringAt(sunsets, d),
                    daylightHrs,
                    rainProb,
                    rainMm,
                    avgHum,
                    rating,
                    adviceEn,
                    adviceKh
            ));
        }
        return result;
    }

    private void evaluateFieldRisks(
            CropProfile crop, JsonNode daily, Double currentVpd,
            List<String> risksEn, List<String> risksKh
    ) {
        if (daily == null) return;
        JsonNode rainSums = daily.get("precipitation_sum");
        JsonNode maxTemps = daily.get("temperature_2m_max");

        double total7dRain = 0;
        double maxDayRain = 0;
        double peakTemp = 0;

        boolean complete = dated(daily, 7);
        for (int i = 0; i < 7; i++) {
            Double r = value(rainSums, i);
            if (r == null || r < 0) complete = false;
            else {
                total7dRain += r;
                maxDayRain = Math.max(maxDayRain, r);
            }
            Double t = value(maxTemps, i);
            if (t != null) peakTemp = Math.max(peakTemp, t);
        }

        if (maxDayRain >= 30.0) {
            risksEn.add(String.format("Heavy rain risk (up to %.1f mm/day): check field drainage to prevent waterlogging.", maxDayRain));
            risksKh.add(String.format("ហានិភ័យភ្លៀងធ្លាក់ខ្លាំង (រហូតដល់ %.1f ម.ម/ថ្ងៃ)៖ សូមពិនិត្យប្រព័ន្ធបង្ហូរទឹកក្នុងស្រែចម្ការ។", maxDayRain));
        }
        if (complete && total7dRain < 2.0) {
            risksEn.add("Dry 7-day stretch ahead (< 2 mm total rain): plan irrigation reserves.");
            risksKh.add("រយៈពេល ៧ ថ្ងៃខាងមុខមិនសូវមានភ្លៀង (< ២ ម.ម)៖ សូមរៀបចំទឹកស្រោចស្រពទុកជាមុន។");
        }
        if (peakTemp > crop.getMaxTempC()) {
            risksEn.add(String.format("Heat stress warning: forecasted %.1f°C exceeds ideal max (%.1f°C) for %s.", peakTemp, crop.getMaxTempC(), crop.getNameEn()));
            risksKh.add(String.format("ការព្រមានពីកម្តៅខ្លាំង៖ សីតុណ្ហភាព %.1f°C លើសកម្រិតល្អសម្រាប់ %s។", peakTemp, crop.getNameKh()));
        }
        if (currentVpd != null && currentVpd >= 2.0) {
            risksEn.add(String.format("The air is very dry now (VPD %.2f kPa): crops lose water quickly. Check the soil or the water level today.", currentVpd));
            risksKh.add(String.format("ឥឡូវនេះខ្យល់ស្ងួតខ្លាំង (VPD %.2f kPa)៖ ដំណាំឆាប់ខ្វះទឹក។ សូមពិនិត្យដី ឬកម្ពស់ទឹកនៅថ្ងៃនេះ។", currentVpd));
        }
    }

    private String vpdStressLevel(Double vpd) {
        if (vpd == null) return "UNKNOWN";
        if (vpd >= 2.0) return "HIGH";
        if (vpd >= 1.5) return "MODERATE";
        return "LOW";
    }

    private JsonNode checked(ForecastDto forecast) {
        if (!usable(forecast)) throw ApiException.serviceUnavailable("Live forecast data is updating — please try again in a moment.");
        return forecast.forecast();
    }

    private String stringAt(JsonNode arr, int idx) {
        if (arr != null && arr.isArray() && idx < arr.size() && !arr.get(idx).isNull()) {
            return arr.get(idx).asString();
        }
        return null;
    }

    private double round1(double v) {
        return Math.round(v * 10.0) / 10.0;
    }
}
