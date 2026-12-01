# Отчёт о тестах
CI (workflow «Cinema Edition CI», `gradle :cinema:testDebugUnitTest :cinema:lintDebug :cinema:assembleDebug`): tests=76, failures=0, errors=0, skipped=0; lint без ошибок.
Группы: KinoboxParserTest, SeasonVarParserTest, AdapterTest, HostPolicyTest, ClassifierAndMatcherTest, RepositoryTest (Robolectric + Room in-memory), SnpImporterTest, SyncEngineTest.
Не покрыто автотестами: Compose-UI, плеер, менеджер загрузок, WorkManager, живые источники.
