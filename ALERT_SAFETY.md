# Alert safety

No verified evidence, no alert. No verified severity, no escalation. No valid location, no delivery.
When something is missing, the alert is suppressed and the reason is logged (`AlertSuppressionReason`).

All alerts are experimental. **No official warning feed is connected**, and no threshold below has been validated by
MOWRAM, NCDM or the Department of Meteorology.

## How an alert is made

1. `WeatherEvidenceCollector` reads provider data and keeps its value, unit, period, times, source and coverage.
2. `AlertEvidenceValidator` rejects stale, incomplete, impossible, wrongly scoped, drill or breaker-open data.
3. `AlertSeverityPolicy`, `FloodRiskEvaluator` and `AgricultureAlertEvaluator` classify it.
4. `AlertLifecycleService` locks one row per incident, applies the cooldown, and creates the alert and its deliveries.
5. `AlertDeliveryPolicy` checks everything again just before sending.
6. `AlertMessageRenderer` writes the text used by Telegram, Email and the app.

An alert is resolved only by fresh evidence that conditions are below the limit. If data is missing it becomes
`UNVERIFIED` and is shown as "not confirmed" until it expires. That is never an all-clear.

## Limits

These are operator defaults. "Source" is where the measure or category comes from, not an approval of our limit.

| Metric | Moderate | High | Source and status |
|---|---|---|---|
| Rain, mm in the preceding hour | 20 | 35 | Period from the [Open-Meteo docs](https://open-meteo.com/en/docs). Limits not validated. |
| Gust, km/h | 60 | 80 | Same docs. Limits not validated. Gust and sustained wind are never mixed. |
| Temperature, °C | 38 | 40 | Limits not validated. |
| UV Index | – | – | 8 or more is an advisory. Categories from the WHO Global Solar UV Index guide (2002). |
| Wave height, m | 1.5 | 2.0 | Limits not validated. Wave height alone does not establish travel safety. |
| PM2.5, µg/m³ | off | off | Health categories need 24-hour averages, which we do not have. |
| River flow, m³/s | off | off | Needs a validated baseline row (below). |

Model data never reaches Extreme. Extreme needs a verified official warning.
Data limits: observation or estimate at most 90 minutes old, retrieved at most 3 hours ago.
Spraying advice: rain chance 50%, 0.5 mm/h, or the crop's own wind limit.
Quiet hours are 22:00–06:00 Cambodia time on every channel.
Cooldowns: reminder, rain, gust 3 h; heat 4 h; UV, waves, flood, spraying 6 h; irrigation, drying 12 h; briefing 20 h.

## Unverified data

- **DataEF rain:** the period its millimetres cover is not documented. It is displayed but never used for a warning.
- **DataEF readings** cover a whole province. They never create a commune alert.
- **Open-Meteo Flood API** uses a grid of about 5 km that can pick the wrong river: a Phnom Penh query returned 0.01 m³/s.
- **Open-Meteo forecasts** do not say when they were issued, so `issuedAt` stays empty.

## Switches

| Variable | Default | Effect |
|---|---|---|
| `ALERTS_EVALUATION_ENABLED` | `true` | `false` stops creating alerts. |
| `ALERTS_DELIVERY_ENABLED` | `true` | `false` stops Telegram and Email alerts. |
| `ALERTS_DISABLED_METRICS` | empty | Comma-separated metrics to turn off, such as `PRECIP_MM,UV`. |
| `ALERTS_FLOOD_ENABLED` | `false` | Needs validated rows in `flood_baselines` too. |
| `ALERTS_EMERGENCY_BYPASS_ENABLED` | `false` | Lets a verified official Extreme warning break quiet hours. |
| `ALERTS_AI_CONTENT_ENABLED` | `false` | Lets Gemini word paid farm advice. Public hazards always use fixed text. |
| `ALERTS_AI_EXPLANATION_ENABLED` | `false` | Adds a short AI explanation below the fixed text of public alerts. |
| `ALERTS_AI_EXPLANATION_DAILY_MAX` | `200` | AI requests for explanations per Cambodian day, for all users together. |

## AI explanation

Numbers decide whether an alert exists; the AI is asked only after an alert is saved and queued for sending. It is asked
once per alert, for Khmer and English together, and the text is shared by everybody there. It never uses a user's own AI
questions. Personal reminders, farm advice, briefings and floods are not explained.

`AlertAiGuardrail.rejectExplanation` refuses any digit, link, other place, prediction, medicine, chemical, official claim or
claim of safety. Pattern checks catch common mistakes, not every one, so the text always has its own "it can be wrong" label.
Telegram and Email wait at most 45 seconds. A slow, failed or rejected answer, or a used-up daily maximum, means the fixed
alert is sent alone. Search the logs for `alert_explanation_`.

A `flood_baselines` row needs at least 20 years of record, a river segment within 3 km, a source, and the name of the
person who validated it. Do not add a row to make alerts appear.

## Deploy

Merging deploys: CI builds the image and Argo CD syncs it.

1. Back up the database and test the restore. Try V16 on a copy first.
2. Set `alertsDeliveryEnabled: false` in the Helm values, then merge the **backend** first.
3. Check that Flyway reports V16, `GET /api/v1/alerts?code=120404` works, and the logs show suppression reasons.
4. Merge the frontend. It hides alerts that lack the new evidence fields, so it must come second.
5. Check a dry day, a province page and a signed-in account. Then set `alertsDeliveryEnabled: true`.

V16 only adds tables and columns, and deletes no alerts or logs. It withdraws active alerts that have no evidence, logs
each waiting delivery as cancelled before clearing the queue, and turns off the four rules seeded by V4.

## Roll back

1. Set `ALERTS_DELIVERY_ENABLED=false` and wait until `alert_deliveries` has no `SENDING` row. The old version ignores
   that state and could send twice.
2. Redeploy the previous images, frontend first. The old backend runs on the V16 schema.
3. Do not undo V16. The old version brings back the old false alerts, so keep its `TELEGRAM_ENABLED` and `MAIL_ENABLED` off.

## Before launch

- [ ] Someone qualified has reviewed the limits and the Khmer wording.
- [ ] V16 was tried on a copy of production, and a restore was tested.
- [ ] One TEST message arrived on Telegram and Email for a staff account.
- [ ] Someone watches the `FAILED` and `UNKNOWN` rows in `notification_logs`. Neither is retried after a timeout.
- [ ] The public knows these are experimental. The NCDM site showed a suspended-hosting page, so it is not linked.

## Test map

BE classes: Ev `AlertEvidenceTest`, Ag `AgricultureAlertEvaluatorTest`, De `AlertDeliveryPolicyTest`, Co `AlertContentTest`,
Se `AlertServiceTest`, No `NotificationServiceTest`, Db `WeatherApplicationTests` (real PostgreSQL).
FE is `frontend/tests/notifications.test.mjs` in the frontend repository.

| # | Scenario | Where | # | Scenario | Where |
|---|---|---|---|---|---|
| 1 | Normal dry day | Ev, Se | 21 | AI changes severity | Co |
| 2 | Stable high Mekong | Ev, Se | 22 | Khmer digits | Co |
| 3 | Missing baseline | Ev, Se | 23 | Quiet hours stop High | De |
| 4 | Missing corroboration | Ev | 24 | Unverified Extreme, no bypass | De, Se |
| 5 | Corroborated flood keeps severity | Ev | 25 | Bypass only when authorised | De |
| 6 | High never becomes Extreme | Ev | 26 | Same-severity cooldown | Db |
| 7 | Fresh heavy rain works | Ev, Se | 27 | Changing channel, no bypass | Db |
| 8 | Unknown rain period | Ev | 28 | Only higher severity escalates | Db |
| 9 | Wind and gust separate | Ev, Se | 29 | Concurrent servers, no duplicates | Db |
| 10 | No default 28 °C | Ag | 30 | Cleared conditions resolve | Db |
| 11 | No default ET₀ 4.5 | Ag | 31 | Missing evidence, no all-clear | Db, Se |
| 12 | No fixed 2000 m³/s limit | Ev | 32 | Expired queue not sent | De, Db |
| 13 | Old data fetched just now | Ev | 33 | Each farmer's own crop | Ag, Se |
| 14 | Province data, no commune alert | Ev | 34 | Spraying advice reachable | Ag |
| 15 | Missing times | Ev | 35 | Drying uses the right date | Ag |
| 16 | Wrong units | Ev | 36 | Drills never notify | Ev, FE |
| 17 | Impossible values | Ev | 37 | API failure, no invented warning | Se, FE |
| 18 | Circuit breaker open | Ev, De | 38 | Ownership and paid access | De, Se, Db |
| 19 | AI invents values | Co | 39 | Units and disclaimer on channels | Co, FE |
| 20 | AI invents places | Co | 40 | Delivery state is accurate | Db, No, FE |

## Synthetic examples

**Demonstration only. No such weather was reported.** The texts below came from the real renderer with made-up values.

| Case | Result |
|---|---|
| A. Dry day | No alert, no message. The app says there are no active alerts and that this is not an all-clear. |
| B. Heavy rain, 38.5 mm in one hour | The messages below. |
| C. Data from three hours ago | No alert. Logged as suppressed because the evidence is stale. |
| D. High but stable Mekong | No alert. The risk level is `UNKNOWN` without a validated baseline. |
| E. Gemini adds an unsupported number | Gemini's text is rejected and the fixed text below is sent. |
| F. Storm drill | No alert, no message, nothing in the bell. |

### B. Telegram, English

```text
⚠️ Heavy rain — High
📍 Tuek L'ak Ti Muoy, Phnom Penh

What is happening: Model-estimated hourly rainfall for Tuek L'ak Ti Muoy, Phnom Penh: 38.5 mm (over the preceding hour).
Possible effect: Roads may be slippery and low places may collect water. Harvest left outside may get wet.
What to do: Travel carefully, avoid flowing water, cover harvest and check field drainage.

🕒 Model estimate for: 24/12/2026 13:00 – 14:00 (Cambodia time)
🛰 Source: Open-Meteo
🗺 Coverage: weather-model grid cell around this place, not a station reading

ការព្រមានពិសោធន៍ មិនមែនការព្រមានផ្លូវការទេ · Experimental advisory, not an official warning. Follow MOWRAM / NCDM.
🔗 MOWRAM: https://mowram.gov.kh
🔗 Cambodia Meteorology: https://www.cambodiameteo.com
🔗 MRC flood forecast: https://ffw.mrcmekong.org
```

### B. Telegram, Khmer

```text
⚠️ ភ្លៀងធ្លាក់ខ្លាំង — ខ្ពស់
📍 ទឹកល្អក់ទី ១, រាជធានីភ្នំពេញ

ស្ថានភាព៖ ទឹកភ្លៀងប្រចាំម៉ោងប៉ាន់ស្មានតាមម៉ូដែល សម្រាប់ ទឹកល្អក់ទី ១, រាជធានីភ្នំពេញ៖ 38.5 mm (ក្នុងមួយម៉ោងមុន)។
ផលប៉ះពាល់ដែលអាចកើតមាន៖ ផ្លូវអាចរអិល ហើយកន្លែងទាបអាចដក់ទឹក។ កសិផលដែលទុកនៅខាងក្រៅអាចសើម។
អ្វីដែលគួរធ្វើ៖ ធ្វើដំណើរដោយប្រុងប្រយ័ត្ន ជៀសវាងទឹកហូរ គ្របកសិផល និងពិនិត្យប្រឡាយបង្ហូរទឹក។

🕒 ការប៉ាន់ស្មានសម្រាប់៖ 24/12/2026 13:00 – 14:00 (ម៉ោងកម្ពុជា)
🛰 ប្រភព៖ Open-Meteo
🗺 វិសាលភាព៖ ក្រឡាម៉ូដែលអាកាសធាតុជុំវិញទីនេះ មិនមែនស្ថានីយវាស់ទេ

ការព្រមានពិសោធន៍ មិនមែនការព្រមានផ្លូវការទេ · Experimental advisory, not an official warning. Follow MOWRAM / NCDM.
🔗 MOWRAM: https://mowram.gov.kh
🔗 Cambodia Meteorology: https://www.cambodiameteo.com
🔗 MRC flood forecast: https://ffw.mrcmekong.org
```

Email carries the same content as an HTML card. Subjects: `Heavy rain · Tuek L'ak Ti Muoy, Phnom Penh` and `ភ្លៀងធ្លាក់ខ្លាំង · ទឹកល្អក់ទី ១, រាជធានីភ្នំពេញ`.

### B. Notification bell

```text
Heavy rain · Tuek L'ak Ti Muoy, Phnom Penh                      [High]
Value: 38.5 mm (over one hour)
Model estimate for: 24/12/2026 13:00 – 24/12/2026 14:00
Source: Open-Meteo
Coverage: Weather-model grid cell, not a station reading

ភ្លៀងធ្លាក់ខ្លាំង · ទឹកល្អក់ទី ១, រាជធានីភ្នំពេញ                      [ខ្ពស់]
តម្លៃ: 38.5 mm (ក្នុងមួយម៉ោង)
ការប៉ាន់ស្មានសម្រាប់: 24/12/2026 13:00 – 24/12/2026 14:00
ប្រភព: Open-Meteo
វិសាលភាព: ក្រឡាម៉ូដែលអាកាសធាតុ មិនមែនស្ថានីយវាស់ទេ
```

### E. Fixed text used instead of Gemini, English

```text
⚠️ Poor conditions for spraying — Advisory
📍 Tuek L'ak Ti Muoy, Phnom Penh

What is happening: Wet-season rice in Tuek L'ak Ti Muoy, Phnom Penh: the next 6 hours look poor for spraying. Highest forecast values: chance of rain 80%; sustained wind speed 12.0 km/h.
Possible effect: Spray may drift away or be washed off, so it may work less well.
What to do: If you can, wait for a calmer and drier time and check the spray windows in the app.

🕒 Forecast valid: 24/12/2026 14:00 – 20:00 (Cambodia time)
🛰 Source: Open-Meteo
🗺 Coverage: weather-model grid cell around this place, not a station reading

ការព្រមានពិសោធន៍ មិនមែនការព្រមានផ្លូវការទេ · Experimental advisory, not an official warning. Follow MOWRAM / NCDM.
🔗 MOWRAM: https://mowram.gov.kh
🔗 Cambodia Meteorology: https://www.cambodiameteo.com
🔗 MRC flood forecast: https://ffw.mrcmekong.org
```

### E. Fixed text used instead of Gemini, Khmer

```text
⚠️ មិនសូវសមស្របសម្រាប់បាញ់ថ្នាំ — ការណែនាំ
📍 ទឹកល្អក់ទី ១, រាជធានីភ្នំពេញ

ស្ថានភាព៖ ស្រូវវស្សា នៅ ទឹកល្អក់ទី ១, រាជធានីភ្នំពេញ៖ រយៈពេល 6 ម៉ោងខាងមុខមិនសូវសមស្របសម្រាប់បាញ់ថ្នាំទេ។ តម្លៃព្យាករណ៍ខ្ពស់បំផុត៖ ឱកាសភ្លៀង 80% ល្បឿនខ្យល់ជាប្រចាំ 12.0 km/h។
ផលប៉ះពាល់ដែលអាចកើតមាន៖ ថ្នាំអាចហើរទៅកន្លែងផ្សេង ឬត្រូវភ្លៀងលាង ដូច្នេះប្រសិទ្ធភាពអាចថយចុះ។
អ្វីដែលគួរធ្វើ៖ បើអាច សូមរង់ចាំពេលខ្យល់ស្ងប់ និងគ្មានភ្លៀង ហើយពិនិត្យម៉ោងបាញ់ថ្នាំក្នុងកម្មវិធី។

🕒 ការព្យាករណ៍មានសុពលភាព៖ 24/12/2026 14:00 – 20:00 (ម៉ោងកម្ពុជា)
🛰 ប្រភព៖ Open-Meteo
🗺 វិសាលភាព៖ ក្រឡាម៉ូដែលអាកាសធាតុជុំវិញទីនេះ មិនមែនស្ថានីយវាស់ទេ

ការព្រមានពិសោធន៍ មិនមែនការព្រមានផ្លូវការទេ · Experimental advisory, not an official warning. Follow MOWRAM / NCDM.
🔗 MOWRAM: https://mowram.gov.kh
🔗 Cambodia Meteorology: https://www.cambodiameteo.com
🔗 MRC flood forecast: https://ffw.mrcmekong.org
```
