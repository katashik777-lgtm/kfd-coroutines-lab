# Гонка, которую ты докажешь + Kotlin Flow импорт

Репозиторий с выполненными заданиями:
1. **«Гонка, которую ты докажешь»** — доказательство data race в `given/`, исправление в `fixed/`, замеры производительности и ADR.
2. **«Kotlin Flow: как остановить и продолжить загрузку»** — постраничный импорт файлов на холодном `Flow`, `StateFlow<ImportProgress>`, отмена, обработка ошибок, продолжение и перезапуск.

| Команда (Linux / macOS) | Что запускается |
| --- | --- |
| `./gradlew build` | Сборка, тесты индексатора, бенчмарк и все тесты `FlowImporterTest`. |
| `./gradlew :proof:raceProof -Pkfd.target=given` | Проверка воспроизведения гонки в `given/` (ожидаемо падает >= 90/100 раз). |
| `./gradlew :proof:raceProof -Pkfd.target=fixed` | Проверка отсутствия гонки в `fixed/` (ожидаемо `0/100` отказов). |
| `./gradlew :proof:test --tests "lab.proof.FlowImporterTest"` | Запуск только JUnit-тестов импорта на Kotlin Flow. |
| `./gradlew :proof:test --tests "lab.proof.ThroughputTest" --info` | Запуск замеров производительности и масштабирования. |

---

## Отчёт по заданию «Гонка, которую ты докажешь»

### 1. Дефект

В исходном индексаторе ([given/Indexer.kt](given/src/main/kotlin/lab/given/Indexer.kt#L9-L15)) метод `record(path, lines)` обновляет два общих поля: `totalLines` и `filesByExtension`. Операция `filesByExtension[extension] = ...` защищена `synchronized(filesByExtension)`, а `totalLines += lines` выполняется **без синхронизации**. Инкремент `totalLines += lines` состоит из чтения текущего значения, сложения и записи обратно.

Ожидаемая статистика для пары вызовов `record("A.kt", 3)` и `record("B.kt", 5)`:
- `totalLines = 8`
- `filesByExtension = {kt=2}`

В трассе Lincheck ниже `Thread 2` читает `totalLines -> 0` в `record("B.kt", 5)`, после чего планировщик переключается на `Thread 1`. `Thread 1` полностью выполняет `record("A.kt", 3)`: читает `totalLines -> 0`, записывает `totalLines = 3` и обновляет `filesByExtension` до `{kt=1}`. Затем `Thread 2` возобновляет работу со старым прочитанным значением `0`, записывает `totalLines = 5` (затирая результат `Thread 1`) и обновляет `filesByExtension` до `{kt=2}`. В итоге `snapshot()` возвращает `totalLines = 5` вместо `8`.

### 2. Исправление

В исправленном индексаторе ([fixed/Indexer.kt](fixed/src/main/kotlin/lab/fixed/Indexer.kt#L5-L18)) добавлен общий объект блокировки `private val lock = Any()`. Вычисление расширения `path.substringAfterLast('.')` выполняется до входа в критическую секцию, а обновление `totalLines` и `filesByExtension` в `record()`, а также чтение обоих полей в `snapshot()` выполняются под `synchronized(lock)`.

Это гарантирует взаимное исключение и отношение *happens-before* между всеми вызовами `record()` и `snapshot()`: ни одно обновление `totalLines` не теряется, а `snapshot()` всегда видит согласованное состояние обоих полей. Обоснование выбора по сравнению с альтернативой приведено в [docs/adr-001-concurrency.md](docs/adr-001-concurrency.md).

### 3. Проверки

Первая трасса контрпримера, полученная от Lincheck на `given/`:

```text
= Concurrent test failed =

java.lang.IllegalStateException: STATS_MISMATCH: expected totalLines=8, filesByExtension={kt=2}, actual totalLines=5, filesByExtension={kt=2}
	at lab.proof.RaceProofTest.defectReproduced$lambda$0(RaceProofTest.kt:45)
	at java.base/java.lang.Thread.run(Unknown Source)

The following interleaving leads to the error:
| ------------------------------------------------------------------------------------------------------------------------------------------- |
|                         Main Thread                         |           Thread 1           |                    Thread 2                    |
| ------------------------------------------------------------------------------------------------------------------------------------------- |
| Indexer.<init>(): Indexer#1                                 |                              |                                                |
| thread(block = Lambda#1): Thread#1                          |                              |                                                |
| thread(block = Lambda#2): Thread#2                          |                              |                                                |
| switch (reason: waiting for Thread 1 to finish)             |                              |                                                |
|                                                             |                              | run()                                          |
|                                                             |                              |   $indexer.record("B.kt", 5)                   |
|                                                             |                              |     totalLines ➜ 0                             |
|                                                             |                              |     switch                                     |
|                                                             | run()                        |                                                |
|                                                             |   $indexer.record("A.kt", 3) |                                                |
|                                                             |     ... (totalLines = 3)     |                                                |
|                                                             |                              |     totalLines = 5                             |
|                                                             |                              |     MONITORENTER                               |
|                                                             |                              |     filesByExtension.getOrDefault("kt", 0): 1  |
|                                                             |                              |     filesByExtension.put("kt", 2): 1           |
|                                                             |                              |     MONITOREXIT                                |
| Thread#1.join()                                             |                              |                                                |
| Thread#2.join()                                             |                              |                                                |
| indexer.snapshot(): Stats#1                                 |                              |                                                |
| stats.getTotalLines(): 5                                    |                              |                                                |
```

Результаты прогонов `raceProof`:
- `RACE-PROOF: 100/100 runs failed on given/`
- `RACE-PROOF: 0/100 runs failed on fixed/`

Workflow в GitHub Actions:
- `ci`: https://github.com/katashik777-lgtm/kfd-coroutines-lab/actions/runs/47052819670
- `race-proof`: https://github.com/katashik777-lgtm/kfd-coroutines-lab/actions/runs/47052870122

### 4. Замеры

- **Условия:** Apple M4, 10 доступных процессоров, Mac OS X 15.8.1 (aarch64), JDK 25.0.4.1 (Microsoft).
- **Вход:** 200 000 элементов, `SEED = 42`; генерация и проверка эталона вне замера.
- **Прогрев:** 3 запуска; далее 5 измерений, мс (варианты чередовались в каждой итерации):
  - `given/`, 8 потоков: `18.95 23.23 17.80 18.28 19.08`; медиана `18.95` мс (разброс `17.80–23.23` мс).
  - `fixed/`, 8 потоков: `14.98 12.89 12.80 12.46 14.95`; медиана `12.89` мс (разброс `12.46–14.98` мс).
  - **Изменение времени:** `(12.89 − 18.95) / 18.95 × 100% ≈ −32.0%`.
  - `fixed/`, 1 поток: `9.47 8.51 6.43 6.40 6.27`; медиана `6.43` мс (разброс `6.27–9.47` мс).
  - **Масштабирование `fixed/`:** `t_1 / t_8 = 6.43 / 12.89 ≈ 0.50x`.

**Вывод:** На 8 потоках `fixed/` оказался быстрее `given/` (из-за выноса `substringAfterLast('.')` за пределы монитора и отсутствия *false sharing* на несинхронизированном `totalLines`), однако относительно 1 потока ускорения нет (`0.50x`). Причина — очень малый объём полезной работы в `record()` по сравнению с конкуренцией 8 потоков за один общий замок `lock` и накладными расходами на создание/синхронизацию потоков.

---

## Отчёт по заданию «Kotlin Flow: как остановить и продолжить загрузку»

Реализация находится в [fixed/FlowImporter.kt](fixed/src/main/kotlin/lab/fixed/FlowImporter.kt), тесты — в [proof/FlowImporterTest.kt](proof/src/test/kotlin/lab/proof/FlowImporterTest.kt).

### Запуск тестов

```bash
./gradlew :proof:test --tests "lab.proof.FlowImporterTest"
```

### Обычный запуск (`extension = "kt"`, `limit = 3`)

- **Запрошенные страницы:** `[1, 2]` (3-я страница не запрашивается, т.к. `take(3)` завершает сбор сразу после `src/Report.kt`).
- **Индексатор:** `3` файла (`src/Main.kt` — 12, `src/Parser.kt` — 7, `src/Report.kt` — 5), `24` строки.
- **Состояние пользователя (`progress.value`):** `ImportProgress(status=COMPLETED, filesCount=3, totalLines=24, failedPage=null)`.

### Прерванный запуск и продолжение (ошибка на странице 2)

1. При сбое `loadPage(2)` (`PageLoadException`):
   - **Запрошенные страницы:** `[1, 2]`
   - **Индексатор:** `1` файл (`src/Main.kt`), `12` строк
   - **Состояние пользователя:** `ImportProgress(status=FAILED, filesCount=1, totalLines=12, failedPage=2)`
2. После устранения сбоя и вызова `resume()`:
   - **Полный журнал запросов:** `[1, 2, 2]`
   - **Индексатор:** `3` файла, `24` строки
   - **Состояние пользователя:** `ImportProgress(status=COMPLETED, filesCount=3, totalLines=24, failedPage=null)`
