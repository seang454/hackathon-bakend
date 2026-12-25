package rupp.co.weather.features.alerts.safety;

import org.springframework.stereotype.Component;
import org.springframework.web.util.HtmlUtils;
import rupp.co.weather.features.alerts.domain.WeatherAlert;
import rupp.co.weather.features.alerts.safety.AlertEvidence.Kind;
import rupp.co.weather.features.alerts.safety.AlertEvidence.Reading;
import rupp.co.weather.features.alerts.safety.AlertSeverityPolicy.UvCategory;

import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;

import static rupp.co.weather.features.weather.service.ForecastQuality.CAMBODIA;

/** Writes every factual sentence from validated evidence. No other class may format a measurement. */
@Component
public class AlertMessageRenderer {

    public static final String DISCLAIMER = "ការព្រមានពិសោធន៍ មិនមែនការព្រមានផ្លូវការទេ · "
            + "Experimental advisory, not an official warning. Follow MOWRAM / NCDM.";
    public static final String ADVICE_URL = "https://weather-forecast.seang.shop/advice";

    /** Checked on 2026-12-24. ncdm.gov.kh is left out because it currently shows a suspended-hosting page. */
    public record OfficialLink(String label, String url) {
    }

    public static final List<OfficialLink> OFFICIAL_LINKS = List.of(
            new OfficialLink("MOWRAM", "https://mowram.gov.kh"),
            new OfficialLink("Cambodia Meteorology", "https://www.cambodiameteo.com"),
            new OfficialLink("MRC flood forecast", "https://ffw.mrcmekong.org"));

    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm", Locale.ROOT);
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT);

    public record Content(String happeningKh, String happeningEn, String impactKh, String impactEn,
                          String solutionKh, String solutionEn) {
    }

    public record CropName(String en, String kh) {
    }

    // ------------------------------------------------------------------ measurements

    public static String format(Reading r) {
        String pattern = switch (r.metric()) {
            case "SOIL_MOISTURE" -> "%.2f";
            case "DISCHARGE_M3S" -> "%,.0f";
            case "HUMIDITY_PCT", "RAIN_PROBABILITY_PCT" -> "%.0f";
            default -> "%.1f";
        };
        String number = String.format(Locale.ROOT, pattern, r.value());
        if ("UV Index".equals(r.unit())) return "UV Index " + number;
        return "%".equals(r.unit()) ? number + "%" : number + " " + r.unit();
    }

    static String period(Reading r, boolean en) {
        if (r.periodMinutes() == null) return en ? "period not stated by the provider" : "ប្រភពមិនបានបញ្ជាក់រយៈពេល";
        return switch (r.periodMinutes()) {
            case 0 -> en ? "at that time" : "នៅពេលនោះ";
            case 60 -> en ? "over the preceding hour" : "ក្នុងមួយម៉ោងមុន";
            case 480 -> en ? "average 09:00–16:00" : "មធ្យម 09:00–16:00";
            default -> en ? "for the day" : "សម្រាប់ថ្ងៃនេះ";
        };
    }

    public static String title(String metric, AlertType type, boolean en) {
        if (type == AlertType.PERSONAL_REMINDER) return en ? "Your weather reminder" : "ការរំលឹកអាកាសធាតុរបស់អ្នក";
        return switch (metric) {
            case "PRECIP_MM" -> en ? "Heavy rain" : "ភ្លៀងធ្លាក់ខ្លាំង";
            case "GUST_KPH" -> en ? "Strong wind gusts" : "ខ្យល់កន្ត្រាក់ខ្លាំង";
            case "WIND_KPH" -> en ? "Wind speed" : "ល្បឿនខ្យល់";
            case "TEMP_C" -> en ? "High temperature" : "សីតុណ្ហភាពខ្ពស់";
            case "UV" -> en ? "Strong sunlight (UV)" : "កាំរស្មី UV ខ្ពស់";
            case "PM25" -> "PM2.5";
            case "COASTAL_WAVE" -> en ? "High waves forecast" : "ព្យាករណ៍រលកខ្ពស់";
            case "FLOOD" -> en ? "Possible high river flow" : "លំហូរទន្លេអាចឡើងខ្ពស់";
            case "AGRI_IRRIGATE" -> en ? "Check if your crop needs water" : "ពិនិត្យតម្រូវការទឹកដំណាំ";
            case "AGRI_SPRAY" -> en ? "Poor conditions for spraying" : "មិនសូវសមស្របសម្រាប់បាញ់ថ្នាំ";
            case "AGRI_DRYING" -> en ? "Poor conditions for sun-drying" : "មិនសូវសមស្របសម្រាប់ហាលកសិផល";
            case "MORNING_BRIEFING" -> en ? "Morning weather briefing" : "សង្ខេបអាកាសធាតុពេលព្រឹក";
            default -> en ? "Weather information" : "ព័ត៌មានអាកាសធាតុ";
        };
    }

    // ------------------------------------------------------------------ deterministic content

    public Content content(AlertEvidence e, AlertType type, Double threshold, CropName crop) {
        return new Content(
                happening(e, type, threshold, crop, false), happening(e, type, threshold, crop, true),
                impact(e.metric(), type, false), impact(e.metric(), type, true),
                solution(e.metric(), type, false), solution(e.metric(), type, true));
    }

    private String happening(AlertEvidence e, AlertType type, Double threshold, CropName crop, boolean en) {
        String place = en ? e.locationNameEn() : e.locationNameKh();
        Reading r = e.primary();
        String value = format(r);
        if (type == AlertType.PERSONAL_REMINDER) {
            String limit = format(new Reading(r.metric(), threshold, r.unit(), r.periodMinutes()));
            return en
                    ? "%s for %s: %s (%s). This passed the limit you set, %s.".formatted(subject(e, r, true), place, value, period(r, true), limit)
                    : "%sសម្រាប់ %s៖ %s (%s)។ តម្លៃនេះដល់កម្រិតដែលអ្នកបានកំណត់ គឺ %s។".formatted(subject(e, r, false), place, value, period(r, false), limit);
        }
        String cropName = crop == null ? "" : en ? crop.en() : crop.kh();
        return switch (e.metric()) {
            case "UV" -> {
                UvCategory category = UvCategory.of(r.value());
                yield en
                        ? "%s for %s: %s, category %s on the WHO scale.".formatted(subject(e, r, true), place, value, category.en)
                        : "%sសម្រាប់ %s៖ %s ស្ថិតក្នុងកម្រិត%s តាមមាត្រដ្ឋាន WHO។".formatted(subject(e, r, false), place, value, category.kh);
            }
            case "COASTAL_WAVE" -> en
                    ? "Forecast peak significant wave height in the next 24 hours: %s, in the sea near %s.".formatted(value, place)
                    : "ព្យាករណ៍កម្ពស់រលកខ្ពស់បំផុតក្នុងរយៈពេល 24 ម៉ោងខាងមុខ៖ %s នៅសមុទ្រក្បែរ %s។".formatted(value, place);
            case "FLOOD" -> en
                    ? "River model forecast near %s: peak flow %s within 7 days, high for this river at this time of year.".formatted(place, value)
                    : "ការព្យាករណ៍តាមម៉ូដែលទន្លេក្បែរ %s៖ លំហូរខ្ពស់បំផុត %s ក្នុងរយៈពេល 7 ថ្ងៃ ដែលខ្ពស់សម្រាប់ទន្លេនេះនៅរដូវនេះ។".formatted(place, value);
            case "AGRI_IRRIGATE" -> en
                    ? "%s in %s: the weather model suggests checking whether your field needs water. %s".formatted(cropName, place, list(e, true))
                    : "%s នៅ %s៖ ម៉ូដែលអាកាសធាតុណែនាំឱ្យពិនិត្យមើលថាស្រែចម្ការត្រូវការទឹកឬទេ។ %s".formatted(cropName, place, list(e, false));
            case "AGRI_SPRAY" -> en
                    ? "%s in %s: the next 6 hours look poor for spraying. Highest forecast values: %s".formatted(cropName, place, list(e, true))
                    : "%s នៅ %s៖ រយៈពេល 6 ម៉ោងខាងមុខមិនសូវសមស្របសម្រាប់បាញ់ថ្នាំទេ។ តម្លៃព្យាករណ៍ខ្ពស់បំផុត៖ %s".formatted(cropName, place, list(e, false));
            case "AGRI_DRYING" -> en
                    ? "%s in %s: today looks poor for sun-drying. %s".formatted(cropName, place, list(e, true))
                    : "%s នៅ %s៖ ថ្ងៃនេះមិនសូវសមស្របសម្រាប់ហាលកសិផលទេ។ %s".formatted(cropName, place, list(e, false));
            case "MORNING_BRIEFING" -> en
                    ? "Today's model forecast for %s (%s). %s".formatted(place, cropName, list(e, true))
                    : "ការព្យាករណ៍តាមម៉ូដែលសម្រាប់ថ្ងៃនេះនៅ %s (%s)។ %s".formatted(place, cropName, list(e, false));
            default -> en
                    ? "%s for %s: %s (%s).".formatted(subject(e, r, true), place, value, period(r, true))
                    : "%sសម្រាប់ %s៖ %s (%s)។".formatted(subject(e, r, false), place, value, period(r, false));
        };
    }

    /** "Model-estimated ..." or "Reported ...": an estimate is never called a measurement. */
    private static String subject(AlertEvidence e, Reading r, boolean en) {
        String name = readingName(r.metric(), en);
        if (e.kind() == Kind.PROVIDER_REPORTED) return en ? "Reported " + name : name + "ដែលបានរាយការណ៍ ";
        return en ? "Model-estimated " + name : name + "ប៉ាន់ស្មានតាមម៉ូដែល ";
    }

    static String readingName(String metric, boolean en) {
        return switch (metric) {
            case "TEMP_C" -> en ? "air temperature" : "សីតុណ្ហភាពខ្យល់";
            case "TEMP_MIN_C" -> en ? "lowest temperature" : "សីតុណ្ហភាពទាបបំផុត";
            case "TEMP_MAX_C" -> en ? "highest temperature" : "សីតុណ្ហភាពខ្ពស់បំផុត";
            case "PRECIP_MM" -> en ? "hourly rainfall" : "ទឹកភ្លៀងប្រចាំម៉ោង";
            case "RAIN_DAILY_MM" -> en ? "rainfall today" : "ទឹកភ្លៀងថ្ងៃនេះ";
            case "WIND_KPH" -> en ? "sustained wind speed" : "ល្បឿនខ្យល់ជាប្រចាំ";
            case "GUST_KPH" -> en ? "peak wind gust" : "ខ្យល់កន្ត្រាក់ខ្លាំងបំផុត";
            case "UV" -> en ? "ultraviolet level" : "កម្រិតកាំរស្មី UV ";
            case "PM25" -> en ? "PM2.5 concentration" : "កំហាប់ PM2.5 ";
            case "HUMIDITY_PCT" -> en ? "daytime humidity" : "សំណើមខ្យល់ពេលថ្ងៃ";
            case "RAIN_PROBABILITY_PCT" -> en ? "chance of rain" : "ឱកាសភ្លៀង";
            case "ET0_MM_DAY" -> en ? "crop water loss (ET₀)" : "ការបាត់បង់ទឹក (ET₀)";
            case "SOIL_MOISTURE" -> en ? "modelled soil moisture" : "សំណើមដីតាមម៉ូដែល";
            default -> metric;
        };
    }

    /** Every indicator on its own, with its own unit. */
    private static String list(AlertEvidence e, boolean en) {
        StringBuilder out = new StringBuilder();
        var all = new java.util.ArrayList<Reading>();
        all.add(e.primary());
        all.addAll(e.supporting());
        for (Reading r : all) {
            if (!out.isEmpty()) out.append(en ? "; " : " ");
            out.append(readingName(r.metric(), en).trim()).append(en ? " " : " ").append(format(r));
        }
        return out.append(en ? "." : "។").toString();
    }

    private static String impact(String metric, AlertType type, boolean en) {
        if (type == AlertType.PERSONAL_REMINDER) {
            return en ? "This is a reminder you created. It is not a hazard warning."
                    : "នេះជាការរំលឹកដែលអ្នកបានបង្កើត មិនមែនជាការព្រមានគ្រោះថ្នាក់ទេ។";
        }
        return switch (metric) {
            case "PRECIP_MM" -> en ? "Roads may be slippery and low places may collect water. Harvest left outside may get wet."
                    : "ផ្លូវអាចរអិល ហើយកន្លែងទាបអាចដក់ទឹក។ កសិផលដែលទុកនៅខាងក្រៅអាចសើម។";
            case "GUST_KPH" -> en ? "Loose items, branches and light roofs may move or fall."
                    : "របស់របរធូររលុង មែកឈើ និងដំបូលស្រាលអាចរបើក ឬធ្លាក់។";
            case "TEMP_C" -> en ? "Working outdoors for a long time may cause tiredness and dehydration."
                    : "ការធ្វើការនៅខាងក្រៅយូរអាចបណ្ដាលឱ្យអស់កម្លាំង និងខ្វះជាតិទឹក។";
            case "UV" -> en ? "Unprotected skin and eyes may be harmed by long exposure to the sun."
                    : "ស្បែក និងភ្នែកដែលគ្មានការការពារអាចរងផលប៉ះពាល់ បើនៅក្រោមកម្ដៅថ្ងៃយូរ។";
            case "COASTAL_WAVE" -> en ? "Small boats and swimmers may face rough water. Wave height alone cannot show that a trip is safe."
                    : "ទូកតូច និងអ្នកហែលទឹកអាចជួបរលកខ្លាំង។ កម្ពស់រលកតែមួយមុខមិនអាចបញ្ជាក់ថាការធ្វើដំណើរមានសុវត្ថិភាពទេ។";
            case "FLOOD" -> en ? "Low land close to the river may be affected. This model cannot confirm flooding at your location."
                    : "ដីទាបក្បែរទន្លេអាចរងផលប៉ះពាល់។ ម៉ូដែលនេះមិនអាចបញ្ជាក់ថាមានទឹកជំនន់នៅទីតាំងរបស់អ្នកទេ។";
            case "AGRI_IRRIGATE" -> en ? "If the field is really dry, the crop may grow more slowly. The model does not know about your own watering."
                    : "បើដីពិតជាស្ងួត ដំណាំអាចលូតលាស់យឺត។ ម៉ូដែលមិនដឹងអំពីការស្រោចទឹករបស់អ្នកទេ។";
            case "AGRI_SPRAY" -> en ? "Spray may drift away or be washed off, so it may work less well."
                    : "ថ្នាំអាចហើរទៅកន្លែងផ្សេង ឬត្រូវភ្លៀងលាង ដូច្នេះប្រសិទ្ធភាពអាចថយចុះ។";
            case "AGRI_DRYING" -> en ? "Harvest left outside may get wet again and lose quality."
                    : "កសិផលដែលហាលនៅខាងក្រៅអាចសើមឡើងវិញ និងធ្លាក់គុណភាព។";
            default -> en ? "Use this to plan travel, health and farm work for the day."
                    : "ប្រើព័ត៌មាននេះដើម្បីរៀបចំការធ្វើដំណើរ សុខភាព និងការងារស្រែចម្ការសម្រាប់ថ្ងៃនេះ។";
        };
    }

    private static String solution(String metric, AlertType type, boolean en) {
        if (type == AlertType.PERSONAL_REMINDER) {
            return en ? "Check the latest forecast in the app before you decide what to do."
                    : "សូមពិនិត្យការព្យាករណ៍ចុងក្រោយក្នុងកម្មវិធី មុនពេលសម្រេចចិត្ត។";
        }
        return switch (metric) {
            case "PRECIP_MM" -> en ? "Travel carefully, avoid flowing water, cover harvest and check field drainage."
                    : "ធ្វើដំណើរដោយប្រុងប្រយ័ត្ន ជៀសវាងទឹកហូរ គ្របកសិផល និងពិនិត្យប្រឡាយបង្ហូរទឹក។";
            case "GUST_KPH" -> en ? "Stay away from trees and power lines, and tie down light roofs and loose items."
                    : "នៅឱ្យឆ្ងាយពីដើមឈើ និងខ្សែភ្លើង ហើយចងដំបូលស្រាល និងរបស់របរធូររលុង។";
            case "TEMP_C" -> en ? "Drink water often and rest in the shade during the hottest part of the day."
                    : "ផឹកទឹកឱ្យញឹកញាប់ និងសម្រាកក្នុងម្លប់នៅពេលក្ដៅបំផុតនៃថ្ងៃ។";
            case "UV" -> en ? "Wear a hat, long sleeves and sunglasses, and stay in the shade around midday."
                    : "ពាក់មួក អាវដៃវែង និងវ៉ែនតា ហើយនៅក្នុងម្លប់នៅពេលថ្ងៃត្រង់។";
            case "COASTAL_WAVE" -> en ? "Ask the local port or coastal authority before going out, and secure small boats."
                    : "សួរអាជ្ញាធរកំពង់ផែ ឬអាជ្ញាធរឆ្នេរមុនចេញទៅសមុទ្រ ហើយចងទូកតូចឱ្យជាប់។";
            case "FLOOD" -> en ? "Follow official river levels and instructions from local authorities."
                    : "តាមដានកម្រិតទឹកទន្លេផ្លូវការ និងការណែនាំពីអាជ្ញាធរមូលដ្ឋាន។";
            case "AGRI_IRRIGATE" -> en ? "Feel the soil and check the water in your field first. If it is dry, water early in the morning or in the evening."
                    : "សូមពិនិត្យសំណើមដី និងទឹកក្នុងស្រែចម្ការជាមុន។ បើស្ងួត សូមស្រោចទឹកពេលព្រឹកព្រលឹម ឬពេលល្ងាច។";
            case "AGRI_SPRAY" -> en ? "If you can, wait for a calmer and drier time and check the spray windows in the app."
                    : "បើអាច សូមរង់ចាំពេលខ្យល់ស្ងប់ និងគ្មានភ្លៀង ហើយពិនិត្យម៉ោងបាញ់ថ្នាំក្នុងកម្មវិធី។";
            case "AGRI_DRYING" -> en ? "Keep a cover ready, or wait for a drier day shown in the app."
                    : "ត្រៀមតង់គ្របឱ្យរួចរាល់ ឬរង់ចាំថ្ងៃស្ងួតជាងនេះដែលបង្ហាញក្នុងកម្មវិធី។";
            default -> en ? "Check the hourly forecast in the app before you leave."
                    : "ពិនិត្យការព្យាករណ៍ប្រចាំម៉ោងក្នុងកម្មវិធី មុនពេលចេញដំណើរ។";
        };
    }

    // ------------------------------------------------------------------ evidence lines

    public static String timeLine(WeatherAlert a, boolean en) {
        if (Kind.PROVIDER_REPORTED.name().equals(a.getEvidenceKind())) {
            return (en ? "Reported at: " : "ម៉ោងរាយការណ៍៖ ") + at(a.getObservedAt()) + zone(en);
        }
        String label = Kind.MODEL_ESTIMATE.name().equals(a.getEvidenceKind())
                ? en ? "Model estimate for: " : "ការប៉ាន់ស្មានសម្រាប់៖ "
                : en ? "Forecast valid: " : "ការព្យាករណ៍មានសុពលភាព៖ ";
        if (a.getValidFrom() == null || a.getValidTo() == null) return label + "–";
        var from = a.getValidFrom().atZoneSameInstant(CAMBODIA);
        var to = a.getValidTo().atZoneSameInstant(CAMBODIA);
        if (from.equals(to)) return label + DATE_TIME.format(to) + zone(en);
        String end = from.toLocalDate().equals(to.toLocalDate()) ? TIME.format(to) : DATE_TIME.format(to);
        return label + DATE_TIME.format(from) + " – " + end + zone(en);
    }

    private static String at(OffsetDateTime t) {
        return t == null ? "–" : DATE_TIME.format(t.atZoneSameInstant(CAMBODIA));
    }

    private static String zone(boolean en) {
        return en ? " (Cambodia time)" : " (ម៉ោងកម្ពុជា)";
    }

    public static String sourceLine(WeatherAlert a, boolean en) {
        return (en ? "Source: " : "ប្រភព៖ ") + a.getProvider();
    }

    public static String scopeLine(WeatherAlert a, boolean en) {
        String scope = a.getEvidenceScope() == null ? "" : a.getEvidenceScope();
        return (en ? "Coverage: " : "វិសាលភាព៖ ") + switch (scope) {
            case "PROVINCE" -> en ? "whole province, not an exact place" : "ទូទាំងខេត្ត/រាជធានី មិនមែនទីតាំងជាក់លាក់ទេ";
            case "MODEL_GRID" -> en ? "weather-model grid cell around this place, not a station reading"
                    : "ក្រឡាម៉ូដែលអាកាសធាតុជុំវិញទីនេះ មិនមែនស្ថានីយវាស់ទេ";
            case "MARINE_GRID" -> en ? "sea-model grid cell near this place" : "ក្រឡាម៉ូដែលសមុទ្រក្បែរទីនេះ";
            case "RIVER_SEGMENT" -> en ? "modelled river segment near this place" : "ផ្នែកទន្លេតាមម៉ូដែលក្បែរទីនេះ";
            default -> "–";
        };
    }

    // ------------------------------------------------------------------ channels

    public static String subject(WeatherAlert a, boolean en) {
        AlertType type = AlertType.valueOf(a.getAlertType());
        return title(a.getMetric(), type, en) + " · " + (en ? a.getLocationNameEn() : a.getLocationNameKh());
    }

    /** Telegram text and the plain-text part of the email. */
    public static String plainText(WeatherAlert a, boolean en) {
        AlertType type = AlertType.valueOf(a.getAlertType());
        AlertSeverity severity = AlertSeverity.valueOf(a.getSeverity());
        StringBuilder s = new StringBuilder();
        s.append(severity == AlertSeverity.INFO ? "ℹ️ " : "⚠️ ").append(title(a.getMetric(), type, en))
                .append(" — ").append(severity.label(en)).append('\n');
        s.append("📍 ").append(en ? a.getLocationNameEn() : a.getLocationNameKh()).append("\n\n");
        s.append(en ? "What is happening: " : "ស្ថានភាព៖ ").append(en ? a.getHappeningEn() : a.getHappeningKh()).append('\n');
        s.append(en ? "Possible effect: " : "ផលប៉ះពាល់ដែលអាចកើតមាន៖ ").append(en ? a.getImpactEn() : a.getImpactKh()).append('\n');
        s.append(en ? "What to do: " : "អ្វីដែលគួរធ្វើ៖ ").append(en ? a.getSolutionEn() : a.getSolutionKh()).append("\n\n");
        String explanation = en ? a.getExplanationEn() : a.getExplanationKh();
        if (explanation != null) s.append("💡 ").append(explanationTitle(en)).append(en ? ": " : "៖ ").append(explanation).append("\n\n");
        s.append("🕒 ").append(timeLine(a, en)).append('\n');
        s.append("🛰 ").append(sourceLine(a, en)).append('\n');
        s.append("🗺 ").append(scopeLine(a, en)).append('\n');
        if (a.isAiAnalyzed()) s.append(en ? "✨ Advice wording by AI, checked automatically\n" : "✨ ពាក្យណែនាំដោយ AI ដែលបានត្រួតពិនិត្យស្វ័យប្រវត្តិ\n");
        s.append('\n').append(DISCLAIMER).append('\n');
        for (OfficialLink link : OFFICIAL_LINKS) s.append("🔗 ").append(link.label()).append(": ").append(link.url()).append('\n');
        return s.toString().trim();
    }

    public static String html(WeatherAlert a, boolean en) {
        AlertType type = AlertType.valueOf(a.getAlertType());
        AlertSeverity severity = AlertSeverity.valueOf(a.getSeverity());
        String explanation = en ? a.getExplanationEn() : a.getExplanationKh();
        String body = block("#fcf5e6", "#f0ddb3", "#7a5400", en ? "What is happening" : "ស្ថានភាព", en ? a.getHappeningEn() : a.getHappeningKh())
                + block("#f4f7f8", "#e1eaec", "#46595f", en ? "Possible effect" : "ផលប៉ះពាល់ដែលអាចកើតមាន", en ? a.getImpactEn() : a.getImpactKh())
                + block("#e8f5ef", "#c5e6d6", "#1e6b42", en ? "What to do" : "អ្វីដែលគួរធ្វើ", en ? a.getSolutionEn() : a.getSolutionKh())
                + (explanation == null ? "" : block("#f3f1fb", "#d9d3f0", "#4b3f8f", "💡 " + explanationTitle(en), explanation))
                + "<p style=\"margin:16px 0 0;font-size:13px;line-height:1.7;color:#46595f;\">"
                + esc(timeLine(a, en)) + "<br>" + esc(sourceLine(a, en)) + "<br>" + esc(scopeLine(a, en))
                + (a.isAiAnalyzed() ? "<br>" + (en ? "Advice wording by AI, checked automatically" : "ពាក្យណែនាំដោយ AI ដែលបានត្រួតពិនិត្យស្វ័យប្រវត្តិ") : "")
                + "</p>" + disclaimerHtml();
        return page(en, title(a.getMetric(), type, en), en ? a.getLocationNameEn() : a.getLocationNameKh(), severity.label(en), body,
                ADVICE_URL, openApp(en));
    }

    private static String openApp(boolean en) {
        return en ? "Open the app" : "បើកកម្មវិធី";
    }

    private static String explanationTitle(boolean en) {
        return en ? "AI explanation (it can be wrong)" : "ការពន្យល់ដោយ AI (អាចមានកំហុស)";
    }

    private static String disclaimerHtml() {
        StringBuilder s = new StringBuilder("<p style=\"margin:16px 0 0;padding:12px 14px;border-radius:12px;background:#f4f7f8;"
                + "font-size:13px;line-height:1.7;color:#10222c;\">").append(esc(DISCLAIMER)).append("<br>");
        for (OfficialLink link : OFFICIAL_LINKS) {
            s.append("<a href=\"").append(link.url()).append("\" style=\"color:#0D565D;margin-right:12px;\">").append(esc(link.label())).append("</a> ");
        }
        return s.append("</p>").toString();
    }

    /** Account and test messages: no hazard heading, no severity, no weather wording. */
    public static String accountHtml(String heading, String label, List<String> paragraphs, boolean en) {
        return accountHtml(heading, label, paragraphs, en, ADVICE_URL, openApp(en));
    }

    /** The same with a button that opens another page. */
    public static String accountHtml(String heading, String label, List<String> paragraphs, boolean en, String url, String button) {
        StringBuilder body = new StringBuilder();
        for (String p : paragraphs) {
            body.append("<p style=\"margin:0 0 12px;font-size:15px;line-height:1.7;color:#10222c;\">").append(esc(p)).append("</p>");
        }
        return page(en, heading, null, label, body.toString(), url, button);
    }

    private static String block(String bg, String border, String heading, String title, String text) {
        return """
                <div style="margin-bottom:14px;padding:16px;border-radius:16px;background:%s;border:1px solid %s;">
                  <div style="font-size:12px;font-weight:700;color:%s;margin-bottom:6px;">%s</div>
                  <div style="font-size:15px;line-height:1.7;color:#10222c;">%s</div>
                </div>
                """.formatted(bg, border, heading, esc(title), esc(text));
    }

    private static String page(boolean en, String heading, String place, String badge, String body, String url, String button) {
        return """
                <!DOCTYPE html>
                <html lang="%s">
                <head><meta charset="UTF-8"><meta name="viewport" content="width=device-width,initial-scale=1"></head>
                <body style="margin:0;padding:24px 12px;background:#eaf0ef;font-family:'Kantumruy Pro','Khmer OS',-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,sans-serif;color:#10222c;">
                  <div style="max-width:580px;margin:0 auto;background:#ffffff;border-radius:24px;overflow:hidden;border:1px solid #dce6e8;">
                    <div style="background:#0D565D;padding:22px 24px;color:#ffffff;">
                      <div style="font-size:20px;font-weight:700;line-height:1.5;">%s</div>
                      %s
                      <span style="display:inline-block;margin-top:10px;padding:4px 12px;border-radius:9999px;background:rgba(255,255,255,0.16);font-size:12px;font-weight:600;">%s</span>
                    </div>
                    <div style="padding:22px 24px 26px;">
                      %s
                      <div style="margin-top:22px;text-align:center;">
                        <a href="%s" style="display:inline-block;padding:12px 24px;border-radius:9999px;background:#0D565D;color:#ffffff;text-decoration:none;font-size:14px;font-weight:600;">%s</a>
                      </div>
                    </div>
                  </div>
                </body>
                </html>
                """.formatted(en ? "en" : "km", esc(heading),
                place == null ? "" : "<div style=\"margin-top:6px;font-size:15px;line-height:1.6;\">📍 " + esc(place) + "</div>",
                esc(badge), body, url, esc(button));
    }

    private static String esc(String text) {
        return HtmlUtils.htmlEscape(text == null ? "" : text, "UTF-8");
    }
}
