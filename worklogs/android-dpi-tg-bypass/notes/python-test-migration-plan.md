# Python-string-pins → JVM/instrumentation migration (skill android-increment-workflow, rule 6)

Rule: behavior belongs in JVM (or instrumentation for android-only caller edges);
string pins on `.kt`/`test` sources are witnesses, not behavior. Migration order per
pin: (1) find/​add real covering test, (2) remove the pin in the same change, (3)
ledger the contract decision. Never remove a pin without a covering test (gate
weakening).

## Tranche-1 — DONE (E406): `test_i06_runtime_metrics_and_vote_outcomes_reach_their_real_producers`
Removed pins → covering JVM tests (all green in the same change):
| pin | covering test |
|---|---|
| `closedTotals[closed.segmentId] = currentTotals` | TelemetryAttributionCoordinatorTest (takeClosedTotals asserts, F1/F2/F12 blocks) |
| `"mutation" to outcome.kind.name`, CLEARED mapping | DpiFeedbackStoreTest#acceptedUserVoteEvent (SET/CLEARED/REPLACED) |
| `SWITCH_TRANSITION` type + 6 phase pins | EngineOrchestratorTest (phases STARTED→…→COMMITTED + ROLLBACK_STARTED/ROLLED_BACK) |
Kept (no JVM layer yet — instrumentation candidates): VpnModeService HEV caller-edge pins ×3, close-row payload keys loop, recordAcceptedVote guard pins, `record.strategyHash.take(12)` caller pins ×2.

## Tranche-2 — TODO (I02-era mutation-witness tests, same rule)
Candidates (static witnesses of test/source content; each needs a real mutation run
or an instrumentation replacement BEFORE removal):
- `test_unsupported_cli_rejection_and_hostlist_rejection_are_witnessed_by_the_tests` (mutant witness)
- `test_persist_failure_fault_seam_is_witnessed` / `test_lifecycle_persistence_failures_are_witnessed`
- `test_proxy_acceptance_observes_the_exact_local_fixture` / `test_proxy_stop_dispatch...`
- `test_engine_stop_retries_then_fails_closed` / `test_vpn_stop_timeout...`
- `test_vpn_socks_readiness_probe...` / `test_vpn_ui_acceptance...`
- `test_service_owner_cleanup...` / `test_vpn_mutation_gate...` / `test_android_entrypoints_fail_closed...`
- `test_vpn_service_uses_android_active_vpn_foreground_type` → convert to MANIFEST structural check (parse AndroidManifest.xml, not source strings)
Keep (structural by nature): ledger/roadmap/ADR/template/gate-selector pins, gradle wrapper pin, workflow exact-selector pins, runner-adapter E2E (python machinery testing itself), hash pins (i05 frozen), hev native pin, prebuild order.

mypy: gate covers `.github/scripts` (mypy.ini `files`); test modules join as they are rewritten.

---

## Rev.2 (2026-12-10, срез 61–65): разбор инвентаризации + tranche-2 исполнен

Метод: `android-increment-workflow` Test-Writing Contract + `testing-methodology.md`
(C1–C6, P-карта, A1–A5, F1–F15, rule 6 = пин удаляется только вместе с
покрывающим тестом; мета-правки — тем же коммитом). Разбор по классам:

| Класс | Определение | Вердикт |
|---|---|---|
| α театр | mutant-блоки над локальными копиями (`replace` → `assertRaises(assertIn…)`) — чувствительность к продукту = 0 | **удалены** (12 блоков: T1×3, T2×5, T4×4 сообщения) |
| β покрыто JVM | пины поведения/имён, покрытые exact-гейтированными JVM-тестами | **удалены** (rule 6, покрытие цитируется в докстрингах) |
| γ android-edge | вызовы/гейты в сервисах/Activity без JVM-канала | **оставлены** (заменой = инструментальный прогон/Q-B) |
| δ мета-свидетель Layer-2 | пины androidTest-исходников (оракулы, которые push-CI не гоняет) | **оставлены, литеры сообщений → структурные/механизмные пины** |
| ε python-machinery | пины CI-скриптов | **оставлены** там, где нет unit-теста; внутренности `android_target_state.py` **удалены** (покрыты `test_android_target_state.py`) |
| ζ manifest | конфиг манифеста/разрешения | **оставлены** (структурная проверка, легитимна) |

### Исполнено (tranche-2, 15 тестов)

- **T1 vpn_stop_timeout**: −3 театр-блока, −2 пина имён JVM-тестов, −3 пина
  машины переходов (`VpnLifecyclePhase.STOPPING…`, каскадные рёбра) → замена =
  `VpnLifecycleTransitionTest` (**новый в CI-гейте**, 8/8 локально зелёные).
  Оставлены γ: гейты `stopTunnel`/`reportStatus`, оркестратор-каскад, prefs-ключи.
- **T2 lifecycle_persistence**: −5 театр-блоков. Пины стора
  (`file.channel.lock`, `readBounded`, `MAX_RECORD_BYTES`, `assertNotIn readBytes`)
  оставлены: `LifecycleOutcomeStoreTest` покрывает codec/чистые fn, но не
  file-IO стора (γ — инвариант перекрёстного процесса не детерминирован в JVM).
- **T3 proxy_stop_dispatch**: −1 (`engineClient.stop()` в dispatch) →
  `EngineOrchestratorTest#stopCascadeStopsVpnBeforeEngineAndClearsMarkers`
  (**новый в гейте**). Оставлен `opState != AWAITING…` (прямого теста нет).
- **T4 engine_stop_retries**: −7 (контент-пины `transition_test`,
  `while(true)`/CAS/`REQUESTED` — покрыты `EngineStopTransitionTest` **новый в
  гейте**), −4 литеры assert-сообщений androidTest (δ → механизм уже пинится
  `scenario.recreate()`/`awaitEngineProcessId`). Оставлены traceability-пины
  increment-02 (TEST-I02-1.18) и γ-вызовы.
- **T5 socks_readiness / T12 owner_cleanup / T15 manifest**: без изменений
  (γ/ζ — все пины = вызовы/структурные, покрытие только инструментальное).
- **T6 unsupported_cli, T7 hostlist**: литеры сообщений в чекерах и мутируемых
  строках заменены на механизм (`priorPersistedArgv`/`KEY_SESSION_STATE_JSON`/
  before-after сравнение); мутиранты перенацелены на механизм сравнения.
- **T8 persist_fault**: −1 пин комментария (рот-риск); механизм очистки
  (`@get:Rule`, `clear().commit()`) оставлен.
- **T9 proxy_acceptance**: литера сообщения → `requestLines.firstOrNull()`
  (механизм); счётчики `== 2`, `EXPECTED_RESPONSE`, заголовки — оставлены.
- **T10 vpn_probe**: −2 литеры (assert-сообщение и текст `Log.e`); все
  mechanism-пины (`pm grant`, `am start -W`, фазы probe) оставлены.
- **T11 vpn_ui**: пин текста статуса → пин вызова `awaitActivityTextContains(scenario,`
  (упорядочивание сохранено, продуктовой копии больше не пиним).
- **T13 vpn_mutation_gate**: −8 пинов имён тестов harness'а (файл гоняется
  целиком в CI), −2 внутренности helper'а → оставлены пины wiring'а раннера.
- **T14 android_entrypoints**: внутренности `require_only_online_device`
  удалены (покрыты `test_android_target_state.py`); пины wiring'а
  (`--require-only-online-device`, `wait-for-device`) оставлены.

### Находка: гейт не исполнял 19 JVM-классов

Exact-селекторы CI покрывали 27 из 45 классов `app/src/test` —
`VpnLifecycleTransitionTest`, `EngineStopTransitionTest`, `LifecycleOutcomeStoreTest`
(и ещё 16: весь Tg-контур, Mtproto×2, PresetStore, EngineVpnSurvival)
**компилировались, но не выполнялись**. В этом срезе добавлены в гейт три
класса, на которые опирается миграция пинов (18 методов): локально 18/18
зелёные, селекторы добавлены в `android-ci.yml` и `EXPECTED`
`summarize_jvm_test_results.py` тем же коммитом (правило F6/DoD).
**Backlog (не в этом срезе):** Tg/Mtproto/PresetStore/EngineVpnSurvival —
добавить в exact-гейт после локального/CI прогона их зелёного состояния.
*(Закрыто: E411 — все 18 классов/99 методов в exact-гейте, CI success.)*

### Финализация F4 (E406, решение принято мной)

2-секундное terminal-flush окно **не реализуется**: продакшн-вызовов
`journal.flush()` нет, dirty-coalesce (F9) уже даёт per-batch запись, а
`clear()`/экспорт упорядочены fence-разметкой. Окно = таймер без
потребителя → отклонено как спекулятивная механика.
