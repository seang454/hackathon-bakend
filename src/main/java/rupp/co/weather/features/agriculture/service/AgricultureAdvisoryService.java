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
                risksKh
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
        if (todayRain == null || todayRain < 0 || todayEt0 == null || todayEt0 < 0
                || !inRange(rootMoisture, 0, 1)) {
            return new IrrigationAdviceDto("INSUFFICIENT_DATA", todayEt0, todayRain, rootMoisture,
                    "Insufficient data for irrigation advice.", "ទិន្នន័យមិនគ្រប់គ្រាន់សម្រាប់ការណែនាំអំពីការស្រោចទឹក។");
        }
        double rain = todayRain;
        double et0 = todayEt0;
        double moisture = rootMoisture;

        if (rain >= 10.0) {
            return new IrrigationAdviceDto(
                    "SKIP_RAIN_EXPECTED", todayEt0, todayRain, rootMoisture,
                    String.format("Skip irrigation today — %.1f mm of rain is forecasted.", rain),
                    String.format("មិនបាច់ស្រោចទឹកថ្ងៃនេះទេ — ព្យាករណ៍ថានឹងមានភ្លៀង %.1f ម.ម។", rain)
            );
        }
        if (moisture < crop.getMinSoilMoisture() || (et0 - rain) > crop.getDailyWaterNeedMm() * 0.6) {
            return new IrrigationAdviceDto(
                    "IRRIGATE", todayEt0, todayRain, rootMoisture,
                    String.format("Irrigate early morning or evening — water loss (ET0 %.1f mm) exceeds expected rain (%.1f mm) and soil moisture is %.3f m³/m³.", et0, rain, moisture),
                    String.format("គួរស្រោចទឹកពេលព្រឹកព្រលឹម ឬពេលល្ងាច — ការបាត់បង់ទឹក (ET0 %.1f ម.ម) ខ្ពស់ជាងភ្លៀង (%.1f ម.ម)។", et0, rain)
            );
        }
        return new IrrigationAdviceDto(
                "OK", todayEt0, todayRain, rootMoisture,
                "Soil moisture and water balance look adequate today — monitor again tomorrow.",
                "សំណើមដីមានភាពសមស្របសម្រាប់ថ្ងៃនេះ — សូមតាមដានម្តងទៀតនៅថ្ងៃស្អែក។"
        );
    }

    private List<SprayWindowDto> computeSprayWindows(CropProfile crop, JsonNode hourly, int startIdx) {
        List<SprayWindowDto> windows = new ArrayList<>();
        if (startIdx < 0 || hourly == null || !hourly.has("time")) {
            return windows;
        }
        JsonNode times = hourly.get("time");
        JsonNode winds = hourly.get("wind_speed_10m");
        JsonNode rainProbs = hourly.get("precipitation_probability");
        JsonNode temps = hourly.get("temperature_2m");

        int maxHours = Math.min(startIdx + 48, times.size() - 2);
        LocalDateTime now = LocalDateTime.now(CAMBODIA).truncatedTo(ChronoUnit.HOURS);
        window: for (int i = startIdx; i < maxHours; i += 3) {
            double windSum = 0;
            double maxRain = 0;
            double tempSum = 0;
            for (int j = i; j < i + 3; j++) {
                Double wind = value(winds, j);
                Double probability = value(rainProbs, j);
                Double temp = value(temps, j);
                if (!now.plusHours(j - startIdx).toString().equals(times.path(j).asString(""))
                        || !inRange(wind, 0, crop.getMaxSprayWindKph()) || !inRange(probability, 0, 100)
                        || temp == null || temp > crop.getMaxTempC()) continue window;
                windSum += wind;
                maxRain = Math.max(maxRain, probability);
                tempSum += temp;
            }
            double avgWind = round1(windSum / 3.0);
            double avgTemp = round1(tempSum / 3.0);

            if (avgWind <= crop.getMaxSprayWindKph() && maxRain < 20.0 && avgTemp <= crop.getMaxTempC()) {
                String rating = (avgWind <= 8.0 && maxRain < 10.0) ? "OPTIMAL" : "GOOD";
                windows.add(new SprayWindowDto(
                        times.get(i).asString(),
                        now.plusHours(i - startIdx + 3).toString(),
                        avgWind,
                        maxRain,
                        avgTemp,
                        rating
                ));
            }
        }
        return windows;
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
                adviceEn = "Ideal sun-drying day for rice, corn, cassava, or pepper (dry air, low rain risk).";
                adviceKh = "ថ្ងៃល្អបំផុតសម្រាប់ហាលស្រូវ ពោត ដំឡូងមី ឬម្រេច (ខ្យល់ស្ងួត និងគ្មានភ្លៀង)។";
            } else if (rainMm < 2.0 && rainProb <= 35.0) {
                rating = "MODERATE";
                adviceEn = "Usable for drying, but keep tarps ready in case brief showers develop.";
                adviceKh = "អាចហាលកសិផលបាន ប៉ុន្តែគួរត្រៀមតង់គ្របការពារភ្លៀងរលឹម។";
            } else {
                rating = "POOR";
                adviceEn = "Avoid outdoor crop drying — rain or high humidity is expected.";
                adviceKh = "មិនគួរហាលកសិផលក្រៅផ្ទះទេ — អាចមានភ្លៀង ឬសំណើមខ្ពស់។";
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
            risksEn.add(String.format("High vapour pressure deficit (%.2f kPa): crops lose moisture rapidly during midday.", currentVpd));
            risksKh.add(String.format("សម្ពាធចំហាយទឹកស្ងួតខ្ពស់ (%.2f kPa)៖ ដំណាំបាត់បង់ទឹកលឿននៅពេលថ្ងៃត្រង់។", currentVpd));
        }
    }

    private String vpdStressLevel(Double vpd) {
        if (vpd == null) return "UNKNOWN";
        if (vpd >= 2.0) return "HIGH";
        if (vpd >= 1.5) return "MODERATE";
        return "LOW";
    }

    private JsonNode checked(ForecastDto forecast) {
        if (!usable(forecast)) throw ApiException.serviceUnavailable("A fresh forecast is required for farming advice");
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
