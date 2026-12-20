# STEP-I06-5.3 execution map (2026-12-20, pre-surgery)

Удаляются РОВНО 13 device-методов (5 классов целиком — других @Test в них нет):
DpiConfigAcceptanceTest (rejectMalformedCliLineAndKeepLastGood), DpiDataAcceptanceTest
(composeDomainsAndRejectUnsupportedEntries, manualConfirmationDoesNotClaimMeasuredConnectivityOrYoutubePlayback),
DpiDiagnosticsAcceptanceTest (telemetryJourneyRendersEvidenceStatesAndClearsOnlyDiagnostics),
DpiTelemetryAcceptanceTest ×6, DpiPresetAcceptanceTest ×3. Android-клей в их телах
(UI preview, Clipboard/SAF intents, реальные Network-callbacks) уходит вместе с ними по
решению плана (device = ровно 8 смоков STEP-5.4); контрактные клаузы должны быть
JVM-пинены.

## Клауз-дома (JVM-твины) и действия
| device-метод | JVM-дом | действие |
|---|---|---|
| DpiConfig#rejectMalformedCliLine… | ByedpiCliImporterTest (malformed reject) + SessionStateStoreTest (no session write / last-good) | УСИЛИТЬ SessionStateStoreTest: rejection пишет session-state только после accept, last-good неизменен |
| DpiData#composeDomains… | DomainSetStoreTest (rejectsIpCidrUrlWildcard…, compileUnions…, persisted argv) | сверить клаузу, при точности — удалить |
| DpiData#manualConfirmation… | DpiFeedbackStoreTest (votes alpha/replacement) + DiagnosticsUiReducerTest (honest evidence) | УСИЛИТЬ DiagnosticsUiReducerTest: manual-confirmation штат не декларирует measured/Youtube |
| DpiDiagnostics#telemetryJourney… | DiagnosticsUiReducerTest + DiagnosticReportExporterTest (allowlist/budgets) | УСИЛИТЬ DiagnosticsUiReducerTest: clear уносит только diagnostics (session/votes/journal остаются) |
| Telemetry#ownUidDefaultCallback… | NetworkSessionTrackerTest | сверить клаузу (underlay-трекинг при own VPN) |
| Telemetry#hevCallbacksRejectStale… | HevTunnelAttributionTest (acceptCallback/gapEpoch) | сверить клаузу |
| Telemetry#hevStatsAreLockFree… | HevTelemetryDeltaTest / DpiTelemetryJournalTest | сверить клаузу (rebase после fini/engine-only switch) |
| Telemetry#recreatedShade…StaleRunAndGapVotes | DpiFeedbackStoreTest (+ RunJournalTest?) | сверить/усилить |
| Telemetry#coldStartReconciliation… | RunJournalTest / SessionStateStoreTest | сверить/усилить |
| Telemetry#boundedJournalRecoversCorruption… | DpiTelemetryJournalTest | сверить клаузу (corruption → empty, memory-only truth) |
| Preset#importBoundedCommunityLine… | ByedpiCliImporterTest#parsesCommunityLineToTypedOrderedGroups… | сверить |
| Preset#importPresetAndNativeDryValidate… | PresetStoreTest + capability покрыта смоком validateInFreshProcessWithoutBindingListener (план) | сверить |
| Preset#rejectIpSetAndUnknownFlags… | PresetStoreTest (rejects*AndFallsBack) + ByedpiCliImporterTest | сверить |

## Pin-сайты, которые двигаются ТЕМ ЖЕ коммитом (rule 6)
1. `.github/android-acceptance-manifest.json` — убрать 13 селекторов (27→14); q29 (2) проверить состав.
2. `test_plan_consistency.py` — `methods`-tuple (:971-997) 27→14 + `len==27`→14 + existence-check оставить; **source-witness пины на device-source удалить или перевести на JVM-источник**: rejectIpSet (:~395), DpiConfig stage (:~427), composeDomains (:~457) + найти все остальные на 5 классов.
3. `test_android_test_manifest.py:82` и `test_plan_consistency_android_manifest.py:123` — `DpiTelemetryAcceptanceTest#recreatedShade…` (профильный пин) — перевести на новый источник клаузы.
4. `test_i02_rc_release_readiness.py:40` — DpiData#composeDomains — перевести/удалить.
5. `test_vpn_acceptance_mutations.py` — ссылок на 13 нет (проверено) — не трогать.
6. Суффикс `TEST-id`-пинов плана не трогать; инвентарь @Test JVM не меняется (это androidTest), НО усиление твинов может добавить @Test → пины 319 пересчитать при новых методах.
