---
Plan-Format: AI-NATIVE-PLAN-V2
Roadmap-ID: RM-android-bypass
Increment-ID: RM-android-bypass-I07
slug: android-dpi-tg-bypass
status: ACTIVE
date: 2026-12-23
baseline-commit: a60ba2e0ec65874f417a11259ebd66f4c8c5da7a
canonical-adr: ../notes/adr-0001-lab-strategy-search-and-telemetry.md
dependencies: [RM-android-bypass-I03, RM-android-bypass-I04, RM-android-bypass-I05, RM-android-bypass-I06]
---

# I07 — Релей, журнал соединений и проверка стратегий

## 0. Правила и состояние

- Правила: `INV9–INV13` в [реестре](../notes/invariants-and-contracts.md). Устройство: [ADR-0001 v1.5 §17](../notes/adr-0001-lab-strategy-search-and-telemetry.md#17-поправка-v15-релей-журнал-проверка-стратегий). При расхождении с этим планом действует §17.
- Порядок: срез 1 → 2 → 3. **Следующая проверка на телефоне — одна, после кода среза 3** (владелец, 2026-12-24): STEP-I07-3.5 закрывает и остаток STEP-I07-1.5 и 2.5. До неё работаем по JVM, стенду и эмулятору.
- **Телефон доступен** (Nothing Phone 3a). Первый прогон 2026-12-23: 20 минут, только Wi-Fi, шесть стратегий; цифры — в [разборе журнала](../notes/phone-log-2026-12-23.md). Шесть прогонов на LTE — в [разборе LTE](../notes/phone-log-lte-2026-12-23.md). Остальное по телефону — NOT RUN.
- **План срезов 2 и 3 проверен 2026-12-23** по коду, стенду и журналу с телефона (E494). Пометка [старт] — первое значение, меняем по данным. Пометка [допущение] — решил автор плана, владелец может отменить; что изменится, написано рядом.

| Срез | Результат для пользователя | Статус |
|---|---|---|
| **1 — релей и журнал** | Виден путь каждого соединения с выбранными сервисами | **работает на Wi-Fi, остаток в STEP-I07-1.5** |
| **2 — копии движка** | «Следующая» срабатывает сразу, без перезапуска | код готов, на LTE работает, остаток в STEP-I07-2.5 |
| **3 — проверка и предложения** | Приложение само находит рабочие стратегии и предлагает их | **код готов + walking skeleton B (2026-12-25, §7); дальше телефон: STEP-I07-3.5** |

## 1. Цель

После I07 приложение видит, что происходит с каждым соединением выбранных сервисов, само проверяет стратегии и предлагает рабочую. Переключает пользователь.

**Не входит:** автопереключение, выбор сервисов при первом запуске, своя стратегия для каждого сервиса, загрузка списка стратегий по сети. Это следующий инкремент, после данных среза 3.

## 2. Решения, принятые при разборе кода

| Вопрос | Решение | Почему |
|---|---|---|
| Где живёт релей | В процессе `:engine`, рядом с движком | Его держит foreground service движка, поэтому режим «только прокси» работает и при закрытом приложении. `TCP_INFO` читается напрямую |
| Порты | Релей — 1080, движок — свободный порт, выбранный при запуске | 1080 знают HEV, пробы и пользователь. Второй постоянный порт мог бы оказаться занят |
| Потоки | Один поток ввода-вывода на все соединения, DNS отдельно | Два потока на соединение при 300 соединениях — это сотни потоков |
| Проверка «движок жив» | Релей отвечает на приветствие SOCKS только после ответа движка | Прежняя проверка раз в 5 с по-прежнему видит зависший движок |
| Когда читать `TCP_INFO` | Пока ждём ответ: через 10, 20, 40 … 5120 мс | После обрыва движок закрывает сокет, спрашивать поздно |
| Имя сайта | Релей сам находит адрес и отдаёт движку IP | `getaddrinfo` в движке останавливает все его соединения разом |
| Пустой выбор сервисов | Движок обрабатывает весь трафик, приложение показывает окно | Решение владельца 2026-12-23 |
| Сверка со счётчиками HEV | Не делаем | HEV знает только адрес релея: мимо него трафик не пройдёт |
| Когда запускать копии (срез 2) | По нажатию, а не все пять заранее | На стенде копия стартует в среднем до 1 мс, худший случай 34 мс. Заранее запущенная пятёрка устаревает после каждого голоса и не покрывает ручной выбор |
| Список доменов (срез 2) | Из `--hosts` в аргументах запуска. `:engine` вырезает его и отдаёт релею | Это ровно то, что сейчас получает движок. Сессия, билет запуска и окно при пустом выборе не меняются |
| Что такое «запуск» (срез 2) | `runId` растёт при каждой смене стратегии, а не только при старте процесса | На нём держатся голоса, кнопка в шторке и билет. Они продолжают работать без правок |
| Кто ведёт проверку (срез 3) | Весь прогон идёт в `:lab`, наружу — только файл с итогами (пересмотрено 2026-12-24) | Живой трафик в лимит больше не входит, поэтому `:engine` прогону не нужен. Обмен по одной попытке через `Messenger` не строим. Падение движка на плохой строке прерывает прогон, следующий её пропускает |
| Чей ClientHello отправляет проверка (срез 3) | Свой, той же длины, что у приложения YouTube (~1550 байт, постквантовый) | Байты живого ClientHello есть, только пока видео смотрят. Равен ли свой живому, покажет STEP-I07-3.5; нет — берём живой из памяти релея |
| Снимок маршрута (2026-12-25) | Соединение захватывает неизменяемую `RouteTable` на первом routing-решении; порт дальше не меняется при смене таблицы; приписывание в журнал — по таблице на момент записи | Задел под per-service таблицу B-full без смены поведения прода (INV10.10) |
| Числа лаборатории (2026-12-25) | Окно 10 за 5 с, кулдаун 2 с после 5 быстрых `ok`, ответ 1,9 с, терпение лабораторного релея = ответ − 0,5 с; всё — `LabSettings` файлом, страница в «Диагностике» | Решения владельца по журналу замеров; INV11.5, INV11.17 |

## 3. Трассировка

### SLICE-I07-1…3

| Contract | INV | Test-ID | Layer | Exact selector |
|---|---|---|---|---|
| CT-I07-1.1 | INV9 | TEST-I07-1.1 | JVM TDD | `RelayTest#forwardsTcpAndUdpAndSendsTheClientHelloInOnePiece` |
| CT-I07-1.1 | INV9 | TEST-I07-1.1-D | Device USB | YouTube на Wi-Fi и LTE: скорость, память и батарея не хуже, чем без релея |
| CT-I07-1.2 | INV10 | TEST-I07-1.2 | JVM TDD | `ConnectionJournalTest#writesOneRecordPerSelectedConnectionWithAClosedOutcome` |
| CT-I07-1.3 | INV10 | TEST-I07-1.3 | JVM TDD | `StallDetectorTest#pauseIsAStallOnlyWhenTheServerOwesData` |
| CT-I07-1.4 | INV10 | TEST-I07-1.4 | JVM TDD | `TcpStateTest#separatesLostClientHelloFromSilentServerAndRefusesAmbiguousSockets` |
| CT-I07-1.4 | INV10 | TEST-I07-1.4-D | Device USB | `TCP_INFO` читается в `:engine` на Nothing Phone (3a), Wi-Fi и LTE |
| CT-I07-1.5 | INV10 | TEST-I07-1.5 | JVM TDD | `ConnectionJournalTest#staysBoundedCountsLossesAndNeverBlocksTraffic` |
| CT-I07-1.6 | INV13 | TEST-I07-1.6 | JVM TDD | `EmptySelectionNoticeTest#asksToChooseServicesOnlyWhenNothingIsSelected` |
| CT-I07-1.7 | INV10 | TEST-I07-1.7 | JVM TDD | `ConnectionSummaryTest#countsPathsPerServiceNetworkAndStrategyFromTheJournal` |
| CT-I07-2.1 | INV9 | TEST-I07-2.1 | JVM TDD | `EnginePortsTest#oneStrategyPerPortAndAFailedCopyDisablesOnlyItself` |
| CT-I07-2.1 | INV9 | TEST-I07-2.1-A | Headless Android | `EnginePortsAcceptanceTest#sixCopiesRunTogetherAndFiftySwapsLeakNothing` (эмулятор и телефон) |
| CT-I07-2.2 | INV9 | TEST-I07-2.2 | JVM TDD | `RelayTest#switchKeepsAnsweredConnectionsAndFreesUnansweredOnes` |
| CT-I07-2.3 | INV9 | TEST-I07-2.3 | JVM TDD | `RelayTest#closesQuicOnlyForSelectedServices` |
| CT-I07-2.3 | INV9 | TEST-I07-2.3-D | Device USB | YouTube при закрытом QUIC: видео начинается не позже 3 с [старт] |
| CT-I07-2.4 | INV9 | TEST-I07-2.4 | JVM TDD | `RelayTest#onlySelectedServicesGoThroughTheStrategy` |
| CT-I07-2.5 | INV9 | TEST-I07-2.5 | JVM TDD | `EngineOrchestratorTest#switchKeepsTheEngineRunningAndARefusalKeepsTheIncumbent` |
| CT-I07-2.5 | INV9 | TEST-I07-2.5-A | UI journey | `DpiVpnAcceptanceTest#startHevVpnWithRoutedProbeStopCascadeAndSystemRevoke`: после «Следующей» `:engine` — тот же pid |
| CT-I07-2.6 | INV12 | TEST-I07-2.6 | JVM TDD | `NextShortlistTest#withoutVotesItTakesTheBestLineOfEachMethodFirst` |
| CT-I07-2.7 | INV12 | TEST-I07-2.7 | JVM TDD | `SettingsMergeUiTest#clipboardAddsAWholeListAndReportsBadLines` |
| CT-I07-3.1 | INV11 | TEST-I07-3.1 | JVM TDD | `CheckScheduleTest#startsOnSelectedTrafficOnceThenWaitsThreeHoursPerNetwork` |
| CT-I07-3.2 | INV11 | TEST-I07-3.2 | JVM TDD | `CheckRunTest#failedControlVoidsTheRunAndTwoOfThreeRoundsConfirm` |
| CT-I07-3.2 | INV11 | TEST-I07-3.2-A | Headless Android | `LabAcceptanceTest#theCheckRunsInItsOwnProcessAndLeavesWithIt` |
| CT-I07-3.3 | INV13 | TEST-I07-3.3 | JVM TDD | `NextShortlistTest#voteBeatsTheCheckAndTheFasterOfTheWorkingOnesGoesFirst` |
| CT-I07-3.4 | INV13 | TEST-I07-3.4 | JVM TDD | `ProposalTest#proposesOnlyWhenTheServiceIsBadAndNeverSwitchesByItself` |
| CT-I07-3.4 | INV13 | TEST-I07-3.4-A | UI journey | `DpiVpnAcceptanceTest#startHevVpnWithRoutedProbeStopCascadeAndSystemRevoke`: YouTube перестал отвечать → слова в шторке → «Следующая» включает проверенную |
| CT-I07-3.5 | INV11 | TEST-I07-3.5 | JVM TDD | `CheckRunTest#keepsTheConfiguredClientHellosPerNameAndWindowAndTwentyMinutesPerRun` |
| CT-I07-3.6 | INV10 | TEST-I07-3.6 | JVM TDD | `ServiceHealthTest#countsDecidedAttemptsOfTheCurrentStrategyOnly` |
| CT-I07-3.7 | INV11 | TEST-I07-3.7 | JVM TDD | `LabEngineTest#sendsItsOwnClientHelloThroughTheStrategyAndReportsTheOutcomeOfTheRelay` |
| CT-I07-3.7 | INV11 | TEST-I07-3.7-D | Device USB | Итог проверки совпал с голосом и живым трафиком: 11 и 33 работают, 39 нет (LTE) |
| CT-I07-3.8 | INV11 | TEST-I07-3.8 | JVM TDD | `CheckTargetsTest#videoServersComeFromTheJournalOfThisNetworkMostUsedFirst` |
| CT-I07-3.9 | INV11 | TEST-I07-3.9 | JVM TDD | `StrategyChecksTest#newResultsReplaceOnlyTheirNetworkAndServiceAndUnclearOnesEraseNothing` |
| CT-I07-4.1 | INV9 | TEST-I07-4.1 | JVM TDD | `StrategySnapshotTest#presetFallsBackToTheGivenLineWhenThereIsNoSession` |
| CT-I07-5.1 | INV11 | TEST-I07-5.1 | JVM TDD | `CheckRunTest#deadPrimaryTargetStillAsksTheNextOnesButNoWorksWithoutIt` |
| CT-I07-5.2 | INV11 | TEST-I07-5.2 | JVM TDD | `CheckRunTest#aRunWhereNoTargetStayedAliveIsNoAddressNotNoAnswer` |
| CT-I07-5.3 | INV13 | TEST-I07-5.3 | JVM TDD | `LabReportTest#theConclusionNamesAUniversalStrategyOnlyWhenItWorksForEveryServiceOfThisNetwork` |
| CT-I07-6.1 | INV10 | TEST-I07-6.1 | JVM TDD | `RelayTest#engineRefusalIsRecordedWithItsSocksCode` |
| CT-I07-6.2 | INV11 | TEST-I07-6.2 | JVM TDD | `CheckRunTest#anEngineRefusalTakesOverToAnotherNameLikeNoTcpDoes` |
| CT-I07-6.3 | INV10 | TEST-I07-6.3 | JVM TDD | `LabReportTest#engineRefusalsAreShownApartFromNoTcpWithTheirCode` |
| CT-I07-7.1 | INV11 | TEST-I07-7.1 | JVM TDD | `CheckRunTest#anEngineRefusalDoesNotTakeTheNameAwayFromTheNextStrategies` |
| CT-I07-7.2 | INV11 | TEST-I07-7.2 | JVM TDD | `CheckRunTest#noTcpDoesNotTakeTheNameAwayButDnsDoes` |
| CT-I07-8.1 | INV13 | TEST-I07-8.1 | JVM TDD | `LabReportTest#resultsOfOtherNetworksAreNotMixedInButAreNamed` |
| CT-I07-9.1 | INV11 | TEST-I07-9.1 | JVM TDD | `LabReportTest#legalDensityIsNotReportedAsAnAccusation` |
| CT-I07-10.1 | INV11 | TEST-I07-10.1 | JVM TDD | `CheckRunTest#foundIsAskedOnceMoreWhenEveryDiscoveredNameDies` |
| CT-I07-11.1 | INV11 | TEST-I07-11.1 | JVM TDD | `CheckRunTest#inconclusiveControlStopsRunOnlyBeforeAnythingWasMeasured` |
| CT-I07-12.1 | INV14 | TEST-I07-12.1 | JVM TDD | `StrategyChecksTest#statusWritesAreThrottledButTheFinalOneIsForced` |
| CT-I07-13.1 | INV9 | TEST-I07-13.1 | JVM TDD | `RelayTest#pickAddressesHonoursTheDialLimit` |
| CT-I07-13.2 | INV11 | TEST-I07-13.2 | JVM TDD | `CheckRunTest#aPairIsAskedUpToTheConfiguredAttempts` |
| CT-I07-14.1 | INV13 | TEST-I07-14.1 | JVM TDD | `LabSettingsTest#settingsReloadOnlyWhileUntouched` |
| CT-I07-14.2 | INV13 | TEST-I07-14.2 | JVM TDD | `LabReportTest#conclusionIsNotDrawnFromUnreliableResults` |
| CT-I07-15.1 | INV15 | TEST-I07-15.1 | JVM TDD | `TgJournalTest#aFinishedTgSessionIsWrittenAsOneShapeOnlyLine` |
| CT-I07-15.2 | INV15 | TEST-I07-15.2 | JVM TDD | `TgJournalTest#tgSummaryCountsSessionsFailuresAndAttemptStages` |
| CT-I07-15.3 | INV15 | TEST-I07-15.3 | JVM TDD | `TgJournalTest#sharePlanKeepsOnlyThePickedNonEmptyJournals` |
| CT-I07-16.1 | INV11 | TEST-I07-16.1 | JVM TDD | `CheckRunTest#measuredServiceSurvivesTheControlThatStopsTheRun` |
| CT-I07-16.2 | INV13 | TEST-I07-16.2 | JVM TDD | `LabReportTest#noControlHeadlineKeepsMeasuredServicesHonest` |
| CT-I07-16.3 | INV11 | TEST-I07-16.3 | JVM TDD | `LabCheckBindingTest#failedBindNeverReachesUnbind` |
| CT-I07-16.4 | INV13 | TEST-I07-16.4 | JVM TDD | `LabSettingsTest#settingsDraftReloadsOnlyWhileUntouched` |
| CT-I07-16.5 | INV13 | TEST-I07-16.5 | JVM TDD | `ProposalTest#proposalNeverProposesTheActiveLine` |
| CT-I07-16.6 | INV13 | TEST-I07-16.6 | JVM TDD | `PoolLadderPortTest#nextNeverReturnsTheActiveLine` |
| CT-I07-16.7 | INV13 | TEST-I07-16.7 | JVM TDD | `ProposalTest#checkedSpeaksAboutTheProposedLine` |
| CT-I07-16.8 | INV13 | TEST-I07-16.8 | JVM TDD | `NextShortlistTest#votesFromTheFutureDoNotCountYet` |
| CT-I07-16.9 | INV9 | TEST-I07-16.9 | JVM TDD | `DomainSetStoreTest#draftPersistenceWaitsForOwnerAdmission` |
| CT-I07-16.10 | INV9 | TEST-I07-16.10 | JVM TDD | `StrategySnapshotTest#liveLineWinsOverPersistedSessionForDomainPreset` |
| CT-I07-17.1 | INV11 | TEST-I07-17.1 | JVM TDD | `LabEngineTest#lateRecordIsLoggedOnceAndNeverCreditedToTheNextAttempt` |
| CT-I07-17.2 | INV13 | TEST-I07-17.2 | JVM TDD | `LabReportTest#previousRunTablesAreNamedAsPrevious` |
| CT-I07-17.3 | INV14 | TEST-I07-17.3 | JVM TDD | `FeedbackHistoryLogTest#pruneRunsOffTheCallerThread` |
| CT-I07-18.1 | INV13 | TEST-I07-18.1 | JVM TDD | `LabReportTest#universalWordOnlyWhenEveryShownServiceWasMeasuredInThisRun` |
| CT-I07-19.1 | INV13 | TEST-I07-19.1 | JVM TDD | `LabReportTest#previousRunNoteOnlyWhenEveryShownServicePredatesThisRun` |
| CT-I07-20.1 | INV11 | TEST-I07-20.1 | JVM TDD | `ControlEndpointsTest#generate204NeedsEmptyBodyExactTextNeedsMarker` |
| CT-I07-20.2 | INV11 | TEST-I07-20.2 | JVM TDD | `CheckRunTest#inconclusiveControlStopsRunOnlyBeforeAnythingWasMeasured` |
| CT-I07-20.3 | INV11 | TEST-I07-20.3 | JVM TDD | `ControlEndpointsTest#twoCountedFailuresDemoteTargetUntilReprobeWindow` |
| CT-I07-21.1 | INV11 | TEST-I07-21.1 | JVM TDD | `CheckRunTest#directOkSkipsTheFunnelAndRecordsTheDirectFact` |
| CT-I07-21.2 | INV11 | TEST-I07-21.2 | JVM TDD | `LabEngineTest#directAnswerAsksTheSameHelloAndRetriesOnceAfterTimeout` |
| CT-I07-21.3 | INV13 | TEST-I07-21.3 | JVM TDD | `LabReportTest#directOkServicesAreAnnotatedAndNeverBreakTheUniversal` |
| CT-I07-22.1 | INV11 | TEST-I07-22.1 | JVM TDD | `EngineReadinessTest#servingWithinDeadlineIsReady` |
| CT-I07-23.1 | INV16 | TEST-I07-23.1 | JVM TDD | `TgConfigLoadTest#validPrivateLoadKeepsSecretAndPortAndWritesNothing` |
| CT-I07-23.2 | INV16 | TEST-I07-23.2 | JVM TDD | `TgConfigLoadTest#ioErrorOnPrivateReadNeitherMintsNorWrites` |
| CT-I07-23.3 | INV16 | TEST-I07-23.3 | JVM TDD | `TgConfigLoadTest#adoptLegacyValueWhenPrivateIsEmptyOrDamaged` |
| CT-I07-23.4 | INV16 | TEST-I07-23.4 | JVM TDD | `TgConfigLoadTest#unconfirmedWriteReportsPersistedFalseAndKeepsRevision` |
| CT-I07-23.5 | INV18 | TEST-I07-23.5 | JVM TDD | `TgConfigLoadTest#freshMintChoosesPortOutsideHistoricalRange` |
| CT-I07-23.6 | INV18 | TEST-I07-23.6 | JVM TDD | `TgCollisionPolicyTest#zeroAcceptsPlusBadInitStormAllowsRotation` |
| CT-I07-23.7 | INV18 | TEST-I07-23.7 | JVM TDD | `TgCollisionPolicyTest#rotationAbortsWhenBindOrPersistFails` |
| CT-I07-23.8 | INV18 | TEST-I07-23.8 | JVM TDD | `TgCollisionPolicyTest#rotationNoticeOffersConnectUntilFirstAccept` |
| CT-I07-23.9 | INV19 | TEST-I07-23.9 | JVM TDD | `TgStormPolicyTest#streaksArePerClassAndConnectionResetsBoth` |
| CT-I07-23.10 | INV19 | TEST-I07-23.10 | JVM TDD | `TgRelaySessionStormTest#handedOffSocketSurvivesSessionFinallyUntilSchedulerClosesIt` |
| CT-I07-23.11 | INV15 | TEST-I07-23.11 | JVM TDD | `TgJournalTest#rejectBucketFlushesOnlyAtSecondBoundary` |
| CT-I07-23.12 | INV19 | TEST-I07-23.12 | JVM TDD | `TgObservabilityTest#routeDecisionsCoalesceWithinWindow` |
| CT-I07-23.13 | INV15 | TEST-I07-23.13 | JVM TDD | `TgObservabilityTest#staleHintFiresWithLiveTrafficWhenBadInitDominates` |
| CT-I07-23.14 | INV10 | TEST-I07-23.14 | JVM TDD | `TgObservabilityTest#rejectWindowRecordsReasonsWithoutOwnerSampling` |
| CT-I07-23.15 | INV9 | TEST-I07-23.15 | JVM TDD | `TgRouteCooldownTest#earlyProbeIsSingleFlightByLease` |
| CT-I07-23.8 | INV18 | TEST-I07-23.8-A | Headless Android | `TgCollisionRotationInstrumentationTest#badInitStormRotatesPortPersistsAndConnectActionOpensMainActivity` (манифест A24; adversarial F6: свидетель — реальное уведомление и его PendingIntent, не ручной интент теста) |
| CT-I07-23.10 | INV19 | TEST-I07-23.10-A | Headless Android | `TgSessionHoldAcceptanceTest#heldSocketSurvivesUntilSchedulerClosesIt` (манифест A26; adversarial F6: прежний A25 цитировал restart-smoke и held не упражнял) |

## 4. Срезы

### SLICE-I07-1 — Релей и журнал соединений

**INTENT:** увидеть путь каждого соединения выбранных сервисов. Стратегия по-прежнему одна и меняется как сейчас. Релей ничего не перебирает и не переключает.

- CT-I07-1.1 [FUNCTIONAL] INV: INV9 — HEV и режим «только прокси» идут через релей на 1080, движок слушает внутренний порт. TCP и UDP проходят, ClientHello уходит одним куском, медленный DNS одного сайта не задерживает другие, при сбое первого адреса пробуется второй.
- CT-I07-1.2 [FUNCTIONAL] INV: INV10 — одна запись на соединение с выбранным сервисом, поля и исходы по ADR §17.3, для остальных только счётчики без имён.
- CT-I07-1.3 [FUNCTIONAL] INV: INV10 — пауза от 5 с становится обрывом, только если запись TLS не дочитана или запрос остался без ответа.
- CT-I07-1.4 [FUNCTIONAL] INV: INV10 — пока ответа нет, релей читает `TCP_INFO` сокетов к этому адресу. Если подходящие сокеты говорят разное, вывода нет.
- CT-I07-1.5 [CONSTRAINT] INV: INV10 — журнал не больше 10 МБ и 7 дней, не блокирует трафик, потери считаются, файлом делится только пользователь.
- CT-I07-1.6 [FUNCTIONAL] INV: INV13 — прокси запустили в блоке ByeDPI без единого выбранного сервиса: приложение показывает окно «Выберите, для чего применять обход в настройках. Иначе будет обрабатываться весь трафик, что нежелательно.» с кнопкой «ок». Движок запускается независимо от окна.
- CT-I07-1.7 [FUNCTIONAL] INV: INV10 — «Диагностика» показывает за сутки, сколько соединений сервиса прошло и чем закончились остальные, отдельно по сети и стратегии. Сбой DNS и недоступный адрес показаны отдельно и стратегии не засчитаны, QUIC и отменённые соединения не оцениваются, потерянные записи посчитаны.

**STEPS:**
- [x] **STEP-I07-1.1:** окно при пустом выборе (CT-I07-1.6).
- [x] **STEP-I07-1.2:** релей (1.1): порт 1080 у релея, движок на внутреннем порту, порядок остановки VPN → релей → движок.
- [x] **STEP-I07-1.3:** журнал, обрывы, `TCP_INFO` (1.2, 1.3, 1.4, 1.5), сводка по сервисам (1.7) и «Поделиться журналом» в «Диагностике».
- [x] **STEP-I07-1.4:** удалить старую телеметрию (список в ADR §17.3) вместе с её тестами и проверками плана.
- [ ] **STEP-I07-1.5:** телефон.
  - [x] Wi-Fi: `TCP_INFO` в `:engine` читается, имена сайтов видны, каждая оценка совпала с журналом;
  - [x] пятёрка «Следующей» пройдена, оценки поставлены, файл истории отправлен (бывший STEP-I06-6.3);
  - [ ] LTE, 17 стратегий (E497): оценки YouTube совпали с журналом. Открыто: Instagram 👎 под 14 и 15 при исправном TCP, см. [разбор](../notes/phone-log-lte-2026-12-23.md);
  - [ ] «Частный DNS» включён: в журнале имена, а не только адреса;
  - [ ] сутки обычного использования: скорость, память и батарея не хуже, чем без релея.

**ALLOWED FILES (Slice 1):** новые файлы релея и журнала, `HevVpnConfig.kt`, `EngineDefaults.kt`, `VpnModeService.kt`, `ByedpiEngineService.kt` и `byedpi_jni.c`, `EngineOrchestrator.kt` и `MainActivity.kt` (вызовы старой телеметрии и окно), `DiagnosticsActivity.kt`, `TgRelayService.kt` (вызов старой телеметрии), удаляемые файлы телеметрии, тесты, `tools/dpi-bench/`.

### SLICE-I07-2 — Копии движка: «Следующая» без перезапуска

**INTENT:** «Следующая» запускает новую копию движка рядом со старой и переводит на неё новые соединения. Не запустилась — ничего не изменилось. VPN, релей и процесс `:engine` не перезапускаются.

**Не входит:** своя стратегия для каждого сервиса, пять заранее запущенных копий, имя сайта из QUIC, пароль на 1080.

- CT-I07-2.1 [FUNCTIONAL] INV: INV9 — одна стратегия на копию и порт. Копия, которая не запустилась, отключает только свою стратегию. Та же строка второй раз не запускается. После выгрузки не остаётся открытых дескрипторов.
- CT-I07-2.2 [FUNCTIONAL] INV: INV9 — после переключения новые соединения идут в новый порт. Соединения, по которым сервер уже отвечал, дорабатывают на старом. Соединения через прежнюю стратегию без первого байта закрываются сразу и получают настоящий исход. В записи стоит та стратегия, через которую соединение шло.
- CT-I07-2.3 [FUNCTIONAL] INV: INV9 — UDP/443 выбранных сервисов закрыт и посчитан, остальной UDP проходит.
- CT-I07-2.4 [FUNCTIONAL] INV: INV9 — через стратегию идут только выбранные сервисы, остальное — через копию без обхода. Ничего не выбрано — через стратегию идёт всё. Имя неизвестно — соединение начинается без обхода и переходит на стратегию, если выбранный сервис виден в SNI.
- CT-I07-2.5 [FUNCTIONAL] INV: INV9 — смена стратегии не останавливает движок: тот же процесс, новый `runId`. Отказ копии оставляет прежнюю стратегию и её подтверждение. Нет ответа 3 с или процесс умер — остановка и откат нынешним кодом.
- CT-I07-2.6 [FUNCTIONAL] INV: INV12 — общий список показан группами по методу с заголовками, свои строки сверху. «Следующая» без голосов берёт сначала первую строку каждого метода.
- CT-I07-2.7 [FUNCTIONAL] INV: INV12 — из буфера обмена добавляется сразу несколько стратегий, по одной на строке. Плохая строка не мешает остальным, её номер и причина показаны. Повторы пропускаются, стандартная строка сохраняет свой id.

**Устройство**

`EnginePorts.kt` (новый, без Android) владеет шестью копиями: `libbyedpi_c0.so` — без обхода, `c1…c5` — стратегии.

```kotlin
internal data class EnginePort(val slot: Int, val port: Int, val strategyId: String)

/** Одна копия библиотеки: в приложении — JNI, в тестах — подделка. */
internal interface EngineCopy {
    fun start(arguments: List<String>, onExit: () -> Unit): Boolean // ждёт открытия порта; onExit — копия завершилась сама
    fun stop(): Boolean // остановка, конец потока, закрытие res_fds, dlclose
}

internal class EnginePorts(
    copies: List<EngineCopy>,
    freePort: () -> Int,
    closeLinks: (EnginePort) -> Unit,
    onExit: (EnginePort) -> Unit,
) {
    fun open(strategyId: String, arguments: List<String>): EnginePort? // null: копия не запустилась
    fun close()
}

/** Куда идут новые соединения. Меняется только целиком и только в потоке релея. */
internal class EngineRoute(val strategy: EnginePort, val neutral: EnginePort, val services: ServiceHosts) {
    fun portFor(host: String?): EnginePort
}
// Relay: вместо enginePort, strategy и services — route: EngineRoute и fun switchTo(route: EngineRoute)
```

- **Выбор копии в `open`:** та же строка уже запущена → она; есть пустая → пустая; иначе та, которой дольше всех не пользовались: `closeLinks` закрывает её соединения, потом выгрузка. Кольцо из пяти стратегий до выгрузки не доходит.
- **Запуск копии:** строго по одной, перед каждым — `optind = 0`, готовность — `listener_is_bound`. Порт занят другим приложением — ещё две попытки с новым портом. Весь `open` занимает не больше 3 с: до 0,5 с на выгрузку до и после, 2 с на все попытки вместе. Не успел — `null`: оркестратор ждёт ответа 3 с.
- **Старт движка:** `EngineRelay.run` открывает 1080, запускает `c0`, потом стратегию и держит поток до остановки. Не запустилась любая из двух — `ENGINE_FAILED`, как сейчас. `nativeRun`, `nativeRequestStop` и `nativeListenerBound` удаляются.
- **Копия завершилась сама:** `c0` или текущая стратегия — движок останавливается с ошибкой, как сейчас при выходе из `nativeRun`. Прежняя стратегия — релей закрывает её соединения, слот считается пустым.
- **Остановка движка:** `close()` просит остановиться все копии сразу. Не успели за 2 с — процесс завершает нынешний `scheduleKillFallback`.
- **Выгрузка копии:** `request_stop` → конец её потока → закрыть два дескриптора `res_fds` → `dlclose`. ByeDPI сам их не закрывает (`proxy.c:78-80`): на стенде 50 замен оставили 100 открытых дескрипторов, со своим закрытием 3000 замен — ноль. Поток не кончился за 0,5 с — копию больше не используем.
- **Приветствие SOCKS** по-прежнему ждёт копию с текущей стратегией, поэтому проверка на 1080 видит её зависание. Когда известно имя сайта и нужен другой порт, релей закрывает это соединение с движком и открывает другое.
- **Соединение помнит свой порт** в `via: EnginePort`: по нему идёт второй адрес, его `strategyId` попадает в запись. Сейчас `RelayTcpLink.attempted()` берёт стратегию в момент записи, и после переключения она была бы чужой.
- **Адрес без имени** (частный DNS в самом приложении): соединение через копию без обхода. Если SNI в ClientHello — из выбранных, релей открывает тот же адрес через стратегию и отправляет туда ClientHello. Сервер ещё ничего не получал, поэтому это не повтор (INV9.7). Сейчас SNI проверяет сам движок через `-H`; без этого правила обход пропал бы у всех, кто ходит по адресам.
- **Соединения без первого байта** закрываем при переключении, потому что плеер ждёт на них до 30 с: пользователь поставил бы новой стратегии 👎 за старые соединения. Исход считает та же функция, что в `appClosed()`: меньше 2 с — `cancelled`, иначе `hello-lost` или `silent`. То же при остановке: сейчас `finish()` пишет `cancelled` всегда, в журнале с телефона так потерялось 9 исходов. Проверки, которые прислали только приветствие, не трогаем. [решение владельца 2026-12-23]
- **QUIC:** `RelayUdpLink.flow()` не создаёт `Flow` для UDP/443, если имя принадлежит выбранному сервису. В журнал — счётчик `quic_closed` в минутной строке, один раз на адрес. Адрес без имени проходит.

**Команда переключения.** `ByedpiEngineService.ACTION_SWITCH` с теми же полями, что `ACTION_START`:

| Шаг в `:engine` | Не получилось |
|---|---|
| Движок работает (`READY`) | `ENGINE_FAILED`: возвращаться не к чему, оркестратор запускает прежнюю стратегию заново |
| Билет проверен так же, как при старте | `ENGINE_SWITCH_REFUSED` |
| `EnginePorts.open` в потоке `readiness`, не в главном | `ENGINE_SWITCH_REFUSED`, прежняя стратегия работает |
| Под `lifecycleLock`: состояние всё ещё `READY`, `runId + 1`, итог `READY` записан на диск | `ENGINE_SWITCH_REFUSED`, `runId` прежний |
| `relay.switchTo(route)`, затем `ENGINE_READY` с новым `runId`, `dispatchId` и `argsDigest` | — |

`ENGINE_SWITCH_REFUSED = 6` несёт `dispatchId` отклонённого билета, `runId` работающего и текст ошибки.

`EngineOrchestrator`:

- После проверки строки `dispatchSwitch()` вызывает `EngineClientPort.switchTo(arguments, ticketJson)`. Остановки, ожидания выхода и старта нет. `ENGINE_READY` принимает тот же код: `readyIdentityMatches` → `promoteSwitch`.
- `ENGINE_SWITCH_REFUSED` с `dispatchId` текущего билета: вернуть `switchPrevious*`; билет на диске восстановить через `write(PREPARED)` + `commit(runId)`, потому что новый уже перезаписал его. Не удалось — `UNVERIFIED`. Дальше «Следующая» пропускает эту строку и пробует следующую, ручной выбор показывает ошибку.
- Вместе с отправкой — `exitWait.awaitExit` (3 с, уже есть). Процесс исчез → `beginRollback`. Процесс жив, но молчит → `beginRollback` сам отправляет остановку и ждёт выхода процесса. Иначе «Следующая» зависла бы навсегда: упавший процесс ответа не пришлёт.
- `expectedGapOpen` при обычном переключении остаётся `false`: порт 1080 не пропадает. При откате работает как сейчас.
- Удалены: остановка в `onSwitchValidationResult`, `beginSwitchExitWait`, `switchStopDispatched`.

**Аргументы запуска.** `EngineDefaults` отделяет от строки `--hosts` (каждую пару, домены объединяются) и `--port`. Лимит 4096 символов в `startEngine` действует только на оставшуюся часть: сейчас список доменов длиннее примерно 4000 символов движок отвергает, хотя приложение принимает 16 384. `ServiceHosts.of` берёт домены отсюда, а `domain-sets.json` даёт только название группы; домен вне групп — `custom`.

**STEPS:**
- [x] **STEP-I07-2.1:** копии (2.1). `engine_copies.c` по образцу `tools/dpi-bench/native/host.c`, шесть библиотек в `CMakeLists.txt` из одних объектных файлов, `EnginePorts.kt`, тест на эмуляторе. Исправить `byedpi/UPSTREAM.md`: там сказано «логика не менялась», а `request_stop` и `listener_is_bound` добавлены нами. **Выход:** 2.1 и 2.1-A зелёные. **Если `dlclose` на Android не выгружает библиотеку:** 21 файл вместо шести (по 92 КБ), по одному на строку списка, без выгрузки; изменённая строка — после перезапуска прокси.
- [x] **STEP-I07-2.2:** маршрут в релее (2.2, 2.4), `--hosts` уходит из строки движка в релей. Стратегия ещё меняется перезапуском. **Выход:** `RelayTest` и `product_check.sh` зелёные, на стенде невыбранный сайт идёт без обхода.
- [x] **STEP-I07-2.3:** `ACTION_SWITCH` и оркестратор (2.5), старый путь удалён тем же коммитом. **Выход:** 2.5 и 2.5-A зелёные.
- [x] **STEP-I07-2.4:** QUIC (2.3) и размер журнала: два файла по 5 МБ. Час просмотра даёт около 550 КБ, нынешние 2 МБ кончаются за 3,7 часа, а срезу 3 нужны 7 дней.
- [ ] **STEP-I07-2.5:** телефон, Wi-Fi и LTE. Готово, когда выполнено всё:
  - от нажатия «Следующей» до записи с новой стратегией в журнале — не больше 1 с [старт];
  - загрузка файла с невыбранного сайта не прерывается при трёх нажатиях подряд;
  - после 50 переключений дескрипторов у `:engine` не больше, чем было, плюс 10;
  - 13 → 11 при зависшем видео: оно начинает играть без перезапуска YouTube;
  - YouTube при закрытом QUIC начинает видео не позже 3 с.
  - строки с 29 по 32 (E498) показывают видео на LTE и на Wi-Fi.
  - **Уже видно на LTE (E499):** строка 29 показывает видео; зависшее видео оживает после «Следующей» без перезапуска YouTube; при закрытом QUIC первое соединение с сервером видео — через 2 с.
  - **LTE, строки списка — готово (E501):** 30, 31 и 32 показывают видео, 44 из 44; вся первая группа на LTE проверена. Остались Wi-Fi и остальные пункты.
- [x] **STEP-I07-2.6:** список по методам, четыре строки заменены (E498). **Выход:** 2.6 зелёный, стенд 10 из 10 для новых строк.
- [x] **STEP-I07-2.7:** список из 26 строк и девяти методов, импорт пачкой (E502). **Выход:** 2.6 и 2.7 зелёные, стенд 10 из 10 для всех строк.

**ALLOWED FILES (Slice 2):** новые `EnginePorts.kt`, `engine_copies.c`; `Relay.kt`, `RelayTcpLink.kt`, `RelayUdpLink.kt`, `EngineRelay.kt`, `ServiceHosts.kt`, `EngineDefaults.kt`, `ConnectionJournal.kt`, `ConnectionSummary.kt`, `DiagnosticsActivity.kt` и строки к нему, `ByedpiNativeBridge.kt`, `byedpi_jni.c`, `CMakeLists.txt`, `UPSTREAM.md`, `ByedpiEngineService.kt`, `ByedpiEngineClient.kt`, `EngineResults.kt`, `EngineOrchestrator.kt`, `ByeZapretApplication.kt` (`EngineClientPort`), `StrategyPool.kt`, `NextShortlist.kt`, `UserStrategyListStore.kt`, `StrategyPoolUi.kt`, `MainActivity.kt` (заголовки групп, подсказка у кнопки VPN), `VpnStartGate.kt`, тесты, `run_android_acceptance.sh` (селектор), `tools/dpi-bench/`.

**Откат среза:** вернуть коммит. Форматы на диске прежние, в минутной строке журнала добавляется одно поле.

### SLICE-I07-3 — Проверка стратегий и предложения

**INTENT:** приложение само находит рабочие стратегии: сначала по кнопке, потом в фоне. Переключает пользователь.

**Не входит:** автопереключение, своя стратегия для каждого сервиса, новые строки вне списка, движок YouTube внутри приложения, проверка середины видео. Обрывы посреди потока видит живой журнал; в журналах с телефона их нет.

- CT-I07-3.1 [FUNCTIONAL] INV: INV11 — фоновый прогон начинается через 60 с после первого соединения с выбранным сервисом [старт], если экран включён и активная сеть — не чужой VPN. Следующий — не раньше чем через 3 часа после начала прошлого в той же сети, после «неясно» по всем — через 15 минут. Перезапуск VPN и процесса паузу не сбрасывает. Кнопка от паузы не зависит.
- CT-I07-3.2 [FUNCTIONAL] INV: INV11 — кнопка «Проверить стратегии» проходит весь список и сервисы по очереди, первым — YouTube. Контроль перед каждым сервисом и после него; не прошёл — итоги этого сервиса отброшены. «Работает» — 2 из 3 раундов на каждом адресе. «Не работает» — только если после неё на том же имени прошла другая стратегия, иначе «неясно» (E499). Второе нажатие останавливает прогон, процесс завершается вместе с ним.
- CT-I07-3.3 [FUNCTIONAL] INV: INV13 — пятёрка строится по голосам, итогам проверки и порядку списка. Между прошедшими первой идёт более быстрая, разница меньше 100 мс не считается. Стратегию оцениваем по худшему из выбранных сервисов; если все где-то не работают, выше та, что открывает больше. Отвергнутые проверкой выходят из пятёрки, пока остаётся хотя бы две другие.
- CT-I07-3.4 [FUNCTIONAL] INV: INV13 — сервис работает плохо — шторка говорит об этом. Замену предлагаем, только если она проверена и не ломает остальные выбранные сервисы; иначе советуем запустить проверку. «Следующая» включает именно предложенную. Без нажатия ничего не меняется. Каждое предложение записано в историю оценок.
- CT-I07-3.5 [CONSTRAINT] INV: INV11 — свои ClientHello ограничены настраиваемо (`LabSettings`, INV11.5): по умолчанию не больше десяти попыток на имя за окно 5 с, окно общее для всех веток лаборатории; после серии быстрых ответов — пауза. Прогон не дольше 20 минут. Запрос мимо стратегии к выбранному сервису не уходит никогда. Смена сети останавливает прогон.
- CT-I07-3.6 [FUNCTIONAL] INV: INV10 — «сервис работает плохо» считается по решённым попыткам текущей стратегии в текущей сети: успех засчитан с первым байтом, а не когда соединение закрылось. Каждый сайт сервиса судим отдельно, и винить стратегию можно, только если кто-то другой в это время отвечал. Переключение начинает счёт заново. В пятёрке живой трафик важнее проверки.
- CT-I07-3.7 [FUNCTIONAL] INV: INV11 — попытка идёт через тот же релей и те же копии ByeDPI, что и живой трафик, в процессе `:lab` на своих портах. Исход называет релей. Копия не запустилась — это не минус стратегии.
- CT-I07-3.8 [FUNCTIONAL] INV: INV11 — адреса сервера видео берём из журнала этой сети, самые частые первыми. Журнала нет — спрашиваем `redirector.googlevideo.com` через стратегии по очереди. Для YouTube второй адрес — всегда `youtubei`. Для остальных сервисов — два самых частых имени с разных сайтов, без журнала — главный сайт.
- CT-I07-3.9 [CONSTRAINT] INV: INV11 — итог действует для своей сети, сервиса, точной строки и версии движка, 7 дней. «Неясно» прежний итог не стирает. Прогон, умерший вместе с процессом, виден как прерванный, следующий пропускает строку, на которой он умер.

**Устройство: что построено (кнопка и запуск от трафика)**

| Файл | Что делает |
|---|---|
| `LabHello.kt` | Свой ClientHello: ~1550 байт, постквантовая группа, случайные ключи |
| `LabEngine.kt` | Одна попытка: SOCKS к своему релею → ClientHello → запись релея. Ещё короткий HTTPS для поиска адресов |
| `CheckTargets.kt` | Какие имена проверять |
| `CheckRun.kt` | Весь прогон: отбор, подтверждение, контроль, лимиты. Без Android и без сети, часы снаружи |
| `StrategyChecks.kt` | `strategy-checks.json`: ход прогона, итоги, пропущенные строки. Пишет только `:lab` |
| `Lab.kt` | Всё вместе без Android: этот же код гоняет стенд (`lab_check.sh`) |
| `LabService.kt` | Процесс `:lab`: контроль, чужой VPN, старт и стоп. По кнопке — с уведомлением, сам — без него. После прогона процесс завершается |
| `CheckSchedule.kt` | В `:engine`: пора ли начинать самому. Повод — запись релея о выбранном сервисе, часы и таймер снаружи |

- **Настройки** `:lab` читает один раз при старте: между живыми процессами они не синхронизируются, поэтому процесс и живёт один прогон.
- **Попытки** пишутся в отдельный журнал `noBackupFilesDir/lab` с `"origin":"lab"`: в сводку «Диагностики» не попадают, в файл для отправки входят вместе с итогами и строками всех стратегий.

- **Фоновый прогон** `:engine` запускает через `bindService(BIND_AUTO_CREATE)`: `startForegroundService` из фона Android 12+ разрешает не всем. Прокси остановлен — прогон закончен. Конец прогона `:engine` видит как разрыв связи и сразу отпускает сервис, иначе Android запустил бы его снова. На этот случай `:lab` ещё раз сверяется с паузой.
- **Пауза** считается от начала прогона, которое `:lab` пишет в `strategy-checks.json` для каждой сети. Прогон, который ничего не узнал (нет интернета, всё «неясно», остановлен до итогов), повторяется через 15 минут.

**Устройство: предложение в шторке**

| Файл | Что делает |
|---|---|
| `ServiceHealth.kt` | В `:engine`: решённые попытки за 10 минут, «плохо» и «хорошо» по сайтам. Без Android, часы снаружи |
| `LiveTraffic.kt` | `live-traffic.json`: что плохо сейчас и итоги по строкам за 7 дней. Пишет только `:engine` |
| `Proposal.kt` | В процессе приложения: какая замена и есть ли она |
| `NextOnPhone.kt` | Всё, что знает «Следующая»: голоса, проверки, живой трафик. Тексты для шторки |

- Релей сообщает исход каждой попытки сразу (`ConnectionLog.decided`), о невыбранных сайтах — без имени.
- Предложение исчезает, когда сменились стратегия или сеть, прокси остановлен или сервис снова работает. Пока плохо, `:engine` пересчитывает раз в 30 с: неудачи стареют и без новых соединений.
- Отдельного `proposal.json` нет: предложение зависит от голосов, а они в процессе приложения. Итоги проверки и живого трафика уходят в файл для отправки, предложения — в историю оценок; `phone_log.py` ставит их рядом с голосами.

**Слепые зоны, которые план знает и пока не закрывает**

- **Свой ClientHello может проходить там, где живой не проходит, и наоборот.** Стенд и эмулятор этого не покажут. Не совпало на телефоне — итогам не верим и переходим на живые байты. **2026-12-24: не совпало (E506)** — в лаборатории video 1550 байт, в живом трафике 1567; `pool-42` прошёл в лаборатории и не работает в жизни. Переход на живые байты — следующий срез.
- **«Wi-Fi» — одна сеть на все города.** В другом доме прежние итоги живут, пока не пройдёт новая проверка. Для друзей и поездок: нажать кнопку на новом месте.
- **Проверка добавляет запросы к живому трафику.** На одно имя их может стать больше, чем мы видели в журналах (до 19 в минуту у самого YouTube). Наказания за повторы журналы не показывают, но такого темпа и не было.
- **Голос важнее проверки 7 дней,** даже если сеть с тех пор изменилась. Сравним в STEP-I07-3.5.
- **Мало соединений — нет вывода.** Instagram с тремя неудачами и тишиной вокруг останется без предложения: винить стратегию нечем.
- **Две стратегии в пятёрке для двух сервисов:** если ни одна не открывает оба, спасёт только своя стратегия для каждого сервиса. Это следующий инкремент.

**STEPS:**
- [x] **STEP-I07-3.1:** одна попытка: ClientHello, движок лаборатории, адреса (3.7, 3.8). Код и JVM готовы, сверка с живым трафиком — в STEP-I07-3.5.
- [x] **STEP-I07-3.2:** прогон целиком по кнопке, итоги в «Диагностике», порядок «Следующей» (3.2, 3.3, 3.5, 3.9). **Выход:** JVM, `lab_check.sh` и 3.2-A на эмуляторе зелёные (E503, прогон `51473461481`).
- [x] **STEP-I07-3.3:** запуск от трафика и пауза (3.1). Код и JVM готовы; что прогон без уведомления доживает до конца на телефоне, покажет STEP-I07-3.5.
- [x] **STEP-I07-3.4:** «сервис работает плохо», живой трафик в пятёрке и предложение в шторке (3.4, 3.6). Правило подобрано по семи журналам с телефона. JVM, мутации и 3.4-A на эмуляторе зелёные (E505, прогон `51573010817`).
- [ ] **STEP-I07-3.5:** телефон, одна сессия на все срезы, потом 7 дней.
  - **Первым:** кнопка на LTE и на Wi-Fi. На LTE видео обязаны открыть №1 и №5 (pool-11, pool-33) и не открыть №15 и №10 (pool-39, pool-12) (E502). `-r-6+se -s3+s` в списке нет, её кнопка не проверяет. Не совпало — остальное не проверяем: проверка, которая не повторяет живой трафик, бесполезна;
  - **Первый заход сделан 2026-12-24 (E506), LTE, один лог.** Совпало: №1, №2, №5, №8 работают и в проверке, и в живом трафике; №10 и №15 не работают ни там, ни там. Три дефекта починены: «Проверка закончена» без единого вердикта (`CheckState.NO_ANSWER`), нумерация (INV12.7 — свои после стандартных, диагностика показывает номер), причина молчания шторки пишется в лог.
  - **Осталось от этого захода:** ClientHello лаборатории (video 1550 байт) не равен живому (1567) — `pool-42` уже дал ложную «прошла»; лаборатория должна брать живые байты из реле. Предложение в шторке на телефоне владелец не увидел — ждём строку `proposal` в следующем логе;
  - предложение: после проверки включить вручную заведомо плохую строку, открыть YouTube — через полминуты шторка говорит о сбое, «Следующая» включает рабочую;
  - края экранов: в настройках и «Диагностике» верхние и нижние кнопки не заходят под строку состояния и полосу жестов (E505);
  - без журнала (данные приложения очищены) проверка сама находит серверы видео;
  - остаток STEP-I07-1.5 и STEP-I07-2.5;
  - 7 дней: таблица «проверка, живой трафик и предложения против голосов» (`tools/dpi-bench/phone_log.py`) и решение владельца об автопереключении.

**ALLOWED FILES (Slice 3):** новые файлы из таблиц, `RelayTcpLink.kt`, `ConnectionRecord.kt`, `ConnectionJournal.kt`, `ConnectionSummary.kt`, `EngineRelay.kt`, `ByedpiEngineService.kt`, `ByedpiEngineClient.kt`, `NextShortlist.kt`, `StrategyPool.kt`, `DpiFeedbackStore.kt`, `PoolLadderPort.kt`, `AppContainer.kt`, `ByeZapretApplication.kt`, `DiagnosticsActivity.kt`, `activity_diagnostics.xml`, шторка (`ContourShade.kt`, `VpnModeService.kt`, `TgRelayService.kt`, `notification_feedback.xml`), `FeedbackHistoryLog.kt`, `MainActivity.kt`, `AndroidManifest.xml` (процесс `:lab`, `WAKE_LOCK`), `strings.xml`, тесты, манифест тестов Android, `tools/dpi-bench/`, `.github/skills/strategy-lab/`.

**Откат среза:** вернуть коммит. `strategy-checks.json`, `live-traffic.json` и журнал `lab` остаются на диске, их никто не читает.

### SLICE-I07-4 — Сохранение доменов без сессии прокси (дефект D1)

**INTENT:** на чистой установке (прокси ни разу не запускался, сессии нет) выбор доменов сохраняется, и проверка становится доступной — как требует INV9.11. До этого `saveDomainSet()` выходил при `preset == null` до сохранения: порочный круг «домены нельзя сохранить без сессии, проверку нельзя запустить без доменов».

**Не входит:** переименование и редактирование списков доменов (бэклог B11); поведение при имеющейся сессии (CT-I05-6.2 не меняется); применение при запущенном обходе — по-прежнему только через владельца переключения (`selectStrategy`), поправка E1 обязательна.

- CT-I07-4.1 [FUNCTIONAL] INV: INV9 — preset для сохранения доменов выводится из текущей сессии; сессии нет — из staged-выбора оркестратора (`activeStrategy.line`); выбора нет — из первой строки каталога (решение владельца, 2026-12-25). Живая сессия всегда выигрывает у fallback (CT-I05-6.2). Невалидный fallback → preset не определён, сохранение честно отклоняется и ничего не пишет.

**Устройство:** `presetForSession(session, fallbackLine)` — чистая функция в `StrategySnapshot.kt` (материализация строки через `SessionStateStore.materialize`); `MainActivity.saveDomainSet()` передаёт fallback: `orchestrator.uiState.activeStrategy.line ?: userListStore.load().firstOrNull()?.sourceLine`. Применение после валидации не меняется.

**STEPS:**
- [x] **STEP-I07-4.1:** preset без сессии (4.1). **Выход:** `StrategySnapshotTest` зелёный, мутация fallback убита, полный локальный гейт зелёный. Телефон (чистая установка: домены сохраняются, проверка запускается) — NOT RUN до ручного прогона владельца.

**ALLOWED FILES (Slice 4):** `StrategySnapshot.kt` (`presetForSession`), `MainActivity.kt` (только `saveDomainSet`), `StrategySnapshotTest.kt`, этот план, `test_plan_consistency.py` (диапазон срезов I07 расширен 1–3 → 1–4), ledger.

**Откат среза:** вернуть коммит. Форматы на диске не меняются.

### SLICE-I07-5 — Мёртвая цель не обнуляет проверку сервиса; NO_ADDRESS; вывод по группам (дефект B2/P5)

**INTENT:** если у цели не осталось живых имён, воронка идёт дальше по живым целям, а не хоронит весь сервис одним «неясно» (замер зонда S1-A и поле: 26 стратегий «неясно» при 5–7 попытках). Вердикты считаются по живым целям, но WORKS требует прохождения каждой цели (INV11.6) — без пройденной максимум PASSED (решение владельца 2026-12-25: потолок, не флаг в хранилище). Прогон без единой живой цели получает отдельный исход NO_ADDRESS. Диагностика и отчёт открываются выводом по группам выбранных сервисов: универсальная стратегия (#N) называется только при WORKS во всех сервисах текущей сети, иначе прямо говорится, что её нет.

**Не входит:** смешение сетей в теле отчёта и на экране (B5; вывод по текущей сети считается уже здесь); массовый провал без свидетеля при живых именах (семантика E499/`vouched()` не меняется); разводка производителей `no-tcp` (B3/B4); устройство — NOT RUN.

- CT-I07-5.1 [FUNCTIONAL] INV: INV11 — цель без живых имён кандидатов не фильтрует (воронка по живым целям продолжается, вопросы задаются); WORKS требует прохождения каждой цели: пройдены только живые → максимум PASSED; провал по живой цели при свидетеле → по-прежнему FAILS.
- CT-I07-5.2 [FUNCTIONAL] INV: INV11 — ни одна цель не осталась живой → состояние `NO_ADDRESS` («адреса не отвечают»), отличимо от `NO_ANSWER` (цели отвечали, не прошёл никто); формулировки в отчёте и на экране различают случаи.
- CT-I07-5.3 [FUNCTIONAL] INV: INV13 — вывод называет универсальной стратегию только со статусом WORKS в каждом проверенном сервисе текущей сети (строгий смысл, решение владельца); такой нет при наличии рабочих — прямая строка «Универсальной стратегии нет»; ни одного WORKS нигде — вывода нет.

**Устройство:** `check()` применяет фильтр воронки только к целям с оставшимися именами; все цели мертвы → все стратегии `UNCLEAR` по сервису. `confirm()` по мёртвой цели даёт 0 проходов из 1 вопроса — вклад PASSED (потолок без новых полей). `run()` различает `NO_ADDRESS`/`NO_ANSWER` по факту живой цели. `LabReport.conclusion(services, network)` — чистая функция вывода для отчёта и экрана диагностики; `strategy-checks.json` формата не меняет (новое wire-значение состояния читается толерантно).

**STEPS:**
- [x] **STEP-I07-5.1:** воронка и потолок (5.1). **Выход:** `CheckRunTest` зелёный по 5.1, мутация воронки убита, полный локальный гейт зелёный. Устройство — NOT RUN.
- [x] **STEP-I07-5.2:** NO_ADDRESS (5.2). **Выход:** `CheckRunTest`/`LabReportTest`/`LabStatusTest` зелёны по 5.2, мутация исхода убита. Устройство — NOT RUN.
- [x] **STEP-I07-5.3:** вывод и универсальная (5.3). **Выход:** `LabReportTest` зелёный по 5.3, мутация фильтра сети убита; экран диагностики компилируется в CI. Устройство — NOT RUN.

**ALLOWED FILES (Slice 5):** `CheckRun.kt`, `LabReport.kt`, `LabStatus.kt`, `DiagnosticsActivity.kt` (только подключение вывода), `CheckRunTest.kt`, `LabReportTest.kt`, `LabStatusTest.kt`, этот план, реестр (INV11.18, INV11.19, INV13.9), `test_plan_consistency.py` (диапазон срезов I07 расширен 1–4 → 1–5), ledger.

**Откат среза:** вернуть коммит. Формат `strategy-checks.json` не меняется; записи с wire `no-address` старым чтением дают null-статус (существующее поведение).

### SLICE-I07-6 — Отказ движка пишется отдельно от «TCP не установился» (дефект B3/P4)

**INTENT:** пять производителей `no-tcp` — два разных события: движок ответил ненулевым кодом SOCKS5 (код выбрасывался, в журнале голый `no-tcp`) и сокеты в SYN_SENT. Развести: новый исход `engine-refused` + поле `engine_code` в записи попытки, разные слова в отчёте и диагностике («движок отказал (код N)»). Граница среза — только данные и показ, поведение прежнее (паритет): семантику снятия имени и вины меняет B4 по накопленным данным (решение по границе — 2026-12-25, обоснование в ledger E516).

**Не входит:** снятие имени из-за отказа движка (B4); вина стратегии за `engine-refused` (`blamesStrategy` остаётся false до B4); код в прогресс-строке лаборатории (`CheckProgress` несёт только wire — «движок отказал» без кода); устройство — NOT RUN.

- CT-I07-6.1 [FUNCTIONAL] INV: INV10 — ненулевой код SOCKS5 движка даёт попытке исход `engine-refused` с `engine_code` в записи; приложение получает тот же код, что раньше; старые записи `no-tcp` читаются как прежде.
- CT-I07-6.2 [FUNCTIONAL] INV: INV11 — потребитель-паритет B3: `engine-refused` в лаборатории снимает имя в прогоне и входит в счётчик отказов подряд ровно как `NO_TCP` (поведение не меняется; это зафиксированный паритет, B4 перевернёт тест сознательно).
- CT-I07-6.3 [FUNCTIONAL] INV: INV10 — отчёт показывает «движок отказал (код N)» отдельно от «соединение по TCP не установилось», старые записи рендерятся прежними словами; наблюдение по имени при одних отказах движка не приговаривает имя.

**Устройство:** `Outcome.ENGINE_REFUSED` + `Attempt.engineCode` (сериализация условным ключом `engine_code`); производитель один — `engineAnswered()` в `RelayTcpLink` (лаборатория идёт тем же путём, INV11.1); `attemptFailed`/`attempted` пробрасывают код. Паритетные потребители: переход к следующему адресу в релее, снятие имени и счётчик в `CheckRun`, множество наблюдений в `LabReport`. Слова: `LabStatus.outcomeName` (метка с суффиксом кода), ресурс диагностики.

**STEPS:**
- [x] **STEP-I07-6.1:** производитель и запись (6.1). **Выход:** `RelayTest` зелёный по 6.1, мутация кода убита, существующий пин refused-сценария обновлён на новый исход. Устройство — NOT RUN.
- [x] **STEP-I07-6.2:** паритет лаборатории (6.2). **Выход:** `CheckRunTest` зелёный по 6.2, мутация снятия имени убита. Устройство — NOT RUN.
- [x] **STEP-I07-6.3:** показ и слова (6.3). **Выход:** `LabReportTest` зелёный по 6.3, мутация группировки убита; экран диагностики компилируется в CI. Устройство — NOT RUN.

**ALLOWED FILES (Slice 6):** `ConnectionRecord.kt`, `RelayTcpLink.kt`, `CheckRun.kt` (только паритетные потребители), `LabReport.kt`, `LabStatus.kt`, `DiagnosticsActivity.kt` (только слово исхода), `res/values/strings.xml` (один ресурс), `RelayTest.kt`, `CheckRunTest.kt`, `LabReportTest.kt`, `ConnectionJournalTest.kt`, `LabEngineTest.kt` (пины исходов B3), этот план, реестр (INV10.11, INV11.12, INV11.15), `test_plan_consistency.py` (диапазон срезов I07 расширен 1–5 → 1–6), ledger.

**Откат среза:** вернуть коммит. Записи журнала с `engine-refused`/`engine_code` старым чтением: исход неизвестен словарям строк — показывается общим словом, поле игнорируется.

### SLICE-I07-7 — Имя снимает только DNS; NO_TCP и отказ движка — курсор стратегии (дефект B4/P6)

**INTENT:** снятие имени (`removeAt(0)`) построено на неверном допущении «адрес мёртв для всех»: пары P6 (тот же адрес, Δt=4 с: отказ на одной стратегии, `ok` на другой) доказывают зависимость от строки. По решению владельца (2026-12-25): имя снимает только DNS (резолвер один на все копии — уровень имени); `NO_TCP` и `engine-refused` переводят только текущую стратегию к следующему имени (курсор), имя остаётся остальным. Цена (мёртвое имя спрашивается каждой стратегией) принята как эксперимент до полевых логов; темп ограничивает INV11.5. Вина исходов не меняется (C1, ledger E517).

**Не входит:** вина `ENGINE_REFUSED` (C1 — после device-логов); ужесточение `vouched()` до имени свидетеля; живой релей (переход к следующему адресу там уже построчный); устройство — NOT RUN.

- CT-I07-7.1 [FUNCTIONAL] INV: INV11 — пара P6 в одном прогоне: `engine-refused` на имени X у s1 не отнимает X у s2; s2 спрашивает X сам и проходит по нему; вердикты обеих честные.
- CT-I07-7.2 [FUNCTIONAL] INV: INV11 — `NO_TCP` не снимает имя (каждый кандидат спрашивает его один раз, дальше курсор); DNS снимает для всех как прежде; «цель ответила» теперь значит: был ответ вне {DNS, NO_TCP, engine-refused} — прогон без единого такого ответа по-прежнему `NO_ADDRESS` (INV11.19).

**Устройство:** `Target.answered`; `select()` — курсор кандидата по ещё не спрошенным им (`tried`), снятие — только DNS. Воронка (срез 5) фильтрует по `answered`, все цели не ответили → все `UNCLEAR`; `run()` различает `NO_ADDRESS` по `sawAnswer`.

**STEPS:**
- [x] **STEP-I07-7.1:** курсор и пара P6 (7.1). **Выход:** `CheckRunTest` зелёный по 7.1, мутация снятия убита. Устройство — NOT RUN.
- [x] **STEP-I07-7.2:** NO_TCP/DNS и NO_ADDRESS (7.2). **Выход:** `CheckRunTest` зелёный по 7.2, мутация курсора убита, пины срезов 5–6 обновлены сознательно. Устройство — NOT RUN.

**ALLOWED FILES (Slice 7):** `CheckRun.kt`, `CheckRunTest.kt`, этот план, реестр (INV11.12, INV11.15, INV11.19, INV11.20), `test_plan_consistency.py` (диапазон срезов I07 расширен 1–6 → 1–7), ledger, заметка предложений (аддендум решения к P6 в блоке 17).

**Откат среза:** вернуть коммит. Форматы на диске не меняются.

### SLICE-I07-8 — Отчёт и экран не смешивают сети (дефект B5/P2)

**INTENT:** шапка обещает одну сеть, «Результаты» показывали все — два правила в одном отчёте (блок 17 P2). Решение владельца (2026-12-25): фильтр по сети статуса + одна честная строка-указатель о чужих результатах. Хранилище не трогаем (INV11.8): не показываются, не удаляются. Вывод среза 5 уже фильтрует — теперь и тело.

**Не входит:** удаление/архивация чужих результатов; группировка по всем сетям (отвергнуто владельцем); устройство — NOT RUN.

- CT-I07-8.1 [FUNCTIONAL] INV: INV13 — «Результаты» отчёта и блоки экрана диагностики содержат только группы сети статуса; при чужих группах — одна строка «Есть результаты в других сетях: …» с именами сетей; статуса нет — показывается всё (обещания одной сети не было).

**Устройство:** `LabReport.of` фильтрует `CheckedService` по `status.network` (null → всё); `LabReport.otherNetworksNote(services, network)` — чистая функция строки-указателя для отчёта и экрана; `DiagnosticsActivity` фильтрует во `work` и добавляет строку после блоков.

**STEPS:**
- [x] **STEP-I07-8.1:** фильтр и указатель (8.1). **Выход:** `LabReportTest` зелёный по 8.1, мутация фильтра убита; экран компилируется в CI. Устройство — NOT RUN.

**ALLOWED FILES (Slice 8):** `LabReport.kt`, `DiagnosticsActivity.kt` (только фильтр и строка), `LabReportTest.kt`, этот план, реестр (INV13.10), `test_plan_consistency.py` (диапазон срезов I07 расширен 1–7 → 1–8), ledger.

**Откат среза:** вернуть коммит. Форматы не меняются.

### SLICE-I07-9 — Отчёт не обвиняет в легальной плотности (дефект B6, наследник D4)

**INTENT:** наблюдение «до N раз за 60 секунд» при пороге 3 меряло против лимита 10/мин, которого больше нет: владелец заменил его окном 10/5 с (INV11.5), плотность ограничивает `AttemptGate` конструктивно. Чужие часы (D4) обвиняли легальное поведение в каждом отчёте. Удаляем наблюдение и его счётчик; число попыток по имени остаётся фактом в «Что видела проверка». Сюда же — фикстура чужого полевого отчёта (B13): смешанные сети + «неясно» состоянием — без смешения и без изобретённых вердиктов.

**Не входит:** числа `LabSettings` (как приняланы); плотность в окне (гейт — не отчёт); устройство — NOT RUN.

- CT-I07-9.1 [FUNCTIONAL] INV: INV11 — журнал с легальной плотностью (внутри окна 10/5 с) не даёт обвинительной строки «до N раз за 60 секунд»; попытки видны фактом («попыток N») в «Что видела проверка».

**Устройство:** из `LabReport` удаляются `Seen.perMinute`, `busiestMinute`, `PER_NAME_PER_MINUTE_NOTICE` и строка наблюдения по плотности; остальные наблюдения (имя не ответило / одни отказы движка) не меняются.

**STEPS:**
- [x] **STEP-I07-9.1:** удаление наблюдения (9.1). **Выход:** `LabReportTest` зелёный по 9.1 + фикстура B13, мутация убита. Устройство — NOT RUN.

**ALLOWED FILES (Slice 9):** `LabReport.kt`, `LabReportTest.kt`, этот план, `test_plan_consistency.py` (диапазон срезов I07 расширен 1–8 → 1–10), ledger.

**Откат среза:** вернуть коммит. Форматы не меняются.

### SLICE-I07-10 — Повторный found() при смерти всех имён цели (дефект B8/P7)

**INTENT:** `found()` зовётся только при пустом списке в начале прогона; если все имена цели умерли по ходу, свежие не запрашиваются никогда — а адреса кэшей googlevideo меняются на ходу. Один повторный `found()` на цель за прогон, когда цель не ответила никому; темп — тот же пейсинг (`send` → `AttemptGate`, INV11.5). Решения владельца по числам (окно 10/5 с, кулдаун 2 с, ответ 1,9 с) не меняются.

**Не входит:** повтор при частичной смерти (кто-то ответил); второй повтор; обновление адресов «заранее» по расписанию; устройство — NOT RUN.

- CT-I07-10.1 [FUNCTIONAL] INV: INV11 — все найденные имена цели умерли в прогоне → FINDER спрашивается ровно ещё раз; свежие имена идут в выборку в этом же прогоне; второй повтор за прогон не делается.

**Устройство:** `Target.refreshed`; в `check()` после `select()` при `!answered && !refreshed && candidates.isNotEmpty()` — `found()` ещё раз, замена имён, повторная выборка по тем же кандидатам. `found()` идёт через `send()` (пейсинг) как прежде.

**STEPS:**
- [x] **STEP-I07-10.1:** повторный found (10.1). **Выход:** `CheckRunTest` зелёный по 10.1, мутация убита. Устройство — NOT RUN.

**ALLOWED FILES (Slice 10):** `CheckRun.kt`, `CheckRunTest.kt`, этот план, реестр (INV11.21), `test_plan_consistency.py` (диапазон срезов I07 расширен 1–8 → 1–10), ledger.

**Откат среза:** вернуть коммит. Форматы не меняются.

> Дополнение к срезу 10 (решение владельца `preset_too`, 2026-12-25): повторный `found()` разрешён и целям с заданными именами — только с именами вида googlevideo (журнальные имена video-цели в проде — основной случай; FINDER возвращает именно такие). Расширение CT-I07-10.1, INV11.21 дополнен.

### SLICE-I07-11 — Контроль различает «нет сети» и «Google не отвечает» (дефект B7/P11)

**INTENT:** контроль сейчас — `CONTROLS.any(::opens)`: при штрафе ТСПУ по Google-IP прогон не отличает «нет сети» от «Google молчит» и уходит в NO_ADDRESS/NO_ANSWER с видом приговора. Дизайн (делегирован владельцу ассистенту как senior/owner): проба раздельная — интернет (example.com, один повтор при неудаче) и Google (gstatic). GOOGLE_SILENT — страйк; два страйка подряд → отдельное состояние `GOOGLE_SILENT`; ONLINE страйк сбрасывает; OFFLINE → NO_CONTROL как прежде. Продовый `find()` ничего не значит для не-googlevideo целей — поэтому preset-refresh среза 10 ограничен именами вида googlevideo (см. дополнение выше).

**Не входит:** классификация сервисов по зависимости от Google (прерванный прогон сохраняет завершённые сервисы, как NO_CONTROL посреди); понижение вердиктов вместо прерывания; устройство — NOT RUN.

- CT-I07-11.1 [FUNCTIONAL] INV: INV11 — две GOOGLE_SILENT подряд на точках контроля → состояние GOOGLE_SILENT (не NO_CONTROL), вердиктов прерванного сервиса нет; одна GOOGLE_SILENT, сброшенная ONLINE, прогон не прерывает; OFFLINE по-прежнему NO_CONTROL до любых попыток.

**Устройство:** `Probe` в `CheckRun`; `control: () -> Probe` через `Lab` в `LabService` (`opens(example)` с повтором → gstatic); страйки в `CheckRun` (`GOOGLE_STRIKES = 2`); `CheckState.GOOGLE_SILENT` + строки в `LabStatus` и `LabReport`. Харнесс-тесты переведены с Boolean на Probe (сознательные пины).

**STEPS:**
- [x] **STEP-I07-11.1:** раздельная проба + GOOGLE_SILENT (11.1) и preset-refresh (10.1). **Выход:** `CheckRunTest` зелёный по 10.1/11.1, `LabReportTest`/`LabStatusTest` по строке состояния, мутации убиты. Устройство — NOT RUN.

**ALLOWED FILES (Slice 11):** `CheckRun.kt`, `Lab.kt`, `LabService.kt`, `LabStatus.kt`, `LabReport.kt`, `CheckRunTest.kt`, `LabEngineTest.kt` (пин control), `LabReportTest.kt`, `LabStatusTest.kt`, этот план, реестр (INV11.21 доп., INV11.22), `test_plan_consistency.py` (диапазон срезов I07 расширен 1–10 → 1–11), ledger.

**Откат среза:** вернуть коммит. Форматы не меняются.

### SLICE-I07-12 — Hardening B16 по аудиту: статус не чаще 500 мс, shutdown без домработы, хвост журнала в отчёт

**INTENT:** пере-аудит P13–P15 по коду (2026-12-25), релизный трек сессии 1 (решение владельца `scope_a`: только дешёвое и безопасное; дорогое — MVP+). P13 подтверждён: `Lab.show()` → `StrategyChecks.write(status)` = полный read-modify-write JSON-файла на каждый шаг прогона (прогресс, пейсинг-сны, каждая попытка). P14 подтверждён с уточнённой причиной: `leave()` на главном потоке (onDestroy/ACTION_STOP) ждёт `journal.close(1000)`; ожидание съедает домработу писателя (prune при старте процесса/по суткам) и запись на медленной флеше. P15 подтверждён: `reportText()` читает весь лабораторный журнал в память.

**Не входит:** переписывание формата статуса/журнала; укорочение ожидания сброса с потерей хвоста (ждём на фоне, а не режем); prune на обычном пути; устройство — NOT RUN.

- CT-I07-12.1 [FUNCTIONAL] INV: INV14 — (a) повторные промежуточные записи статуса внутри 500 мс не переписывают файл (при неизменном `trying`), после интервала — переписывают, смена `trying` и терминальная запись проходят всегда; (b) закрывающая порция журнала не прунит старые строки, обычный путь прунит как прежде; (c) хвостовое чтение возвращает последние строки целиком и по порядку, частичная первая строка отбрасывается.

**Устройство:** `StrategyChecks.write(status, force)` + троттлинг 500 мс по его часам; `Lab.end()` — force. `ConnectionJournal.writeBatch`: `if (!closing) prune()`; `readTail(dir, maxBytes)` (байтовый хвост, UTF-8 после выравнивания на границу строки). `LabService.leave()`: синхронно — stopSelf/end/сервисы уведомления; `journal.close()` + killProcess — на фоновом потоке. `DiagnosticsActivity.reportText()` — `readTail(..., 2 МиБ)`.

**STEPS:**
- [x] **STEP-I07-12.1:** hardening-трио (12.1). **Выход:** тесты CT-I07-12.1 зелёные, мутации убиты. Устройство — NOT RUN (P14-часть на главном потоке — свидетель CI-компиляции, как экран в B5).

**ALLOWED FILES (Slice 12):** `StrategyChecks.kt`, `Lab.kt`, `LabService.kt`, `ConnectionJournal.kt`, `DiagnosticsActivity.kt`, `StrategyChecksTest.kt`, `ConnectionJournalTest.kt`, этот план, реестр (INV14), `test_plan_consistency.py` (диапазон срезов I07 расширен 1–11 → 1–12), ledger.

**Откат среза:** вернуть коммит. Форматы не меняются.

### SLICE-I07-13 — Попытки 1–3 на обоих уровнях (дефект B14/P9, второй срез релизного трека)

**INTENT:** владелец выбрал оба уровня (`b14_both`): (A) дозвон — число адресов соединения в релее (сейчас жёсткий потолок 2 в `Relay.pickAddresses`, значение 3 недостижимо); (B) пара «имя+стратегия» в лаборатории (сейчас жёстко 1 на первой цели, до 2 на остальных). Обе настройки 1–3, по умолчанию 2 (уровня дозвона — прежнее поведение 1:1; пары — прежнее поведение API-целей на все цели). Живут в `LabSettings` (R3a: экран диагностики; файл читают `:lab` и `:engine` при старте — prefs между процессами существующий дизайн сознательно не использует).

**Не входит:** порог перехода к следующему адресу P10/B15 (сетка проб — MVP+); число подтверждающих раундов; устройство — NOT RUN.

- CT-I07-13.1 [FUNCTIONAL] INV: INV9 — `pickAddresses` с лимитом 1 отдаёт только первый адрес; с лимитом 3 — первый, первый другого семейства, далее в порядке DNS; лимит 2 (по умолчанию) — прежние пины без изменений.
- CT-I07-13.2 [FUNCTIONAL] INV: INV11 — пара, отвечающая винящим исходом, спрашивается ровно N раз (настройка 1 и 3 — свидетели); не-винящий ответ повторов не вызывает.

**Устройство:** `Relay(dialAttempts)` + `pickAddresses(all, limit)`; `EngineRelay`/`LabEngine` получают число из `LabSettings` (ByedpiEngineService и LabService читают файл при старте); `CheckRun(pairAttempts)` — цикл повторов при винящем ответе в `select()`; `LabSettings.pairAttempts/dialAttempts` (valid 1..3, файл обратно совместим: старые файлы без ключей — defaults); поля в диагностике следом за лабораторными.

**STEPS:**
- [x] **STEP-I07-13.1:** уровень дозвона (13.1). **Выход:** `RelayTest` зелёный по 13.1, мутация убита. Устройство — NOT RUN.
- [x] **STEP-I07-13.2:** уровень пары (13.2). **Выход:** `CheckRunTest` зелёный по 13.2, мутация убита. Устройство — NOT RUN.

**ALLOWED FILES (Slice 13):** `Relay.kt`, `RelayTcpLink.kt`, `EngineRelay.kt`, `ByedpiEngineService.kt`, `LabEngine.kt`, `LabService.kt`, `Lab.kt`, `CheckRun.kt`, `LabSettings.kt`, `DiagnosticsActivity.kt`, `res/layout/activity_diagnostics.xml`, `RelayTest.kt`, `CheckRunTest.kt`, `LabSettingsTest.kt`, этот план, реестр (INV9.12, INV11.23), `test_plan_consistency.py` (диапазон срезов I07 расширен 1–12 → 1–13), ledger.

**Откат среза:** вернуть коммит. Форматы не меняются.

### SLICE-I07-14 — Фиксы adversarial review: черновик настроек не сбрасывается; вывода нет под недостоверными заголовками

**INTENT:** второй раунд ревью (скилл android-adversarial-review, review-only раунд 1 + второй проход по связанным модулям: LabEngine/LabService/EnginePorts/RelayTcpLink failover/ConnectionJournal queue/Diagnostics threading) — новых подтверждённых дефектов не нашлось; закрываем F1/F2 раунда 1. F1: `onResume` перезагружал поля настроек при ЛЮБОЙ несохранённой правке (условие инвертировано). F2: `conclusion()` печатал универсальную стратегию под заголовками NO_CONTROL/GOOGLE_SILENT/OTHER_VPN.

**Не входит:** вероятное отставание записи `LabEngine.through()` (H-запись в журнале ревью: нужна воспроизводимая задержка >RECORD_MS — доказательство отложено, фикс не делается без свидетеля); H1/H2 hardening; устройство — NOT RUN.

- CT-I07-14.1 [FUNCTIONAL] INV: INV13 — перезагрузка полей настроек из файла происходит только пока поля нетронуты с момента показа; любая правка владельца блокирует перезагрузку (черновик не теряется).
- CT-I07-14.2 [FUNCTIONAL] INV: INV13 — в состояниях NO_CONTROL/GOOGLE_SILENT/OTHER_VPN вывод не печатается даже при сохранённых WORKS; в DONE тот же набор даёт универсальную.

**Устройство:** решение — чистый `SettingsReload.needed(shown, current)` в `LabSettings.kt` (JVM-свидетель), снимок — список значений полей (без склейки); `LabReport.conclusion(services, network, state)` — гард трёх состояний, оба вызывающих места прокидывают состояние.

**STEPS:**
- [ ] **STEP-I07-14.1:** F1 + F2 (14.1, 14.2). **Выход:** тесты CT-I07-14.1/14.2 зелёные, мутации убиты. Устройство — NOT RUN.

**ALLOWED FILES (Slice 14):** `LabSettings.kt`, `DiagnosticsActivity.kt`, `LabReport.kt`, `LabSettingsTest.kt`, `LabReportTest.kt`, этот план, реестр (INV13.11/13.12), `test_plan_consistency.py` (диапазон срезов I07 расширен 1–13 → 1–14), журнал ревью (раунд 2 + статусы F1/F2), ledger.

**Откат среза:** вернуть коммит. Форматы не меняются.

### SLICE-I07-15 — TG-журнал на диске; диагностика и шеринг по контурам

**INTENT:** владелец (2026-12-25, чистая установка, только TG): кнопка «Поделиться журналом соединений» отвечает «Соединений с выбранными сервисами пока нет», хотя TG-контур работал. Аудит: TG-контур пишет только in-memory `TgStats` (сводка — в logcat при остановке); файловый журнал ему заменён не был при удалении `DpiTelemetryJournal` в I07-slice 1 — `ConnectionJournal` покрывает только новый релей DPI-контура. Экран и шеринг диагностики читают только DPI-журнал (+lab). Выбранный владельцем вариант: одна кнопка с диалогом выбора (DPI / TG / оба), файлы раздельные; на экране — сводки обоих контуров с заголовками.

**Не входит:** перенос TG на общий `Relay`/`ConnectionJournal` (большая перестройка контура); история успешности стратегий TG; устройство — NOT RUN до smoke владельца.

- CT-I07-15.1 [FUNCTIONAL] INV: INV15 — завершённая TG-сессия пишется одной JSON-строкой в файл TG-журнала (поля сессии и попыток, только enum-имена и числа), файл обрезан по размеру хвостом.
- CT-I07-15.2 [FUNCTIONAL] INV: INV15 — сводка TG-журнала за окно считает сессии, ошибочные закрытия, объёмы и оборванные попытки по стадиям; битые строки пропускаются, старые вне окна — не считаются.
- CT-I07-15.3 [FUNCTIONAL] INV: INV15 — план шеринга по выбору (DPI/TG/оба) содержит только непустые журналы под собственными именами файлов.

**Устройство:** `TgJournal` (синхронная запись под локом — сессии редки; prune хвостом при превышении), запись из `TgRelaySession.emit` рядом с `recordOutcome`; экран: два заголовка в одном теле; шеринг: диалог выбора + `createMultiShareIntent` для «оба».

**STEPS:**
- [ ] **STEP-I07-15.1:** журнал + сводка + план (15.1–15.3). **Выход:** тесты CT-I07-15.1–15.3 зелёные, мутации убиты. Устройство — NOT RUN.

**ALLOWED FILES (Slice 15):** `TgJournal.kt` (новый), `TgJournalTest.kt` (новый), `TgRelaySession.kt`, `TgRelayService.kt`, `DiagnosticsActivity.kt`, `res/values/strings.xml`, этот план, реестр (INV15), `test_plan_consistency.py` (диапазон I07 1–15 → 1–16), ledger.

**Откат среза:** вернуть коммит. Форматы не меняются.

### SLICE-I07-16 — Adversarial CZ: измеренное не теряется, активная строка не кандидат, домены после допуска

**INTENT:** Внешний adversarial review (база `344826d`, перепроверено по коду `cba58f9`, SLICE-I04-8 закрыт отдельно): CZ-15 контроль после сервиса выбрасывал уже измеренный сервис, а заголовок «результаты недостоверны» перекрывал сохранённое (полевой прогон в поезде); CZ-06 шторка предлагала саму активную строку, CZ-07 «Следующая» полным кругом возвращала активную; CZ-08 метки из будущего не истекали по TTL; CZ-01 необоснованный `unbindService` после неудачного bind к `:lab` ронял `:engine`; CZ-02 путь Activity для INV13.11 без чистого свидетеля; CZ-05 список доменов писался в файл до допуска владельца переключения; CZ-10 preset доменов брался от персистентной сессии и молча отменял отложенный выбор. Плюс hardening H-08: `checked` в предложении — про предлагаемую строку.

**Не входит:** CZ-11 (нужен шов `LabEngine(records)` и полевой свидетель чередования), CZ-12/CZ-13/CZ-14 и Q1/Q2 (политика и формы — решение владельца), H-05 (удаление мёртвого `Socks5ProxyServer` — отдельно). Устройство — NOT RUN до smoke владельца.

- CT-I07-16.1 [FUNCTIONAL] INV: INV11 — `CheckRun`: сервис, измеренный до упавшего последующего контроля, сохраняется в результаты; контроль останавливает прогон, но не выбрасывает измеренное.
- CT-I07-16.2 [FUNCTIONAL] INV: INV13 — `LabReport` и статус на экране: итог NO_CONTROL/GOOGLE_SILENT при сохранённых сервисах говорит, что измерено и что не проверено, а не объявляет всё недостоверным.
- CT-I07-16.3 [PRESERVATION] INV: INV11 — Подписка на `:lab` парная: неудачный bind не доходит до unbind; успешный завершается ровно одним unbind.
- CT-I07-16.4 [PRESERVATION] INV: INV13 — Черновик настроек диагностики: перезагрузка из файла только пока поля не тронуты с момента показа; путь Activity повторяет чистый `SettingsDraft`.
- CT-I07-16.5 [FUNCTIONAL] INV: INV13 — Предложение шторки никогда не предлагает включённую сейчас строку.
- CT-I07-16.6 [FUNCTIONAL] INV: INV13 — «Следующая» никогда не возвращает включённую сейчас строку, даже полным кругом по списку.
- CT-I07-16.7 [FUNCTIONAL] INV: INV13 — `Proposal.checked` говорит о предлагаемой строке в этой сети, а не о любом контроле сервиса.
- CT-I07-16.8 [FUNCTIONAL] INV: INV13 — Голоса и живые результаты с меткой из будущего не действуют до наступления их времени.
- CT-I07-16.9 [PRESERVATION] INV: INV9 — Список доменов пишется в файл и двигает базу автосейва только после допуска владельца переключения.
- CT-I07-16.10 [PRESERVATION] INV: INV9 — Preset для компоновки доменов берётся от живой строки — отложенной или запущенной, — с приоритетом над персистентной сессией.

**Устройство:** `CheckRun` пишет результаты сервиса до последующего контроля; `LabReport.outcome` и `LabStatus.ended` знают, было ли что-то измерено; `LabCheckBinding` — чистый гейт пары bind/unbind в `:engine`; `SettingsDraft` — чистый трекер черновика диагностики; `NextShortlist.replacement` принимает исключение активной строки, `PoolLadderPort` пропускает активную в цикле кандидатов; `DomainSaveAdmission` — гейт записи после допуска; `presetForSession` принимает живую строку первым приоритетом, владелец отдаёт её через `liveStrategyLine`.

**STEPS:**
- [x] **STEP-I07-16.1:** измеренное сохраняется и честно называется — `CheckRun`, `LabReport`, `LabStatus` (16.1–16.2). **Выход:** тесты CT-I07-16.1–16.2 зелёные, мутации убиты. Verified: ожидания старых тестов обновлены осознанно (измеренный сервис сохраняется и под GOOGLE_SILENT). Устройство — NOT RUN.
- [x] **STEP-I07-16.2:** парность подписки и черновик настроек — `LabCheckBinding`, `SettingsDraft` (16.3–16.4). **Выход:** тесты CT-I07-16.3–16.4 зелёные, мутации убиты. Verified: `SettingsDraft` заменил `settingsShown` в DiagnosticsActivity; путь Activity — чистый трекер + пин проводки.
- [x] **STEP-I07-16.3:** активная строка не кандидат, метки из будущего инертны (16.5–16.8). **Выход:** тесты CT-I07-16.5–16.8 зелёные, мутации убиты. Verified: промежуточное ожидание `resultsLiveInAFileForAWeekPerNetworkServiceAndLine` обновлено осознанно (метка now+5 инертна до своего времени).
- [x] **STEP-I07-16.4:** домены только после допуска и поверх живой строки (16.9–16.10). **Выход:** тесты CT-I07-16.9–16.10 зелёные, мутации убиты; порядок в Activity — python-пин `test_adversarial_cz_bind_pairing_domain_admission_and_future_stamps`.

**ALLOWED FILES (Slice 16):** `CheckRun.kt`, `CheckRunTest.kt`, `LabReport.kt`, `LabReportTest.kt`, `LabStatus.kt`, `LabStatusTest.kt`, `LabCheckBinding.kt` (новый), `LabCheckBindingTest.kt` (новый), `ByedpiEngineService.kt`, `LabSettings.kt`, `LabSettingsTest.kt`, `DiagnosticsActivity.kt`, `Proposal.kt`, `ProposalTest.kt`, `NextShortlist.kt`, `NextShortlistTest.kt`, `LiveTraffic.kt`, `PoolLadderPort.kt`, `PoolLadderPortTest.kt`, `DomainSetStore.kt`, `DomainSetStoreTest.kt`, `MainActivity.kt`, `StrategySnapshot.kt`, `StrategySnapshotTest.kt`, `EngineOrchestrator.kt`, этот план, реестр (INV11.3/11.24, INV13.4/13.13/13.14, INV9.13), `test_plan_consistency.py` (диапазон I07 1–16 → 1–17; пины CZ-01/CZ-05/CZ-08), ledger.

**Откат среза:** вернуть коммит. Форматы файлов не меняются; INV11.3 уточнён в сторону сохранения измеренного.

### SLICE-I07-17 — Adversarial CZ-11/CZ-16 и hardening H-06: поздняя запись, указатель пустого прогона, обрезка вне главного потока

**INTENT:** Второй разбор оставшихся находок внешних adversarial-реестров (перепроверено по `a733c45`): CZ-11 — запись релея, пришедшая позже своей попытки, могла кредитоваться следующей попытке с тем же хостом и стратегией (повторы пары, раунды), а несовпавшие записи молча терялись из журнала; CZ-16 — отчёт пустого запуска показывал таблицы прошлого запуска под шапкой текущего без указателя; H-06 — обрезка истории голосов (до 512 КБ чтения и переписи) выполнялась на главном потоке. H-04 (предположение о шапке в `dropOldest`) разобран и признан доказуемо безвредным: обрезка срабатывает только при размере > maxBytes при бюджете удержания maxBytes/2, поэтому первая строка не может входить в удерживаемый суффикс ни в корректной, ни в нынешней реализации — менять нечего.

**Не входит:** CZ-12 (политика молчания шторки), CZ-13 (формулировка «универсальная» при частичном покрытии), CZ-14 (форма перехода TG-UI при сохранении), Q1 (INV8 и debug-артефакты), Q2 (пароль релея — по существу уже есть: секрет MTProto обязателен, 32 hex) — все с вариантами и рекомендациями в ledger E532; H-01 (блокировка валидатора признана несущей: защищает stopService от убийства чужой валидации), H-02 (скан fd в нативе ограничен числом fd; сначала измерение). Устройство — NOT RUN.

- CT-I07-17.1 [FUNCTIONAL] INV: INV11 — `LabEngine`: запись предыдущей попытки пишется в журнал ровно один раз и никогда не кредитуется следующей попытке, даже при совпадении хоста и стратегии.
- CT-I07-17.2 [FUNCTIONAL] INV: INV13 — `LabReport`: если все показанные сервисы предшествуют текущему запуску, перед таблицами стоит строка-указатель, что текущий запуск ничего не измерил.
- CT-I07-17.3 [CONSTRAINT] INV: INV14 — Обрезка истории голосов выполняется на фоновом исполнителе; вызывающий поток только ставит её в очередь (повторные постановки harmless).

**Устройство:** `LabEngine.through` дренирует очередь записей до разговора (с записью в журнал) и принимает только записи не раньше начала попытки; очередь выносится параметром конструктора-швом для теста. `LabReport.of` сравнивает времена сервисов со стартом текущего запуска. `FeedbackHistoryLog` получает `pruneExecutor` с общим пулом по умолчанию.

**STEPS:**
- [x] **STEP-I07-17.1:** поздняя запись и указатель пустого прогона — `LabEngine`, `LabReport` (17.1–17.2). **Выход:** тесты CT-I07-17.1–17.2 зелёные, мутации убиты. Verified: CT-I07-17.1 красный (`the stale OK must not become this attempt's answer`) → зелёный; CT-I07-17.2 красный (нет указателя) → зелёный; обе мутации убиты. Устройство — NOT RUN.
- [x] **STEP-I07-17.2:** обрезка истории вне вызывающего потока — `FeedbackHistoryLog` (17.3). **Выход:** тест CT-I07-17.3 зелёный, мутация убита. Verified: CT-I07-17.3 красный (`prune must be queued, not run inline`) → зелёный. Устройство — NOT RUN.

**ALLOWED FILES (Slice 17):** `LabEngine.kt`, `LabEngineTest.kt`, `LabReport.kt`, `LabReportTest.kt`, `FeedbackHistoryLog.kt`, `FeedbackHistoryLogTest.kt`, этот план, реестр (INV11.25, INV13.15, INV14.4), `test_plan_consistency.py` (диапазон I07 1–17 → 1–18), ledger.

**Откат среза:** вернуть коммит. Форматы файлов не меняются.

### SLICE-I07-18 — CZ-13-A: «универсальная» только при полном свежем покрытии; Q1: debug-режим виден в шторке

**INTENT:** Решения владельца от 2026-12-26 по триажу E532. CZ-13 (вариант A): `LabReport.conclusion` называет стратегию универсальной, только если каждый показанный сервис сети измерен в последнем запуске этой сети; при частичном покрытии — «работает во всех проверенных сервисах». Q1 (делегирован владельцем): debug-файл режима медиахоста не критичен — релиз игнорирует его (`BuildConfig.DEBUG`), CI ставится свежим; механизм оставлен как принятое исключение INV8, но не-default режим теперь виден в строке шторки (python-пин). CZ-14-A (немедленный перезапуск TG при «Сохранить» — статус-кво), Q2 (MTProto-секрет — пароль; уточнён INV9.10) и CZ-12 (принято нынешнее молчание шторки: `stopRelay` гасит строку синхронно с закрытием сокета; вариант B при `stopSelf` бессмысленен, C — непропорционален миллисекундному окну) — без кода.

**Не входит:** устройство — NOT RUN.

- CT-I07-18.1 [FUNCTIONAL] INV: INV13 — `LabReport.conclusion`: слово «универсальная» печатается только когда каждый показанный сервис сети измерен не раньше старта последнего запуска сети; при частичном покрытии — «во всех проверенных сервисах».

**Устройство:** `conclusion` принимает `runStartedAt`; `LabReport.of` передаёт старт запуска сети, `DiagnosticsActivity` — `view.startedAt`. Строка TG «активен» в шторке добавляет уже вычисленный `modeSuffix`.

**STEPS:**
- [x] **STEP-I07-18.1:** покрытие и слово «универсальная» — `LabReport`, `DiagnosticsActivity` (18.1). **Выход:** тест CT-I07-18.1 зелёный, мутация убита. Verified: CT-I07-18.1 красный (слово «универсальная» при устаревшем сервисе) → зелёный, 21/0; мутация покрытия убита; Q1-пин зелёный, его мутация убита. Устройство — NOT RUN.

**ALLOWED FILES (Slice 18):** `LabReport.kt`, `LabReportTest.kt`, `DiagnosticsActivity.kt`, `TgRelayService.kt`, этот план, реестр (INV13.9, INV9.10, INV8), `test_plan_consistency.py` (диапазон I07 1–18 → 1–19, пин Q1), ledger.

**Откат среза:** вернуть коммит. Форматы файлов не меняются.

### SLICE-I07-19 — CZ-16: указатель прошлого запуска на экране; R-1: гейт 21→37 + пин полноты; H-05: удаление мёртвого Socks5

**INTENT:** Решения владельца от 2026-12-26 по аудиту E535. A2/CZ-16: указатель «ниже — предыдущие запуски» зеркалится на экран диагностики чистым предикатом `LabReport.previousRunNote` (один источник текста для отчёта и экрана). A3/R-1: `GATE_CLASSES` расширен минимумом (10 из 14 Tg* — локально исполняемых на compile-only OkHttp-стабе; 4 Tg-класса требуют настоящего OkHttp loopback-runtime и исключены явно с причиной; + свидетели закрытых CZ/H: 21→37 класс), остальные классы — явный `GATE_EXCLUDED` с причинами, пин полноты в python-гейте. A4/H-05: удалены `Socks5ProxyServer.kt` и его тест (ссылок из прода нет). A5/H-06-остаток принят без кода. A1/CZ-15-остаток (политика зонда) и TG-пункты — отдельными решениями, этим срезом не закрываются.

**Не входит:** CZ-15 (выбор политики зонда), TG-контур CZ-18/21/22/23 и R-2 (решения владельца по TG-A..E), устройство — NOT RUN.

- CT-I07-19.1 [FUNCTIONAL] INV: INV13 — `LabReport.previousRunNote`: указатель прошлого запуска строится одним чистым предикатом и показывается в отчёте и на экране при тех же условиях (все показанные сервисы раньше старта последнего запуска сети в «плохом» состоянии).

**Устройство:** условие и текст вынесены из `LabReport.of` в `previousRunNote(services, state, runStartedAt)`; `DiagnosticsActivity` вкладывает строку в композицию экрана рядом с conclusion. `scripts/_local_jvm_run.py`: +20 классов в гейт, `GATE_EXCLUDED` на остальные; `Socks5ProxyServer` и тест удалены.

**STEPS:**
- [ ] **STEP-I07-19.1:** указатель на экране, гейт R-1, удаление Socks5 (19.1). **Выход:** тест CT-I07-19.1 зелёный, мутация убита; расширенный гейт зелёный; пин полноты зелёный. Устройство — NOT RUN.

### SLICE-I07-20 — A1-1: контроль точным ответом, адаптивный набор точек, INCONCLUSIVE вместо OFFLINE/GOOGLE_SILENT

**ALLOWED FILES (Slice 20):** `ControlEndpoints.kt`, `ControlTargetStats.kt`, `CheckRun.kt`, `LabService.kt`, `LabReport.kt`, `LabStatus.kt`, `ControlEndpointsTest.kt`, `CheckRunTest.kt`, `LabReportTest.kt`, `LabEngineTest.kt`, `scripts/_local_jvm_run.py`, `.github/scripts/run_acceptance.ps1` и `scripts/validate_device_evidence.py` (дополнение device-скрипта до полного гейта по решению владельца, A3), реестр инвариантов (INV11.22/11.26), этот план, `test_plan_consistency.py` (диапазон срезов I07 расширен 1–19 → 1–20), ledger.

**INTENT:** Решение владельца 2026-12-26 по A1/CZ-15-остатоку (аудит E535 + исследование владельца по probe-таргетам): обязательный прямой `example.com` и «любой 2xx» в `LabService` пересматриваются, а не дополняются. Три контракта: CT-I07-20.1 — проба засчитывает только точный ответ (пустое тело для generate_204: 204 или 200; маркерный текст, обрезанный по краям, для msft/firefox; заголовок `<TITLE>Success</TITLE>` для apple) по всем четырём endpoint'ам сразу, вердикт не зависит от первого успеха; CT-I07-20.2 — OR-прерывание: INCONCLUSIVE останавливает прогон (новым состоянием INCONCLUSIVE) только при learned=false и sawAnswer=false, после измеренного сервиса прогон продолжается; CT-I07-20.3 — адаптивный набор (INV11.26): снятие после 2 засчитанных провалов, перепроверка каждые 5 проб, статистика по сети, пустой набор невозможен. `Probe` сжимается до ONLINE/INCONCLUSIVE; NO_CONTROL/GOOGLE_SILENT остаются в enum только для чтения старых статусов (новые не производятся нигде).

**Ревью принятой формулы (senior adversarial, 2026-12-26) — что было не так и как закрыто в срезе:**
- R1. INCONCLUSIVE нельзя было оставить только значением Probe: остановка прогона — это CheckState, нужны тексты в LabReport/LabStatus и место в distrust-списках (INV13.12/13.15). Закрыто новым состоянием с текстами «контрольные сайты не ответили так, чтобы доказать, что сеть жива».
- R2. Различие OFFLINE vs «все таргеты мертвы» необоснованно: исчерпание проб не отличает мёртвую сеть от сети, где отфильтрованы сами контрольные endpoint'ы или сломан TLS. Схлопнуто в INCONCLUSIVE (честность INV10); OFFLINE/GOOGLE_SILENT больше не производятся.
- R3. Точное тело читается по сети: slow-trickle убьёт чтение дольше CONTROL_MS. Закрыто ограниченным чтением (потолок байт + общий дедлайн пробы, проверка между чанками) и общим бюджетом пробы на все точки (10 c), а не 5 c × 4 последовательно до каждого сервиса.
- R4. generate_204 через прокси иногда превращается в 200 с пустым телом — пустота тела обязательна, код 200/204 оба допустимы; непустое тело при любом коде — не точный ответ.
- R5. Адаптивное снятие без условия «сеть при этом жива» снимает всё за мёртвую сеть; без перепроверки — навсегда; без fallback'а — пустой набор. Все три закрыты правилами INV11.26 (засчёт только рядом с точным ответом другой точки; перепроверка каждые 5 проб; пустой набор = полный набор; битая статистика = полный набор).
- R6. sawAnswer-защита OR-правила на практике почти недостижима как единственная нога (learned обычно уже true) — оставлена как дешёвая вторая нога, тест идёт по learned-ноге и стартовому прерыванию.
- R7. Контрольные endpoint'ы часто в allowlist у DPI: ONLINE доказывает лишь «сеть жива», не «сервисы доступны» — тексты состояний этого не обещают.
- R8. TLS-интерсепшн с чужим CA даст вечный INCONCLUSIVE — это честный исход, а не OFFLINE; обхода в этом срезе нет.

**Не входит:** SLICE-I07-21 (отдельно, позже) — production-health по реальным потокам вместо зондов через 127.0.0.1:1080. Direct-baseline сервисов в воронке (direct failed / treated OK на той же цели из исследования владельца) — не в этом срезе: воронка не имеет прямого канала, а добавление меняет семантику вердиктов и отчёта; нужно отдельное решение владельца по семантике. Устройство — NOT RUN.

- CT-I07-20.1 [FUNCTIONAL] INV: INV11 — `ControlEndpoints.exact`: точный ответ = статус+тело по таблице endpoint'ов; любой 2xx и непустое тело generate_204 точным не считаются.
- CT-I07-20.2 [FUNCTIONAL] INV: INV11 — `CheckRun.controlPoint(learned)`: INCONCLUSIVE прерывает только при learned=false и sawAnswer=false (состояние INCONCLUSIVE); после learned прогон продолжается.
- CT-I07-20.3 [FUNCTIONAL] INV: INV11 — `ControlEndpoints.record/active`: 2 засчитанных провала снимают точку для сети; перепроверка через 5 проб; мёртвая сеть провалов не засчитывает; пустой активный набор невозможен.

- [ ] **STEP-I07-20.1:** точные пробы + адаптив + OR-прерывание (20.1–20.3). **Выход:** тесты CT зелёные, мутации убиты; полный локальный гейт + python зелёные; LabReport/LabStatus тексты INCONCLUSIVE. Устройство — NOT RUN (калибровка endpoint'ов на устройстве владельца — позже, набор включает все четыре).

### SLICE-I07-21 — A1-2: прямая проба сервиса (direct-baseline), пропуск воронки при direct OK

**INTENT:** Решение владельца 2026-12-26: direct OK → воронка пропускается. Перед воронкой по первичному имени сервиса тем же ClientHello (`LabHello`), что и treated-попытка, но прямым сокетом мимо движка, проверяется достижимость без обхода (INV11.27). Ответ → сервис записывается с фактом directOk, вердиктов стратегий не получает, прогон считает измеренным (learned+sawAnswer); нет ответа (таймауты: connect/read = `answerMs`, один повтор только после таймаута) → воронка как раньше. Имени нет (FINDER-цель) — пробы нет. Факт хранится на записях сервиса (`StrategyCheck.directOk`, `CheckedService.directOk`, JSON `direct` с дефолтом false), в отчёте/на экране — аннотация «работает без обхода», в универсальную (INV13.9) такие сервисы не входят.

**ALLOWED FILES (Slice 21):** `LabEngine.kt`, `CheckRun.kt`, `Lab.kt`, `StrategyChecks.kt`, `LabReport.kt`, `DiagnosticsActivity.kt`, `res/values/strings.xml`, `CheckRunTest.kt`, `LabEngineTest.kt`, `LabReportTest.kt`, реестр инвариантов (INV11.27, INV13.9 доп.), этот план, `test_plan_consistency.py` (диапазон 1–21 → 1–22), ledger.

**Ревью дизайна (adversarial, senior Android, 2026-12-26) — ловушки и решения:**
- R1. Слияние записей: «UNCLEAR не стирает известное» (`writeResults`) пережило бы старые WORKS поверх прямого факта. Решение: directOk-запись замещает записи сервиса целиком — это новое знание, а не unclear-шум; заодно ставит `starts.useful`.
- R2. Финальное состояние: прогон, где всё открылось напрямую, иначе кончился бы NO_ANSWER («ничего не ответило») — ложь. Решение: directOk ставит learned+sawAnswer → DONE.
- R3. Универсальность: пустой works у прямого сервиса обнулял бы пересечение. Решение: такие сервисы исключены из расчёта (INV13.9 доп.), но входят в покрытие.
- R4. Опасное направление ошибки — ложный direct OK (пропуск воронки по ошибке). Поэтому критерий тот же, что у treated: ответ на тот же ClientHello по прямому сокету; ложный отказ безопасен (воронка идёт).
- R5. FINDER-цели без имени: прямой пробы нет, деградация в прежнее поведение — осознанно, порядок не меняется.
- R6. TTL-кэш контроля рассмотрен и НЕ делается: direct-пропуск уже режет число контролей; кэш привносит протухание в OR-семантику. Отдельно, если полевая боль покажет.
- R7. Прогресс-статус на прямой пробе не ставится (как у контрольных проб): одна строка состояния, ≤4×`answerMs` худший случай на сервис.

**Не входит:** SLICE-I07-21 (production-health, отдельно). Устройство — NOT RUN.

- CT-I07-21.1 [FUNCTIONAL] INV: INV11 — `CheckRun`: direct по первичному имени до воронки; OK → воронка пропущена, записи UNCLEAR с directOk, learned; имени нет → пробы нет.
- CT-I07-21.2 [FUNCTIONAL] INV: INV11 — `LabEngine.directAnswer`: тот же `LabHello` прямым сокетом; ответ/отказ/таймаут-различение, ровно один повтор после таймаута.
- CT-I07-21.3 [FUNCTIONAL] INV: INV13 — `StrategyChecks`/`LabReport`/экран: directOk замещает вердикты сервиса, аннотация «работает без обхода», универсальность не ломается и не заявляется прямым сервисом.

- [ ] **STEP-I07-21.1:** direct-baseline + пропуск воронки (22.1–22.3). **Выход:** тесты CT зелёные, мутации убиты; полный локальный гейт + python зелёные. Устройство — NOT RUN.

### SLICE-I07-22 — A1-2 проверка: production-health уже по потокам; readiness без синтетического greeting

**INTENT:** Аудит корректности постановки «production-health заменить пробами по реальным потокам»: сервисное здоровье прода УЖЕ судится только по реальным потокам (`ServiceHealth` из записей релея, CT-I07-3.6/INV10.6; потребители — публикация статуса движка и `LiveTraffic` для «Следующей»). Строить вторую систему здоровья поверх синтетики — дубль с расходящимися показаниями (YAGNI). Единственная синтетика в прод-пути — SOCKS-greeting в собственный relay в `awaitSocks5Readiness`: тавтология (readiness гейтится `isServing`, а обе нативные копии bound-verified внутри `EnginePorts.open` через `nativeCopyBound`, маршрут установлен; greeting отвечает собственная ручка релея) с риском ложно убить здоровый старт по таймауту. Срез: greeting удалён, readiness = `isServing` до того же дедлайна; INV11.28 фиксирует границу «синтетика — только лаборатория»; пин в python-гейте не даёт greeting вернуться.

**ALLOWED FILES (Slice 22):** `ByedpiEngineService.kt`, `EngineReadiness.kt`, `DpiNativeLifecycleAcceptanceTest.kt` (тексты сообщений ассертов), `EngineReadinessTest.kt`, `scripts/_local_jvm_run.py`, реестр инвариантов (INV11.28), этот план, `test_plan_consistency.py` (пин INV11.28, диапазон 1–21 → 1–22), ledger.

**Проверка корректности постановки (adversarial, 2026-12-26):** R1 «новая система здоровья по потокам» не нужна — `ServiceHealth` уже потоковая; второй контур только разойдётся. R2 greeting не был health по намерению (только STARTING→READY), но семантически пуст — удалён, а не переименован. R3 ложно-отрицательный greeting убивал здоровый старт (READY_TIMEOUT → STOPPING) — устранён с пробой. R4 валидатор импорта — честный парсерный («listener не запускался»), не health, не тронут. R5 лабораторные пробы (контроль/воронка/direct) — измерения по INV11.1, не production-health; граница закреплена INV11.28.

- CT-I07-22.1 [FUNCTIONAL] INV: INV11 — `awaitEngineServing`: готовность ровно когда копии служат за релеем (дедлайн/выход из STARTING/прерванный сон — не готовность); greeting в собственный листенер удалён.

- [x] **STEP-I07-22.1:** readiness по isServing без greeting + INV11.28 + пин (22.1). **Выход:** тест CT зелёный, мутации цикла и пина убиты; полный локальный гейт зелёный. Устройство — NOT RUN.


**ALLOWED FILES (Slice 19):** `LabReport.kt`, `LabReportTest.kt`, `DiagnosticsActivity.kt`, `scripts/_local_jvm_run.py`, `Socks5ProxyServer.kt` (удаление), `Socks5ProxyServerConnectionCapTest.kt` (удаление), этот план, реестр (INV13.15), `test_plan_consistency.py` (диапазон I07 1–19 → 1–20, пин гейта), ledger.

**Откат среза:** вернуть коммит. Форматы файлов не меняются.

### SLICE-I07-23 — Конфиг без якоря, порт как поколение, шторм как класс (решение владельца 2026-12-28)

**ALLOWED FILES (Slice 23):** `TgConfigStorage.kt` (перепись: одно приватное место + adopt-читалка legacy), `TgConfigStore.kt`, `TgJournal.kt`, `TgRelayService.kt`, `TgRelaySession.kt`, `TgStaleLinkHint.kt`, `TgRejectWindow.kt`, `ContourShade.kt` (опциональный connectAction в билдере общего уведомления — CT-I07-23.8), `VpnModeService.kt` (тот же connectAction в VPN-рендере шторки — adversarial PR-1 fix), новый `TgStormPolicy.kt`, новый `TgCollisionPolicy.kt` (pure-ядро детекта коллизии), `MainActivity.kt` (extra open-connect), `ByeZapretApplication.kt`, `DiagnosticsActivity.kt` (только вызовы holder при смене сигнатуры), `res/values/strings.xml`, тесты: `TgConfigLoadTest.kt` (перепись), `TgJournalTest.kt`, `TgObservabilityTest.kt`, `TgAdmissionTest.kt`, `TgDiagnosticsJournalTest.kt`, новый `TgStormPolicyTest.kt`, новый `TgCollisionPolicyTest.kt`, новый `TgRelaySessionStormTest.kt`, реестр инвариантов (INV16 v2, INV18, INV19, INV15 п.4 — записаны отдельным изменением до кода), этот план, `test_plan_consistency.py` (диапазон I07 1–22 → 1–23), `scripts/_local_jvm_run.py` (регистрация новых тест-классов), `.github/android-acceptance-manifest.json` (instrumented-селекторы 23.8-A/23.10-A), `AndroidManifest.xml` (только проверка backup-правил INV16), ledger. Журнальная config-строка получает поле `state`; `store` становится константой `"private"` (совместимость читалок журнала).

**INTENT:** Решения владельца 2026-12-28 после трёх дней шторма BAD_INIT (журналы (20)/(22)–(25); диагноз и механика — `notes/garbage-connections-diagnosis-2026-12-28.md`, разбор коммитов rc2..rc18 — `notes/rc2-rc18-review-2026-12-28.md`): (1) сохранность конфига при удалении **отменена** — якорь rc15/rc18 не стал надёжным обещанием; при обновлении с тем же ключом подписи (GitHub in-app updater, далее Play) конфиг обязан сохраняться без действий пользователя. Весь механизм мест/миграций/бэкапа сносится и пишется заново под INV16 v2 (одно приватное место, fail-closed чтение, adopt-переход с rc18 одним релизом). (2) Порт принадлежит поколению секрета (INV18): свежий секрет ⇒ свежий случайный порт вне исторической зоны 1443–1483; коллизия живого порта со старой записью обнаруживается по шторму с гейтом «ноль принятых parse» и лечится сдвигом порта без смены секрета + уведомлением с кнопкой в экран подключения. (3) Шторм как класс (INV19): цена отказа не зависит от рейта стучащегося — политика по классам исходов, tarpit вне пула сессий, дешёвые журнал/логи; плюс откат мёртвого прибора владельца сокета (R1) и вариант подсказки для пары «рабочая запись + стучит старая» (CHK-5). Диагноз стучания (встроенный checker Telegram по старой сохранённой записи; High по журналу (25), оговорки W1–W3 там же) — вход среза и не переоткрывается.

**Shape (B-фаза, владение состоянием):** счётчики детекта коллизии живёт `TgRelayService` рядом с `rejectWindow` (accepted parse = summary с `rejectReason==null && dcIdx!=null`; питание — тот же путь исходов, что запись в журнал, до tarpit-задержки); ротацию исполняет отдельный одноthreadный executor сервиса (не пул сессий, не accept-поток): кандидатный `ServerSocket` биндится и держится открытым, передаётся новому запуску через шов предбинда в стартовом пути (INV17 generation fencing не меняется: ротация = stop+start существующей машиной, stale-токены отбрасываются как обычно); предбинженный сокет закрывается только если персист не подтвердился. `state` загрузки пробрасывается полем `lastLoadState` в `TgConfigStore` (пишется в `load()`), `recordConfig` читает его. Held-сокеты: реестр и планировщик — поля сервиса; сессия получает per-session hold-колбэк (паттерн `gateReleased`), `finally` закрывает только непереданное. STEP-23.4 начинается с JVM closure-spike для `TgRelaySessionStormTest`: не соберётся на локальном JVM — первичный JVM-селектор целится в координатор held-сокетов, проводка `handle()` покрывается instrumented 23.10-A.

**Финальное adversarial review (2026-12-28; `reviews/final-synthesis-adversarial-2026-12-28.md`, F1–F10) — ловушки, закрытые в спецификации:** adopt-порядок при битом приватном файле (битый приватный + валидный legacy ⇒ adopt, IO-error приватного ⇒ fail-closed без adopt и минта); ротация порта make-before-break (бинд кандидата и персист с read-back до закрытия старого листенера; провал шага отменяет ротацию); детект считается по исходам до tarpit-задержки и отключается любым accepted parse — без гейта ротация ломает рабочую запись из журнала (25); окно ≥60 с сбросом счётчиков при ротации + потолок 10 ротаций за запуск против петель от локального сканера; случайный порт на минте не гарантирует отсутствие коллизии (остаток ~1/40000) — её добивает детект, а не обещание диапазона; кнопка уведомления — action на существующем FGS-уведомлении, прямой `PendingIntent` (immutable) в MainActivity, текст из `strings.xml`. Отклонено ревью и не делается: алиасы старых секретов (stale не обслуживается по требованию владельца), секрет из ANDROID_ID, холодный «n+1» (n без конфига неизвестен), перевыпуск секрета при сдвиге порта, удаление legacy-читалки в релизе перехода.

**Ревью плана и DoD (2026-12-28, adversarial-проход по исполнимости):** лестница устройства — гибрид [решение владельца]: tracer-bullet после STEP-23.3 (adopt на живом обновлении rc18→новый) и финальная приёмка в STEP-23.5; шаги 23.1/23.2/23.4 закрываются JVM/instrumented без телефона. DoD среза: все CT 23.1–23.15 зелёны на своём слое, заявленные мутации убиты, device-гибрид пройден, релиз сноса — versionCode выше rc18 при той же подписи (INV8), запись в ledger. Тексты шторки и подсказки утверждены владельцем 2026-12-28 (CT-23.8/CT-23.13); кнопка уведомления — проекция той же кнопки, что в MainActivity (один `R.string`, тот же обработчик `connectTelegram()`), ручной кнопки сдвига порта нет — вместо неё подсказка с конкретным путём в настройках Telegram.

**Не входит:** ранние пробы по CF/H2-веткам (R3 v1 в CT-23.15 — только cooldown-маршруты WS/TCP); реализация in-app updater и публикация в Play (INV16 п.5 под них написан; сами срезы — отдельно); accept-thread backoff (второй срез только если INV19 окажется мало); смена пула/гейта (CZ-24/CZ-34 — keep-list разбора rc2..rc18). Устройство — NOT RUN до STEP-I07-23.5.

- CT-I07-23.1 [FUNCTIONAL] INV: INV16 — одно приватное место (`noBackupFilesDir`): валидный load не пишет ничего; секрет и порт при обновлении неизменны; `peek()` не минтит.
- CT-I07-23.2 [FUNCTIONAL] INV: INV16 — I/O-ошибка чтения приватного файла: `UNREADABLE`, минта и записи нет, запуск не авторизуется.
- CT-I07-23.3 [FUNCTIONAL] INV: INV16 — adopt-переход с rc18: приватный пуст/бит + legacy (якорь, затем local) валиден ⇒ точное значение в приватном файле; валидный приватный legacy не читает и не перезаписывает.
- CT-I07-23.4 [FUNCTIONAL] INV: INV16 — неподтверждённая запись: `persisted=false`, rev без read-back не двигается, `canHandoff` закрыт.
- CT-I07-23.5 [FUNCTIONAL] INV: INV18 — холодный минт: порт случайный 20000–59999, никогда 1443–1483; занятый кандидат перевыбирается при бинде.
- CT-I07-23.6 [FUNCTIONAL] INV: INV18 — детект коллизии: `accepted==0` со сбросом счётчиков + obf2-BAD_INIT ≥500 за ≥60 с + ротаций <10 ⇒ ротация разрешена; любой accepted parse запрещает её до следующего сброса.
- CT-I07-23.7 [FUNCTIONAL] INV: INV18 — ротация make-before-break: бинд кандидата (n+1, занят → следующий), персист с read-back, затем закрытие старого листенера; секрет не меняется; провал любого шага отменяет ротацию.
- CT-I07-23.8 [FUNCTIONAL] INV: INV18 — уведомление о ротации: текст шторки элементарный («Для корректной работы Telegram переподключите наш прокси. Старую запись можно будет удалить позже в настройках Telegram», `strings.xml`); кнопка — тот же `R.string`, что у `connect_telegram_button` в MainActivity (проекция той же кнопки; immutable PendingIntent с extra open-connect открывает тот же `connectTelegram()`); гаснет по первому accepted parse после ротации.
- CT-I07-23.9 [FUNCTIONAL] INV: INV19 — `TgStormPolicy`: streak'и по классам (parse-reject / no-attempts), лестница 50 мс×2^n кап 1000 мс, сбросы по INV19 п.1, задерживаются только перечисленные исходы; мутация delay→0 убивается.
- CT-I07-23.10 [FUNCTIONAL] INV: INV19 — tarpit-проводка: permit гейта отпускается в точке вердикта до задержки; held-сокет вне пула у планировщика и остаётся в `activeClientSockets`/`runClients` до закрытия; teardown видит held (instrumented на живом сокете).
- CT-I07-23.11 [FUNCTIONAL] INV: INV15 — журнал под штормом: bucket flush только по границе секунды/`flush()`; JSON только для сохраняемых строк; `mkdirs()` один раз; прежний тест-пин flush-на-non-reject переписан.
- CT-I07-23.12 [CONSTRAINT] INV: INV19 — границы логов: reject-`Log.w` троттлится, gate-full/admission — счётчик+троттл, `route_dec` коалесцируется в `onRouteDecision` (окно 10 с, счётчик подавленных).
- CT-I07-23.13 [FUNCTIONAL] INV: INV15 — подсказка при live>0 и доминанте BAD_INIT: вариант с конкретным путём («Для корректной работы удалите старые записи прокси в Telegram: Настройки → Данные и память → Настройки прокси», текст `strings.xml`; ручной кнопки сдвига порта нет — решение владельца); пороги 50 и ⅔ прежние, при live==0 — прежний текст.
- CT-I07-23.14 [PRESERVATION] INV: INV10 — прибор владельца сокета удалён: `reject_owner` не эмитится нигде; счётчики `TgRejectWindow` (rate/причины для шторки) сохранены.
- CT-I07-23.15 [FUNCTIONAL] INV: INV9 — ранняя проба R3 (gated STEP-23.6): для DC запаркованы все cooldown-маршруты (WS/TCP) ⇒ ровно одна ранняя проба по lease 30 с на ключ с самым ранним `coolingUntilMs`; провал пробы lease не сбрасывает; CF/H2 ранние пробы не делаются [допущение каденса — lease].

- [ ] **STEP-I07-23.1:** откат прибора владельца (23.14). **Выход:** компиляция и затронутые тесты зелёные; grep `reject_owner`/`TgPeerOwner` в main пуст; журнал устройства без owner-строк при следующем шторме. Устройство — NOT RUN.
- [ ] **STEP-I07-23.2:** журнал и логи под штормом (23.11, 23.12). **Выход:** переписанный witness TgJournalTest (чередование reject/B не двигает границу); мутации «flush на non-reject», «lineOf для dropped», «route_dec без коалесценции» убиты; полный локальный гейт зелёный.
- [ ] **STEP-I07-23.3:** снос конфиг-механизма + adopt + минт-порт (23.1–23.5). **Выход:** переписанный TgConfigLoadTest зелёный; мутации «минт при UNREADABLE», «adopt поверх валидного приватного», «порт минта в 1443–1483» убиты; legacy-читалка помечена на удаление следующим релизом. **Device-гибрид:** обновление rc18→сборка шага той же подписью — Telegram работает без действий, config `LOADED` с прежним портом; переустановка — новый порт вне 1443–1483.
- [ ] **STEP-I07-23.4:** шторм-иммунитет (23.9, 23.10). **Выход:** JVM-пины политики (включая параллельный вызов) и instrumented сокетный тест проводки зелёные; мутации delay→0, «releaseGate после задержки», «снятие held с множеств при передаче» убиты.
- [x] **STEP-I07-23.5:** детект коллизии, ротация, уведомление, подсказка (23.6–23.8, 23.13). **Выход:** pure-тесты детекта (гейт accepted, пороги, потолок, сброс счётчиков) и instrumented кнопка зелёные; приёмка на устройстве: обновление rc18→новый той же подписью (Telegram работает без действий, config `LOADED` с прежним портом); переустановка (новый порт, старая запись молчит); drill коллизии (чужая запись на текущий порт → сдвиг порта за ~минуту, уведомление, кнопка открывает подключение); пара «рабочая + старая» (ротации нет, отказы/мин схлопнуты tarpit'ом, в журнале rollup'ы). Устройство — NOT RUN до этого шага.
- [x] **STEP-I07-23.6 (gated; выполняется после STEP-23.3):** ранняя проба R3 (23.15). **Выход:** тесты `TgRouteCooldownTest` + тест цепи (все cooldown-маршруты запаркованы ⇒ ровно одна dial-попытка, `Failed(attempts=[probe])`) зелёные; мутация lease убита; каденс lease-30с — [допущение], калибровка по журналу шторма B.
- [x] **STEP-I07-23.7 (adversarial fix pass, E547–E553):** фиксы находок adversarial review среза 23
  (`reviews/slice23-adversarial-review-2026-12-28.md`): A — claim-only-if-mine у ранней пробы +
  медиа-DC (F1/F2); B — fencing ротации: отказ swap'а виден политике, токен пере-проверяется
  в persist и перед пост-мутациями (F3/F4); C — перевыбор порта свежего минта при bind-failure
  (F5/INV18.1); E — connect-action уведомления во всех рендерах шторки при pending (PR-1);
  D — честные instrumented-свидетели TEST-I07-23.8-A/23.10-A (F6). PR-2 — hardening (гард 65535
  в запас). Выход: JVM-тесты + мутанты по срезам; instrumented/device — за владельцем (NOT RUN).


## 5. Мутации

Мутация меняет рабочий код, тест обязан упасть. Прогон — `scripts/mutate.py`.

- CT-I07-1.1 | TEST-I07-1.1 | SITE: релей → `HevVpnConfig` | KILL: ClientHello уходит по частям, HEV подключён к движку напрямую.
- CT-I07-1.2 | TEST-I07-1.2 | SITE: релей → журнал | KILL: запись о невыбранном сайте, сбой DNS засчитан стратегии.
- CT-I07-1.3 | TEST-I07-1.3 | SITE: разбор заголовков TLS-записей | KILL: молчащее соединение названо обрывом.
- CT-I07-1.4 | TEST-I07-1.4 | SITE: JNI-обёртка `:engine` → журнал | KILL: вывод сделан, хотя сокеты говорят разное.
- CT-I07-1.5 | TEST-I07-1.5 | SITE: очередь журнала | KILL: переполнение блокирует соединение или теряет строки без счётчика.
- CT-I07-1.6 | TEST-I07-1.6 | SITE: `MainActivity.startProxy` | KILL: окно при выбранном сервисе, нет окна при пустом выборе.
- CT-I07-1.7 | TEST-I07-1.7 | SITE: журнал → «Диагностика» | KILL: успешная вторая попытка показана как сбой, стратегии засчитано отменённое соединение или сбой сети.
- CT-I07-2.1 | TEST-I07-2.1 | SITE: `EnginePorts.open` | KILL: сбой одной копии останавливает остальные, та же строка запущена дважды, текущая копия завершилась, а движок считается живым.
- CT-I07-2.2 | TEST-I07-2.2 | SITE: `Relay.switchTo` | KILL: закрыто соединение с ответом, оставлено соединение без ответа, в записи чужая стратегия.
- CT-I07-2.3 | TEST-I07-2.3 | SITE: UDP в релее | KILL: закрыт QUIC невыбранного сервиса.
- CT-I07-2.4 | TEST-I07-2.4 | SITE: `EngineRoute.portFor` и `forwardHello` | KILL: невыбранный сайт идёт через стратегию, адрес с выбранным SNI остаётся без обхода.
- CT-I07-2.5 | TEST-I07-2.5 | SITE: `EngineOrchestrator` → `EngineClientPort.switchTo` | KILL: переключение вызывает остановку, отказ копии снимает подтверждение прежней стратегии, молчание движка оставляет переключение незавершённым.
- CT-I07-2.6 | TEST-I07-2.6 | SITE: `StrategyPool` → `NextShortlist.pick` | KILL: в пятёрке пять строк одного метода, сохранённый список показан вперемешку, заголо�оловок повторяется.
- CT-I07-2.7 | TEST-I07-2.7 | SITE: буфер обмена → `SettingsMergeUi.addFromClipboard` | KILL: плохая строка отменяет весь список, повтор добавлен второй раз, стандартная строка получила новый id.
- CT-I07-3.1 | TEST-I07-3.1 | SITE: журнал релея → расписание | KILL: прогон без трафика, пауза сброшена перезапуском VPN.
- CT-I07-3.2 | TEST-I07-3.2 | SITE: `CheckRun.run` → результаты | KILL: минус стратегии при упавшем контроле, один успех засчитан как «работает», минус, когда не прошёл никто.
- CT-I07-3.3 | TEST-I07-3.3 | SITE: `NextShortlist.pick` | KILL: проверка важнее голоса, взят лучший сервис вместо худшего, итог другой сети.
- CT-I07-3.4 | TEST-I07-3.4 | SITE: предложение → шторка | KILL: стратегия меняется без нажатия, предложена стратегия, которая ломает другой выбранный сервис, «Следующая» идёт мимо предложенной.
- CT-I07-3.5 | TEST-I07-3.5 | SITE: `AttemptGate` (через `CheckRun.send`) | KILL: одиннадцатая попытка внутри окна `LabSettings`, прогон дольше 20 минут.
- CT-I07-3.6 | TEST-I07-3.6 | SITE: `RelayTcpLink.attempted` → `ServiceHealth` | KILL: открытое исправное соединение не засчитано, неудачи прошлой стратегии остались в счёте.
- CT-I07-3.7 | TEST-I07-3.7 | SITE: `LabEngine.through` | KILL: попытка идёт через копию без обхода, запись попала в журнал как живая.
- CT-I07-3.8 | TEST-I07-3.8 | SITE: `CheckTargets.of` | KILL: имена другой сети, `redirector` вместо сервера видео, нет `youtubei`.
- CT-I07-3.9 | TEST-I07-3.9 | SITE: `StrategyChecks.write` | KILL: «неясно» стёрло прежний итог, итог одной сети заменил другую.
- CT-I07-4.1 | TEST-I07-4.1 | SITE: `presetForSession` | KILL: без сессии preset снова null (старое поведение D1); fallback выигрывает у живой сессии (регрессия CT-I05-6.2).
- CT-I07-5.1 | TEST-I07-5.1 | SITE: `check()` (фильтр воронки) | KILL: мёртвая цель снова обнуляет `candidates` — живая цель не спрашивается, все вердикты UNCLEAR (старое поведение B2).
- CT-I07-5.2 | TEST-I07-5.2 | SITE: `run()` (выбор NO_ADDRESS) | KILL: NO_ADDRESS никогда не выносится, всегда NO_ANSWER — мёртвые адреса неотличимы от молчащих.
- CT-I07-5.3 | TEST-I07-5.3 | SITE: `LabReport.conclusion` (фильтр сети) | KILL: универсальная собирается по всем сетям — WORKS чужой сети создаёт ложную универсальную.
- CT-I07-6.1 | TEST-I07-6.1 | SITE: `RelayTcpLink.engineAnswered` | KILL: код снова выбрасывается — попытка пишется голым `no-tcp` без `engine_code`.
- CT-I07-6.2 | TEST-I07-6.2 | SITE: `CheckRun.select` (снятие имени) | KILL: `engine-refused` выпадает из множества снятия имени — паритет B3 нарушен (будущий B4 здесь — мутация).
- CT-I07-6.3 | TEST-I07-6.3 | SITE: `LabReport.seen` (ключ группировки) | KILL: `engine-refused` сливается с `no-tcp` в отчёте — код движка не виден.
- CT-I07-7.1 | TEST-I07-7.1 | SITE: `CheckRun.select` (снятие по ENGINE_REFUSED) | KILL: отказ снова снимает имя для всех — s2 имя X не спрашивает, пара P6 мертва.
- CT-I07-7.2 | TEST-I07-7.2 | SITE: `CheckRun.select` (курсор) | KILL: `NO_TCP` снова снимает имя для всех — мёртвое имя спрашивается один раз вместо каждого кандидата.
- CT-I07-8.1 | TEST-I07-8.1 | SITE: `LabReport.of` (фильтр сети) | KILL: фильтр снят — чужие сети снова под шапкой одной, указателя нет.
- CT-I07-9.1 | TEST-I07-9.1 | SITE: `LabReport.observations` | KILL: минутное наблюдение возвращено — легальная плотность снова названа обвинением.
- CT-I07-10.1 | TEST-I07-10.1 | SITE: `check()` (повторный found / условие refresh) | KILL: повтор отключён — цель остаётся мёртвой до конца прогона, свежие адреса не появляются; проверка вида googlevideo снята — не-video цель «обновляется» чужими именами.
- CT-I07-11.1 | TEST-I07-11.1 | SITE: `CheckRun.controlPoint` (INCONCLUSIVE без learned) | KILL: непроведённый контроль в начале снова пропускается — прогон идёт вслепую до конца.
- CT-I07-12.1 | TEST-I07-12.1 | SITE: `StrategyChecks.write(status)` / `ConnectionJournal.writeBatch` / `ConnectionJournal.readTail` | KILL: троттлинг снят (интервал 0) — статус переписывается на каждый шаг; prune на закрывающей порции возвращён — завершение снова платит за домработу; хвост заменён полным чтением — память отчёта снова размером с журнал.
- CT-I07-13.1 | TEST-I07-13.1 | SITE: `Relay.pickAddresses` (лимит) | KILL: лимит игнорируется (всегда 2) — настройка дозвона не работает.
- CT-I07-13.2 | TEST-I07-13.2 | SITE: `CheckRun.select` (цикл повторов пары) | KILL: повторы отключены — настройка пары не работает, всегда один запрос.
- CT-I07-14.1 | TEST-I07-14.1 | SITE: `SettingsReload.needed` | KILL: перезагрузка при любой правке (всегда true) — черновик настроек сбрасывается при возврате на экран.
- CT-I07-14.2 | TEST-I07-14.2 | SITE: `LabReport.conclusion` (гард состояний) | KILL: гард снят — универсальная стратегия печатается под заголовком «результаты недостоверны».
- CT-I07-15.1 | TEST-I07-15.1 | SITE: `TgJournal.record` (строка сессии) | KILL: сырой текст ошибки/домен попадает в строку либо попытки не пишутся — журнал теряет форму или течёт секреты.
- CT-I07-15.2 | TEST-I07-15.2 | SITE: `TgJournalSummary.of` (подсчёт ошибочных закрытий) | KILL: ошибочные сессии не считаются — экран диагностики врёт про TG-контур.
- CT-I07-15.3 | TEST-I07-15.3 | SITE: `JournalSharePlan.plan` (фильтр непустых) | KILL: пустой журнал уходит в шеринг или оба файла склеиваются — выбор владельца игнорируется.
- CT-I07-16.1 | TEST-I07-16.1 | SITE: `CheckRun.run` (порядок onResults/controlPoint) | KILL: контроль снова раньше записи — измеренный сервис выбрасывается прогоном.
- CT-I07-16.2 | TEST-I07-16.2 | SITE: `LabReport.outcome` (ветка measured) | KILL: заголовок снова объявляет всё недостоверным при сохранённых сервисах.
- CT-I07-16.3 | TEST-I07-16.3 | SITE: `LabCheckBinding.end` | KILL: unbind после неудачного bind — `:engine` падает на старте проверки.
- CT-I07-16.4 | TEST-I07-16.4 | SITE: `SettingsDraft.untouched` | KILL: перезагрузка при любой правке — черновик сбрасывается при возврате на экран.
- CT-I07-16.5 | TEST-I07-16.5 | SITE: `NextShortlist.replacement` (excludeHash) | KILL: шторка предлагает саму активную строку.
- CT-I07-16.6 | TEST-I07-16.6 | SITE: `PoolLadderPort.nextTarget` (скип активной) | KILL: «Следующая» полным кругом возвращает активную строку.
- CT-I07-16.7 | TEST-I07-16.7 | SITE: `Proposal.of` (checked) | KILL: «проверено» снова про любой контроль сервиса, а не про предлагаемую строку.
- CT-I07-16.8 | TEST-I07-16.8 | SITE: `NextShortlist.Ranks.balance` (фильтр времени) | KILL: голос из будущего снова действует сразу и живёт дольше TTL.
- CT-I07-16.9 | TEST-I07-16.9 | SITE: `DomainSaveAdmission.persist` | KILL: файл списка пишется до допуска — при занятости сохранённое ≠ действующее.
- CT-I07-16.10 | TEST-I07-16.10 | SITE: `presetForSession` (приоритет liveLine) | KILL: живая строка снова проигрывает персистентной сессии — правка доменов отменяет отложенный выбор.
- CT-I07-17.1 | TEST-I07-17.1 | SITE: `LabEngine.through` (дренаж + фильтр времени записи) | KILL: поздняя запись снова кредитуется следующей попытке с тем же хостом и стратегией.
- CT-I07-17.2 | TEST-I07-17.2 | SITE: `LabReport.of` (условие указателя previousNote) | KILL: таблицы прошлого запуска снова под шапкой текущего без указателя.
- CT-I07-17.3 | TEST-I07-17.3 | SITE: `FeedbackHistoryLog.append` (постановка обрезки в исполнитель) | KILL: обрезка снова на потоке вызывающего — лаг на нажатии голоса.
- CT-I07-18.1 | TEST-I07-18.1 | SITE: `LabReport.conclusion` (условие свежего покрытия) | KILL: слово «универсальная» снова при сервисе, измеренном только прошлым запуском.
- CT-I07-19.1 | TEST-I07-19.1 | SITE: `LabReport.previousRunNote` (условие «все сервисы раньше запуска») | KILL: экран снова показывает таблицы прошлого запуска без указателя.
- CT-I07-20.1 | TEST-I07-20.1 | SITE: `ControlEndpoints.exact` (проверка точного ответа) | KILL: любой 2xx снова считается доказательством живой сети — портал проходит за ONLINE.
- CT-I07-20.2 | TEST-I07-20.2 | SITE: `CheckRun.controlPoint` (OR-условие прерывания) | KILL: INCONCLUSIVE снова прерывает прогон после уже измеренного сервиса, выбрасывая его продолжение.
- CT-I07-20.3 | TEST-I07-20.3 | SITE: `ControlEndpoints.record` (подсчёт провалов) | KILL: мёртвая сеть снова снимает все точки подряд, либо снятая точка не возвращается в пробы.
- CT-I07-21.1 | TEST-I07-21.1 | SITE: `CheckRun` (пропуск воронки при directOk) | KILL: воронка снова идёт по сервису, уже открывшемуся напрямую.
- CT-I07-21.2 | TEST-I07-21.2 | SITE: `LabEngine.directAnswer` (повтор после таймаута) | KILL: один таймаут снова решает — вторая попытка не делается.
- CT-I07-21.3 | TEST-I07-21.3 | SITE: `StrategyChecks.writeResults` (замещение при directOk) | KILL: старые вердикты сервиса снова переживают прямой факт.
- CT-I07-22.1 | TEST-I07-22.1 | SITE: `awaitEngineServing` (условие готовности) | KILL: готовность снова наступает без serving — движок объявляется готовым до запуска копий.
- CT-I07-23.1 | TEST-I07-23.1 | SITE: `TgConfigStore.load` (валидный путь без записи) | KILL: валидный конфиг снова переписывается или ротируется при каждой загрузке — обновление меняет секрет.
- CT-I07-23.2 | TEST-I07-23.2 | SITE: `TgConfigStore.load` (ветка `UNREADABLE`) | KILL: I/O-ошибка чтения снова минтит секрет поверх существующего файла.
- CT-I07-23.3 | TEST-I07-23.3 | SITE: adopt-порядок (валидный приватный ⇒ legacy не читается) | KILL: legacy снова побеждает валидный приватный файл при обновлении с rc18.
- CT-I07-23.4 | TEST-I07-23.4 | SITE: `save` read-back | KILL: неподтверждённая запись снова называется сохранённой, rev двигается без байтов на диске.
- CT-I07-23.5 | TEST-I07-23.5 | SITE: выбор порта минта | KILL: свежий секрет снова получает порт из исторической зоны 1443–1483 — старая запись оживает.
- CT-I07-23.6 | TEST-I07-23.6 | SITE: гейт детекта (`accepted==0`) | KILL: ротация снова срабатывает при живом рабочем входе — кейс журнала (25) ломается.
- CT-I07-23.7 | TEST-I07-23.7 | SITE: порядок ротации (бинд+персист до закрытия старого) | KILL: при сбое бинда или записи релей остаётся без листенера с уже сдвинутым конфигом.
- CT-I07-23.8 | TEST-I07-23.8 | SITE: условие гашения уведомления (первый accepted parse) | KILL: кнопка «переподключиться» снова висит после восстановления потока.
- CT-I07-23.9 | TEST-I07-23.9 | SITE: `TgStormPolicy` (лестница и сбросы по классам) | KILL: задержка снова ноль при любом streak — tarpit мёртв, шторм возвращается.
- CT-I07-23.10 | TEST-I07-23.10 | SITE: `finally` сессии (закрытие только непереданного) | KILL: переданный планировщику сокет снова закрывается сессией при возврате — задержка не работает.
- CT-I07-23.11 | TEST-I07-23.11 | SITE: `TgJournal.record` (flush только по границе секунды) | KILL: flush по non-reject снова искажает хронологию журнала под штормом B.
- CT-I07-23.12 | TEST-I07-23.12 | SITE: коалесценция в `onRouteDecision` | KILL: `route_dec` снова пишется построчно в logcat и журнал при шторме B.
- CT-I07-23.13 | TEST-I07-23.13 | SITE: `TgStaleLinkHint.choose` (гейт live>0) | KILL: подсказка снова молчит при паре «рабочая + старая» — вторая запись не находится.
- CT-I07-23.14 | TEST-I07-23.14 | SITE: вызов сэмпла владельца на accept | KILL: reject снова платит binder-вызовом и эмиссией мёртвой owner-строки.
- CT-I07-23.15 | TEST-I07-23.15 | SITE: `claimEarlyProbe` lease | KILL: каждый клиент снова получает раннюю пробу — флот проб вместо одной.

## 6. Готово, когда

- [ ] срезы 1–3 закрыты, у каждого CT зелёный тест и убитая мутация;
- [ ] журнал и проверка отработали 7 дней на телефоне на Wi-Fi и LTE;
- [ ] владелец получил сравнение предложений с голосами.

## 7. Приложение: walking skeleton B, бэклог и горизонт (2026-12-25)

> Добавлено по аудиту заметки от 2026-12-25 (блок 17 там же). Срезы 1–3 выше не переписываются:
> это проектные решения на момент их закрытия. Здесь — что сделано поверх них решением владельца
> «вариант B, walking skeleton сейчас, B-full позже» (блок 15 заметки) и что отложено.
> Коммит скелета: `98c8cfa4`. Источник решений и замеров — заметка предложений; этот раздел —
> их обязательное место в плане, чтобы не потерялись.

### 7.1. Walking skeleton B: состояние швов

| Шов | Состояние | Где |
|---|---|---|
| 1. Снимок маршрута (B-lite) | готов; семантика — INV10.10 | `RouteTable`/`EngineRoute.stamped`, `Relay.snapshot()`; захват в первом routing-решении (`RelayTcpLink.routing()`); UDP — снимок при создании flow |
| 2. `patienceMs` параметром релея | готов; лаборатория = ответ − 500 мс, боевой дефолт 2000 мс не изменён | `Relay(patienceMs)`, `LabSettings.patienceMs` |
| 3. Pin портов | готов; прод пинит `{present.strategy}` | `EnginePorts.open(pinned=...)` |
| 4. Стартгейт копий | готов общий лок на процесс `:lab`; аллокация слотов по веткам не сделана (веток нет) | `EnginePorts(startGate)`; `LabService` передаёт общий объект |
| 5. Общий резолвер | не сделан; нужен перед параллельными ветками | `Relay.lookup()` пока внутри релея |
| 6. `AttemptGate` | готов: окно на имя + кулдаун после серии быстрых `ok`, один на прогон | `AttemptGate.kt`, `CheckRun.send()` |
| 7. Настройки файлом + страница в Диагностике | готов; дефолты: окно 10/5 с, кулдаун 2 с после 5 быстрых (<200 мс), ответ 1,9 с (диапазон 1,7–3,0) | `LabSettings`/`LabSettingsStore` (`lab-settings.json`, атомарно); блок в `DiagnosticsActivity` |
| 8. Замок `StrategyChecks` | готов | `StrategyChecks.lock` |
| 9. Разделение ранжирования и фильтра | готов: `rankedFor(service)` = глобальный порядок по строкам сервиса; фильтр «не ломать остальные» — отдельный шаг в `replacement()`/`pick()` | `NextShortlist.kt` |

Поведение прода не изменено: одна стратегия на все выбранные домены, ручной выбор и «Далее» как
в срезе 3. Проверка скелета на телефоне — NOT RUN: следующая сессия на устройстве после сборки.

### 7.2. Инварианты, записанные 2026-12-25

- INV11.5 переписан: настраиваемое окно 10/5 с и кулдаун вместо «10 за 60 с, одна попытка за раз»
  (текст среза 3 и строка мутаций приведены в соответствие в этом же заходе).
- INV11.11–INV11.16 записаны впервые (ранее — только ссылки в коде): имя не приговаривается;
  таблица исходов `Outcome.blamesStrategy`; судится только по ответившим именам; прогон без ответа
  не выносит вердиктов; терминальный исход имени — факт прогона; «не дошло» против «дошло, но молчит».
- INV11.17: десятичный ввод настроек (запятая/точка, десятые) — общее требование G6 из заметки.
- INV10.10: снимок маршрута на соединение.
- INV9.11 (записан ранее): смена стратегии/списка применяется сразу; сохранение доменов обязано
  работать и без запущенного обхода — пункт B1 ниже его нарушает.

### 7.3. Отложенные дефекты и бэклог

Порядок — по заметке (блок 17), не по приоритету реализации; приоритет назначает владелец при взятии.

- **B1 (D1; SLICE-I07-4 реализован, устройство NOT RUN).** На чистой установке домены не сохраняются без сессии прокси: `MainActivity.saveDomainSet()`
  выходит при `preset == null` до сохранения, проверку запустить нельзя. Нарушает INV9.11.
  Фикс: preset из выбранной стратегии списка; вызов `orchestrator.selectStrategy(...)` при работающем
  обходе сохранить обязательно (поправка E1 из заметки).
- **B2 (P5; реализован SLICE-I07-5, устройство NOT RUN).** Мёртвая первая цель обнуляет воронку: остальные цели сервиса не опрашиваются,
  все вердикты «неясно» при живых адресах.
- **B3 (P4; реализован SLICE-I07-6, затем P6/B4, устройство NOT RUN).** Развести производителей `no-tcp`: код SOCKS5 движка сохранять в попытку,
  исходы показывать раздельно (обратная совместимость чтения журнала). Только после этого — B4.
- **B4 (P6; реализован SLICE-I07-7, устройство NOT RUN).** Не вычёркивать имя для всех стратегий из-за `no-tcp`: `no-tcp` зависит от стратегии
  (11 пар в журналах владельца), а не только от адреса.
- **B5 (D3/P2; реализован SLICE-I07-8, устройство NOT RUN).** Смешение сетей: «Результаты» отчёта и экран диагностики показывают все сети под
  шапкой одной. Либо фильтр по текущей сети в обоих местах, либо явная группировка по сетям.
- **B6 (наследник D4; реализован SLICE-I07-9, устройство NOT RUN).** Наблюдение «до N раз за 60 секунд» в отчёте при окне 10/5 — легальная
  плотность, а не сигнал нарушения; формулировку пересмотреть, чтобы отчёт не обвинял сам себя.
- **B7 (P11; реализован SLICE-I07-11, устройство NOT RUN).** Контроль: `example.com` открылся, а Google-IP (gstatic) — нет: различать «нет сети»
  от «Google не отвечает»; нужен порог от мигания статуса.
- **B8 (P7; реализован SLICE-I07-10, устройство NOT RUN).** Повторный `found()` при смерти всех имён цели: не чаще одного раза на цель за прогон
  и через `AttemptGate` (это тоже обращение к Google).
- **B9 (шов 5).** Общий резолвер DNS между экземплярами релея: кулесценция + один пул.
- **B10 (параллельность).** Группы доменов параллельно, затем ветки внутри группы (2–3): общий
  `AttemptGate` и стартгейт уже есть; остаются владение выполнением (один worker в `:lab`),
  аллокация слотов копий по веткам (хвост шва 4) и прогресс-статус по группам.
- **B11 (F5/G5).** Списки доменов: свои списки в отдельные слоты, переименование любых +
  «сбросить имена» и предупреждение (принято), редактирование как список стратегий,
  импорт/экспорт через буфер. Автопроверка пользовательских списков — отдельной сессией
  с собственными инвариантами; до неё нужно поле «что опрашивать» у своего списка и предел размера.
- **B12 (F4/E5).** Голоса: переживание переустановки (сейчас голоса и история гибнут с данными
  приложения; INV13.6 молчит — решение владельца), голоса по снятым строкам пула (E5.1),
  устойчивость голоса от переворота за секунды (E5.2). Отложено владельцем (G4 заметки).
- **B13 (R5; фикстура в SLICE-I07-9, механика — срезы 5/8).** Фикстура чужого полевого отчёта в тестах: отчёт не смешивает сети; «неясно: 26»
  при единицах попыток невозможно без предупреждения читателю.
- **B14 (P9, Q72; реализован SLICE-I07-13, устройство NOT RUN).** Выбор 1–3 попыток: сначала ответ владельца, какой уровень имеется в виду —
  дозвон до сервера (потолок 2 адреса в `Relay.pickAddresses`) или пара «имя+стратегия».
- **B15 (R1).** Сетка проб сокета 10…5120 мс не даёт порог перехода к следующему адресу точнее
  2,56/5,12 с; настройка 2,0–4,0 с для боевого контура требует проб, привязанных к порогу.
  Для лаборатории при ответе 1,9 с второй адрес недостижим — принято осознанно (блок 13 заметки).
- **B16 (P13–P15; аудит и дешёвые фиксы — SLICE-I07-12, устройство NOT RUN).** Hardening из блока 5 заметки; перепроверить по существу перед взятием
  (в аудите блоком 17 не перепроверялись).
- **B17 (P18, Q73).** Ветка `main` не является предком рабочей; релизы собираются с arena-ветки.
  Нужно решение владельца.

### 7.4. Горизонт: B-full и автоматика (не текущий инкремент)

- Таблица маршрутов по сервисам в проде (`service → EnginePort`), сессия v2 (линия на сервис +
  фолбэк custom), команда-план вместо одной линии, откат по сервису. Pin (шов 3) и снимок (шов 1)
  к этому готовы. Версия таблицы в журнале соединений — когда понадобится диагностике.
- Бюджет копий движка — до 8 (нейтрал + 7; сейчас 6: `EnginePorts.COPIES`, C `engine_copies.c`,
  библиотеки в CMake) — решение владельца, блок 16 заметки.
- «Применить только к этому сервису» — сначала из Диагностики (решение владельца), шторка позже.
- Автоматика: новый инвариант взамен INV13.1 отдельным решением владельца (пороги свежести и
  устойчивости беды, кулдаун переключений на сервис, приоритет ручного выбора и голосов,
  запрет при коллапсе «неясно»). До B-full автоматике не на что опереться, кроме глобального привода.
