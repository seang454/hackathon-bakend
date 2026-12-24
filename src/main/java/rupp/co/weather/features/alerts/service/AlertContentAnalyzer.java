package rupp.co.weather.features.alerts.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import rupp.co.weather.features.ai.client.GeminiClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.Locale;

/**
 * Plan-tiered pre-send analysis engine.
 * - FREE plan (useAi=false): zero LLM calls; deterministic Open-Data rule-based 3-part analysis.
 * - PRO_FARM / BUSINESS (useAi=true): AI-enhanced personalized analysis via GeminiClient with
 *   automatic fallback to the deterministic 3-part analyzer on timeout/503/parse error.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AlertContentAnalyzer {

    private final GeminiClient geminiClient;
    private final ObjectMapper objectMapper;

    public record AlertContext(
            String locationCode,
            String locationNameEn,
            String locationNameKh,
            String metric,
            double observedValue,
            double threshold,
            String severity,
            String extraTelemetryEn,
            String extraTelemetryKh
    ) {}

    public record AnalyzedAlert(
            String happeningKh,
            String happeningEn,
            String impactKh,
            String impactEn,
            String solutionKh,
            String solutionEn,
            String summaryKh,
            String summaryEn,
            boolean aiAnalyzed
    ) {}

    /**
     * Generates a 3-part (happening, impact, solution) bilingual alert.
     * When {@code useAi} is true (PRO_FARM / BUSINESS), enriches the alert with GeminiClient
     * and falls back seamlessly to the deterministic analyzer if AI is unavailable.
     */
    public AnalyzedAlert analyze(AlertContext ctx, boolean useAi) {
        AnalyzedAlert fallback = analyzeDeterministic(ctx);
        if (!useAi || geminiClient == null || !geminiClient.isConfigured()) {
            return fallback;
        }
        try {
            String systemPrompt = """
                    You are a Cambodia Weather & Agriculture Safety Advisor.
                    Return ONLY a valid JSON object (no markdown fences, no commentary) with exactly these 6 string keys:
                    happeningKh, happeningEn, impactKh, impactEn, solutionKh, solutionEn.
                    Rules:
                    - Write warm, natural, everyday Cambodian Khmer (ភាសាខ្មែរ) and plain direct English.
                    - Each field must be 1-2 concise sentences.
                    - happening*: exact location, live measured value, and severity.
                    - impact*: cover BOTH human health/commute safety AND crop/farm/property impact.
                    - solution*: practical immediate steps for BOTH self-care/safety AND crop/home protection.
                    """;
            String userPrompt = String.format(Locale.ROOT,
                    """
                    Location: %s (%s), code %s
                    Hazard metric: %s | Observed: %.1f | Threshold: %.1f | Severity: %s
                    Live field & weather context (EN): %s
                    Live field & weather context (KH): %s
                    """,
                    ctx.locationNameEn(), ctx.locationNameKh(), ctx.locationCode(),
                    ctx.metric(), ctx.observedValue(), ctx.threshold(), ctx.severity(),
                    ctx.extraTelemetryEn() == null ? "none" : ctx.extraTelemetryEn(),
                    ctx.extraTelemetryKh() == null ? "none" : ctx.extraTelemetryKh()
            );

            String raw = geminiClient.generateAnswer(systemPrompt, userPrompt);
            AnalyzedAlert parsed = parseAiJson(raw, ctx);
            if (parsed != null) {
                return parsed;
            }
        } catch (Exception ex) {
            log.warn("AI pre-send analysis unavailable for {} {} ({}) — falling back to rule-based analyzer",
                    ctx.locationCode(), ctx.metric(), ex.getClass().getSimpleName());
        }
        return fallback;
    }

    AnalyzedAlert parseAiJson(String raw, AlertContext ctx) {
        if (raw == null || raw.isBlank()) return null;
        String cleaned = raw.trim();
        if (cleaned.startsWith("```")) {
            int firstNewline = cleaned.indexOf('\n');
            int lastFence = cleaned.lastIndexOf("```");
            if (firstNewline > 0 && lastFence > firstNewline) {
                cleaned = cleaned.substring(firstNewline + 1, lastFence).trim();
            }
        }
        try {
            JsonNode node = objectMapper.readTree(cleaned);
            String hKh = text(node, "happeningKh");
            String hEn = text(node, "happeningEn");
            String iKh = text(node, "impactKh");
            String iEn = text(node, "impactEn");
            String sKh = text(node, "solutionKh");
            String sEn = text(node, "solutionEn");
            if (hKh == null || hEn == null || iKh == null || iEn == null || sKh == null || sEn == null) {
                return null;
            }
            return new AnalyzedAlert(hKh, hEn, iKh, iEn, sKh, sEn, hKh, hEn, true);
        } catch (Exception ex) {
            log.debug("Failed parsing AI alert JSON for {}: {}", ctx.locationCode(), ex.getMessage());
            return null;
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode v = node.path(field);
        if (!v.isString()) return null;
        String s = v.asString("").trim();
        return s.isEmpty() ? null : s;
    }

    /**
     * Deterministic 0-AI-cost Open-Data 3-part analyzer for all weather, coastal, and agriculture hazards.
     */
    public AnalyzedAlert analyzeDeterministic(AlertContext ctx) {
        String locEn = ctx.locationNameEn() != null && !ctx.locationNameEn().isBlank() ? ctx.locationNameEn() : ctx.locationCode();
        String locKh = ctx.locationNameKh() != null && !ctx.locationNameKh().isBlank() ? ctx.locationNameKh() : locEn;
        String metric = ctx.metric() == null ? "" : ctx.metric().trim().toUpperCase(Locale.ROOT);
        String val = String.format(Locale.ROOT, "%.1f", ctx.observedValue());
        String sev = ctx.severity() == null ? "HIGH" : ctx.severity().toUpperCase(Locale.ROOT);
        String sevKh = switch (sev) {
            case "EXTREME" -> "ធ្ងន់ធ្ងរខ្លាំង";
            case "HIGH" -> "កម្រិតខ្ពស់";
            default -> "ប្រុងប្រយ័ត្ន";
        };

        String hKh, hEn, iKh, iEn, sKh, sEn;

        switch (metric) {
            case "FLOOD" -> {
                hKh = String.format("ហានិភ័យទឹកជំនន់នៅ %s ឡើងដល់កម្រិត%s (លំហូរទឹក/ភ្លៀង %s)។", locKh, sevKh, val);
                hEn = String.format("Flood risk in %s reached %s level (indicator %s).", locEn, sev, val);
                iKh = "អាចលិចផ្លូវធ្វើដំណើរ ផ្ទះតំបន់ទំនាប និងធ្វើឱ្យកូនស្រូវ ឬដំណាំតាមមាត់ទន្លេលិចទឹកខូចខាត។";
                iEn = "Low-lying roads and homes may flood, and riverfront seedlings or field crops risk waterlogging.";
                sKh = "ជៀសវាងឆ្លងកាត់ទឹកហូរខ្លាំង រៀបចំលើកសម្ភារៈ និងសត្វពាហនៈទៅទីទួលខ្ពស់ ព្រមទាំងបើកប្រឡាយបង្ហូរទឹកក្នុងស្រែ។";
                sEn = "Avoid crossing fast-moving water, move valuables and livestock to higher ground, and keep farm drainage channels clear.";
            }
            case "PRECIP_MM" -> {
                hKh = String.format("ភ្លៀងធ្លាក់ខ្លាំងនៅ %s វាស់បាន %s ម.ម (%s)។", locKh, val, sevKh);
                hEn = String.format("Heavy rain in %s measured %s mm (%s).", locEn, val, sev);
                iKh = "ផ្លូវរអិល ងាយលិចទឹកតាមតំបន់ទំនាប និងអាចលាងជម្រះថ្នាំ ឬជីដែលទើបបាញ់ ព្រមទាំងធ្វើឱ្យស្រូវហាលសើមខូច។";
                iEn = "Slippery roads and localized flooding are likely; freshly sprayed pesticides/fertilizer may wash off and drying grain can spoil.";
                sKh = "បើកបរដោយប្រុងប្រយ័ត្ន ជៀសវាងជ្រកក្រោមដើមឈើធំ ផ្អាកបាញ់ថ្នាំ/ជី ប្រមូលកសិផលហាលទុក និងពិនិត្យប្រឡាយបង្ហូរទឹក។";
                sEn = "Drive carefully, avoid sheltering under tall trees, pause spraying today, cover drying harvest, and check field drainage.";
            }
            case "WIND_KPH" -> {
                hKh = String.format("ខ្យល់បក់ខ្លាំងនៅ %s ល្បឿន %s គ.ម/ម៉ (%s)។", locKh, val, sevKh);
                hEn = String.format("Strong wind gusts in %s reached %s km/h (%s).", locEn, val, sev);
                iKh = "អាចបោកបក់មែកឈើ ផ្ទាំងប៉ាណូ ឬដំបូលមិនរឹងមាំ និងធ្វើឱ្យដំណាំដួលរលំ ឬថ្នាំបាញ់ហើររសាត់ខុសគោលដៅ។";
                iEn = "Loose roofs, signs, and tree branches may fall; crops risk lodging and sprayed chemicals will drift off target.";
                sKh = "ជៀសវាងឈរក្រោមដើមឈើ ឬបង្គោលភ្លើង ចងរឹតដំបូល និងរោងដំណាំ ហើយផ្អាកការបាញ់ថ្នាំរហូតដល់ខ្យល់ស្ងប់។";
                sEn = "Stay clear of trees and power lines, secure roofs and farm shelters, and hold off spraying until winds ease.";
            }
            case "TEMP_C" -> {
                hKh = String.format("កម្ដៅខ្លាំងនៅ %s ឡើងដល់ %s°C (%s)។", locKh, val, sevKh);
                hEn = String.format("Extreme heat in %s reached %s°C (%s).", locEn, val, sev);
                iKh = "មនុស្សងាយអស់កម្លាំង ខ្វះជាតិទឹក ឬវិលមុខពេលនៅក្រៅយូរ។ ដំណាំឆាប់ស្វិតស្លឹក និងដីបាត់បង់សំណើមលឿន។";
                iEn = "High risk of heat exhaustion and dehydration outdoors; crops face moisture stress and rapid soil drying.";
                sKh = "ផឹកទឹកឱ្យបានច្រើន សម្រាកនៅម្លប់ចន្លោះម៉ោង ១១ ព្រឹក–៣ រសៀល និងស្រោចទឹកដំណាំពេលព្រឹកព្រលឹម ឬពេលល្ងាច។";
                sEn = "Drink water often, rest in shade from 11 AM–3 PM, and irrigate crops early morning or late evening.";
            }
            case "UV" -> {
                hKh = String.format("កម្រិតកាំរស្មី UV នៅ %s ខ្ពស់ដល់ %s (%s)។", locKh, val, sevKh);
                hEn = String.format("UV index in %s reached %s (%s).", locEn, val, sev);
                iKh = "ពន្លឺថ្ងៃខ្លាំងងាយធ្វើឱ្យរលាកស្បែក ស្រវាំងភ្នែក និងអស់កម្លាំងលឿនពេលធ្វើការងារកសិកម្ម ឬនៅក្រៅ។";
                iEn = "Strong sun can quickly cause sunburn, eye strain, and fatigue during outdoor work or farming.";
                sKh = "ពាក់មួក អាវដៃវែង វ៉ែនតាការពារកម្ដៅថ្ងៃ លាបឡេការពារកម្ដៅថ្ងៃ និងកាត់បន្ថយការងារក្រោមថ្ងៃចន្លោះម៉ោង ១០ ព្រឹក–៣ រសៀល។";
                sEn = "Wear a hat, long sleeves, sunglasses, and sunscreen, and limit direct sun exposure from 10 AM–3 PM.";
            }
            case "PM25" -> {
                hKh = String.format("គុណភាពខ្យល់អន់នៅ %s ដោយកម្រិតធូលី PM2.5 ឡើងដល់ %s µg/m³ (%s)។", locKh, val, sevKh);
                hEn = String.format("Poor air quality in %s with PM2.5 at %s µg/m³ (%s).", locEn, val, sev);
                iKh = "អាចធ្វើឱ្យរលាកបំពង់ក ក្អក ពិបាកដកដង្ហើម ជាពិសេសកុមារ មនុស្សចាស់ និងអ្នកមានជំងឺហឺត។";
                iEn = "May cause throat irritation, coughing, and breathing discomfort, especially for children, older adults, and people with asthma.";
                sKh = "ពាក់ម៉ាស់ការពារធូលី (N95/KF94) ពេលចេញក្រៅ បិទបង្អួចផ្ទះ និងកាត់បន្ថយការហាត់ប្រាណ ឬដុតកាកសំណល់កសិកម្ម។";
                sEn = "Wear a dust mask (N95/KF94) outdoors, keep windows closed, and avoid outdoor workouts or burning crop residue.";
            }
            case "COASTAL_WAVE" -> {
                hKh = String.format("រលកសមុទ្រធំនៅតំបន់ឆ្នេរ %s កម្ពស់ %s ម៉ែត្រ (%s)។", locKh, val, sevKh);
                hEn = String.format("Rough coastal seas in %s with wave heights of %s m (%s).", locEn, val, sev);
                iKh = "គ្រោះថ្នាក់សម្រាប់ទូកនេសាទខ្នាតតូច ការធ្វើដំណើរទៅកោះ និងអ្នកហែលទឹកតាមឆ្នេរ។";
                iEn = "Hazardous for small fishing boats, island ferries, and swimmers along the coast.";
                sKh = "ផ្អាកចេញទូកនេសាទតូចៗ តាមដានការណែនាំអាជ្ញាធរឆ្នេរ និងចងទូក ឬឧបករណ៍នេសាទឱ្យបានរឹងមាំ។";
                sEn = "Delay small-boat fishing trips, follow coastal safety advisories, and secure boats and gear at harbor.";
            }
            case "AGRI_IRRIGATE" -> {
                hKh = String.format("ដីដាំដុះនៅ %s កំពុងស្ងួត និងបាត់បង់ទឹកខ្ពស់ (ET₀ %s ម.ម/ថ្ងៃ)។", locKh, val);
                hEn = String.format("Farm soil in %s is drying quickly with high water loss (ET₀ %s mm/day).", locEn, val);
                iKh = "ដំណាំងាយរងភាពតានតឹងខ្វះទឹក ស្វិតស្លឹក និងអាចថយចុះទិន្នផលប្រសិនបើមិនស្រោចស្រពទាន់ពេល។";
                iEn = "Crops face drought stress, wilting, and lower yield if root-zone moisture is not replenished soon.";
                sKh = "ស្រោចទឹកនៅព្រឹកព្រលឹម ឬពេលល្ងាចដើម្បីកាត់បន្ថយការហួតទឹក និងគ្របគល់ដំណាំរក្សាសំណើមដី។";
                sEn = "Irrigate early morning or late evening to minimize evaporation, and mulch around crop roots to retain moisture.";
            }
            case "AGRI_SPRAY" -> {
                hKh = String.format("មិនសមស្របសម្រាប់បាញ់ថ្នាំ ឬជីនៅ %s ថ្ងៃនេះ (ខ្យល់/ឱកាសភ្លៀង %s)។", locKh, val);
                hEn = String.format("Poor spraying conditions in %s today (wind/rain risk %s).", locEn, val);
                iKh = "ថ្នាំ ឬជីអាចហើររសាត់ប៉ះពាល់សុខភាពអ្នកបាញ់ និងត្រូវទឹកភ្លៀងលាងជម្រះចោល ខាតបង់ថវិកា។";
                iEn = "Spray drift can harm the applicator and rain may wash away chemicals before absorption, wasting input costs.";
                sKh = "ផ្អាកការបាញ់ថ្នាំថ្ងៃនេះ ហើយពិនិត្យម៉ោងបាញ់ថ្នាំល្អបំផុតក្នុងទំព័រព្យាករណ៍ដំណាំនៅពេលខ្យល់ស្ងប់។";
                sEn = "Hold off spraying today and check the 48h spray-window guide in Crop Prediction for a calmer window.";
            }
            case "AGRI_DRYING" -> {
                hKh = String.format("ហានិភ័យសម្រាប់ការហាលកសិផលនៅ %s (ឱកាសភ្លៀង/សំណើម %s%%)។", locKh, val);
                hEn = String.format("Poor sun-drying conditions in %s (rain/humidity risk %s%%).", locEn, val);
                iKh = "ស្រូវ ឬកសិផលហាលក្រៅផ្ទះអាចសើមវិញ ឡើងផ្សិត និងធ្លាក់គុណភាពលក់។";
                iEn = "Outdoor drying grain or produce risks getting wet, molding, and losing market quality.";
                sKh = "ត្រៀមតង់គ្របឱ្យរួចរាល់ ឬផ្អាកហាលក្រៅផ្ទះមួយថ្ងៃ រួចតាមដានថ្ងៃក្ដៅស្ងួតក្នុងកាលវិភាគហាល ៥ ថ្ងៃ។";
                sEn = "Keep tarps ready or postpone outdoor drying today, and use the 5-day drying window forecast.";
            }
            case "MORNING_BRIEFING" -> {
                hKh = String.format("សង្ខេបអាកាសធាតុព្រឹកនេះនៅ %s៖ សីតុណ្ហភាពបច្ចុប្បន្ន %s°C។ %s",
                        locKh, val, ctx.extraTelemetryKh() != null ? ctx.extraTelemetryKh() : "");
                hEn = String.format("Morning weather briefing for %s: currently %s°C. %s",
                        locEn, val, ctx.extraTelemetryEn() != null ? ctx.extraTelemetryEn() : "");
                iKh = "ជួយអ្នករៀបចំផែនការធ្វើដំណើរ សុខភាពប្រចាំថ្ងៃ និងការងារកសិកម្មបានទាន់ពេលវេលា។";
                iEn = "Helps you plan today's commute, outdoor safety, and farm work ahead of weather shifts.";
                sKh = "ពិនិត្យម៉ោងភ្លៀង ម៉ោងបាញ់ថ្នាំ និងកម្រិត UV ក្នុងកម្មវិធីមុនចេញធ្វើដំណើរ ឬទៅចម្ការ។";
                sEn = "Check hourly rain, UV, and spray windows in the app before commuting or heading to the field.";
            }
            default -> {
                hKh = String.format("ការព្រមានអាកាសធាតុ (%s) នៅ %s៖ វាស់បាន %s (%s)។", metric, locKh, val, sevKh);
                hEn = String.format("Weather alert (%s) in %s: observed %s (%s).", metric, locEn, val, sev);
                iKh = "អាចប៉ះពាល់ដល់សុវត្ថិភាពការធ្វើដំណើរ និងការងារដាំដុះប្រចាំថ្ងៃ។";
                iEn = "May affect outdoor safety, daily commuting, and local farming activities.";
                sKh = "សូមតាមដានព័ត៌មានអាកាសធាតុផ្ទាល់ និងអនុវត្តវិធានការការពារសុវត្ថិភាពជាមុន។";
                sEn = "Monitor live updates in the app and take sensible safety precautions for yourself and your crops.";
            }
        }

        return new AnalyzedAlert(hKh.trim(), hEn.trim(), iKh, iEn, sKh, sEn, hKh.trim(), hEn.trim(), false);
    }
}
