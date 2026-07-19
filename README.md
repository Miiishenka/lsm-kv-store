<div align="center">

# 🗄️ LSM Key-Value Store

### Встраиваемое персистентное key-value хранилище на LSM-дереве

**Пиши в память. Сливай на диск. Читай отовсюду в правильном порядке.**

Встраиваемая база данных на **Java 21**, построенная по модели **LSM-tree** (Log-Structured Merge-tree):
запись идёт в сортированную таблицу в памяти, которая фоново сбрасывается в неизменяемые
**SSTable**-файлы, а фоновая компакция сливает их в один. Данные хранятся в виде `MemorySegment`
и читаются **zero-copy** через memory-mapped файлы и **Foreign Function & Memory API**.

<br/>

<!-- Технологии -->
<img alt="Java" src="https://img.shields.io/badge/Java-ED8B00?style=for-the-badge&logo=openjdk&logoColor=white">
<img alt="Gradle" src="https://img.shields.io/badge/Gradle-02303A?style=for-the-badge&logo=gradle&logoColor=white">
<img alt="JUnit5" src="https://img.shields.io/badge/JUnit5-25A162?style=for-the-badge&logo=junit5&logoColor=white">
<img alt="FFM API" src="https://img.shields.io/badge/FFM%20API-mmap-b07219?style=for-the-badge">

<!-- Мета-бейджи репозитория -->
<br/>

<img alt="Last commit" src="https://img.shields.io/github/last-commit/Miiishenka/lsm-kv-store?style=flat-square&color=blue">
<img alt="Repo size" src="https://img.shields.io/github/repo-size/Miiishenka/lsm-kv-store?style=flat-square&color=success">
<img alt="Top language" src="https://img.shields.io/github/languages/top/Miiishenka/lsm-kv-store?style=flat-square">
<img alt="Stars" src="https://img.shields.io/github/stars/Miiishenka/lsm-kv-store?style=flat-square&color=yellow">
<img alt="Forks" src="https://img.shields.io/github/forks/Miiishenka/lsm-kv-store?style=flat-square">

</div>

---

## ✨ Возможности

- 🧩 **LSM-tree** — запись в memtable в памяти, фоновый сброс в неизменяемые SSTable, фоновая компакция.
- 🔑 **upsert / get** — вставка, обновление и точечное чтение записей произвольного бинарного размера.
- 📚 **Диапазонные запросы** `get(from, to)` — упорядоченная итерация по данным сразу из памяти и всех файлов, с ленивой подгрузкой (диапазон не обязан помещаться в ОЗУ целиком).
- 🪦 **Удаление через tombstone** — `upsert` с `value == null` помечает ключ удалённым; такие записи не возвращаются при чтении и вычищаются при компакции.
- 💾 **Автоматический фоновый flush** — при превышении порога `flushThresholdBytes` таблица в памяти сбрасывается на диск в отдельном потоке, не блокируя чтение и запись; при перегрузке `upsert` бросает исключение вместо `OutOfMemory`.
- 🧹 **Фоновая компакция** `compact()` — слияние всех SSTable на диске в один с атомарным переименованием (устойчиво к падению в процессе).
- 🧵 **Потокобезопасность** — все методы можно вызывать конкурентно (`ConcurrentSkipListMap` + `ReadWriteLock` + атомарный учёт размера).
- ⚡ **Zero-copy чтение** — SSTable мапятся в память (`FileChannel.map` + `Arena`), поиск идёт прямо по off-heap сегменту без копирования в кучу.
- 🔎 **Бинарный поиск по SSTable** — записи и разреженный индекс отсортированы, точечный поиск за `O(log n)`.

---

## 🛠 Технологический стек

<table>
  <tr>
    <td align="center" width="120">
      <img src="https://cdn.jsdelivr.net/gh/devicons/devicon/icons/java/java-original.svg" width="42" height="42" alt="Java"/><br/>Java 21
    </td>
    <td align="center" width="120">
      <img src="https://cdn.jsdelivr.net/gh/devicons/devicon/icons/gradle/gradle-original.svg" width="42" height="42" alt="Gradle"/><br/>Gradle
    </td>
    <td align="center" width="120">
      <img src="https://cdn.jsdelivr.net/gh/devicons/devicon/icons/junit/junit-original.svg" width="42" height="42" alt="JUnit"/><br/>JUnit 5
    </td>
  </tr>
</table>

**Основное**
- **Java 21** с preview-фичами (`--enable-preview`)
- **[Foreign Function & Memory API](https://docs.oracle.com/en/java/javase/21/core/foreign-function-and-memory-api.html)** — `MemorySegment`, `Arena`, memory-mapped файлы
- Структуры данных: `ConcurrentSkipListMap`, `PriorityQueue`, `ReentrantReadWriteLock`, `ExecutorService`

**Инструменты и качество**
- **Gradle** (wrapper в комплекте) — сборка и запуск тестов
- **JUnit 5** — модульные, персистентные и concurrency-тесты
- **[Checkstyle](https://checkstyle.org/)** + **[Error Prone](https://errorprone.info/)** — статический анализ, сборка с `-Werror`
- **GitHub Actions** — CI: checkstyle + тесты на каждый push/PR

---

## 🧭 Архитектура

Классический путь данных LSM-дерева: запись всегда попадает в сортированную таблицу в памяти
(memtable). По достижении порога она превращается в снапшот и **фоново** сбрасывается в новый
неизменяемый SSTable-файл. Чтение идёт по всем источникам сразу — memtable, сбрасываемая таблица
и все SSTable — и объединяется `MergeIterator`, который для одинаковых ключей отдаёт самую свежую
версию и пропускает удалённые. `compact()` фоново сливает файлы на диске в один.

```mermaid
flowchart TB
    Client["🖥️ Клиент"]

    subgraph Memory["🧠 ОЗУ"]
        MT["Memtable<br/>ConcurrentSkipListMap"]
        FT["Flushing table<br/>снапшот на время flush"]
    end

    subgraph Disk["💽 Диск — memory-mapped SSTable"]
        S0["SSTable 0"]
        S1["SSTable 1"]
        SN["SSTable N"]
    end

    MI["🔀 MergeIterator<br/>k-way merge + свежесть + tombstone"]

    Client -->|"upsert"| MT
    MT -->|"порог flushThresholdBytes"| FT
    FT -->|"фоновый flush"| SN

    Client -->|"get / get(from,to)"| MI
    MI --> MT
    MI --> FT
    MI --> S0
    MI --> S1
    MI --> SN

    S0 -->|"compact()"| C["🧹 единый SSTable"]
    S1 --> C
    SN --> C
```

<details>
<summary>📂 <b>Структура проекта</b> (нажмите, чтобы развернуть)</summary>

<br/>

```
lsm-kv-store/
├── src/main/java/ru/vk/itmo/
│   ├── Dao.java                      # интерфейс хранилища (get/upsert/flush/compact/close)
│   ├── Entry.java · BaseEntry.java   # запись «ключ–значение»
│   ├── Config.java                   # basePath + flushThresholdBytes
│   ├── solution/                     # ── реализация LSM-хранилища ──
│   │   ├── MemorySegmentDao.java     #   ядро: memtable, flush, compact, close, блокировки
│   │   ├── SSTable.java              #   mmap-таблица на диске (record)
│   │   ├── Utils.java                #   формат файла, бинарный поиск, компаратор сегментов
│   │   ├── MergeIterator.java        #   k-way слияние с приоритетом свежести
│   │   ├── PeekIterator.java         #   итератор с подглядыванием (peek)
│   │   └── MemorySegmentIterator.java#   итерация по одному SSTable в диапазоне
│   └── test/                         # тестовая обвязка (DaoFactory, TestDao) — от курса
└── src/test/java/ru/vk/itmo/         # набор тестов — от курса
```

</details>

<details>
<summary>🗂️ <b>Формат SSTable-файла</b></summary>

<br/>

Каждый SSTable состоит из **индекса** (смещения) и **данных**. Все смещения — 8-байтные `long`.

```
┌──────────────────────── ИНДЕКС ────────────────────────┐┌───────── ДАННЫЕ ─────────┐
│ key0_start │ value0_start │ key1_start │ value1_start │…││ key0 │ value0 │ key1 │ … │
└────────────────────────────────────────────────────────┘└──────────────────────────┘
```

- Для каждой записи хранится пара смещений: начало ключа и начало значения.
- Конец ключа/значения вычисляется по началу следующего поля — отдельно длины не хранятся.
- **Tombstone (удаление):** старший бит `value_start` (`1L << 63`) выставлен в 1 — значит, значение отсутствует.
- Индекс отсортирован по ключам, поэтому точечный поиск (`Utils.indexOf`) — это **бинарный поиск** прямо по mmap-сегменту.

</details>

<details>
<summary>🧵 <b>Модель конкурентности</b></summary>

<br/>

| Механизм | Роль |
|----------|------|
| `ConcurrentSkipListMap` | сортированная memtable, безопасная для конкурентных `upsert`/чтений |
| `ReentrantReadWriteLock` | `readLock` на `upsert`, `writeLock` на подмену таблиц при flush/compact |
| `AtomicLong` | учёт размера memtable для срабатывания порога flush |
| два `single-thread ExecutorService` | отдельные фоновые очереди для `flush` и `compact` |
| `Arena.ofShared()` | владение памятью всех mmap-сегментов; закрывается один раз в `close()` |

`close()` идемпотентен: повторный вызов проверяет, жив ли `Arena`, и не делает ничего лишнего.

</details>

---

## 📡 API (`Dao<MemorySegment, Entry<MemorySegment>>`)

| Метод | Описание |
|-------|----------|
| `upsert(Entry)` | Вставить или обновить запись. `value == null` → удаление (tombstone). |
| `get(key)` | Получить запись по ключу (или `null`). |
| `get(from, to)` | Упорядоченный итератор по диапазону `[from, to)`. |
| `allFrom(from)` · `allTo(to)` · `all()` | Диапазоны «от», «до» и «всё целиком». |
| `flush()` | Фоновый сброс memtable в новый SSTable. |
| `compact()` | Фоновое слияние всех SSTable на диске в один. |
| `close()` | Дождаться фоновых операций и освободить ресурсы (идемпотентно). |

---

## 🚀 Запуск и использование

### Требования
- ☕ **JDK 21** (используется preview-API, нужен флаг `--enable-preview`)

<details open>
<summary><b>Сборка и тесты</b></summary>

<br/>

```bash
# полный прогон: checkstyle + все тесты (ровно то, что делает CI)
./gradlew clean check test
```

> Тестам передаётся `-Xmx64m` и `--enable-preview` — это уже настроено в `build.gradle`.

</details>

<details>
<summary><b>Пример использования из кода</b></summary>

<br/>

```java
import ru.vk.itmo.*;
import ru.vk.itmo.solution.MemorySegmentDao;

import java.lang.foreign.MemorySegment;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Iterator;

// flush в фоне при достижении 4 МБ в памяти
Config config = new Config(Path.of("data"), 4 * 1024 * 1024);

try (var dao = new MemorySegmentDao(config)) {
    MemorySegment key   = MemorySegment.ofArray("user:1".getBytes(StandardCharsets.UTF_8));
    MemorySegment value = MemorySegment.ofArray("Alice".getBytes(StandardCharsets.UTF_8));

    dao.upsert(new BaseEntry<>(key, value));   // запись
    Entry<MemorySegment> found = dao.get(key);  // чтение

    Iterator<Entry<MemorySegment>> range =      // диапазонный запрос [from, to)
            dao.get(key, null);

    dao.upsert(new BaseEntry<>(key, null));      // удаление (tombstone)
    dao.compact();                               // слить файлы на диске
}                                                // close(): flush + освобождение ресурсов
```

> Запускать с `--enable-preview` (Java 21). В IDE не забудьте добавить `-Xmx64m` при прогоне тестов.

</details>

---

## ⚙️ Как это работает

1. **Запись.** `upsert` кладёт запись в `ConcurrentSkipListMap` (memtable) под `readLock` и атомарно обновляет учёт размера. Как только размер превышает `flushThresholdBytes`, запускается фоновый `flush`.
2. **Flush.** Под `writeLock` текущая memtable становится «сбрасываемой», а на её место встаёт новая пустая. Снапшот сериализуется в новый файл `ss-tableN`, затем мапится в память и добавляется в список SSTable. Всё это время данные доступны на чтение.
3. **Чтение.** `get(from, to)` собирает итераторы по всем источникам (SSTable → сбрасываемая таблица → memtable) и объединяет их `MergeIterator` на базе `PriorityQueue`: для одинаковых ключей побеждает источник с бо́льшим `id` (самый свежий), а tombstone-записи пропускаются.
4. **Компакция.** `compact()` фоново сливает все SSTable в один файл `ss-table0`, удаляет старые и атомарно переименовывает результат (`ss-table0 → ss-table1`) — это делает операцию устойчивой к падению процесса в середине.
5. **Закрытие.** `close()` дожидается фоновых операций, закрывает пулы потоков и `Arena` (освобождая всю mmap-память); повторный вызов безопасен.

---

## 📜 Происхождение

Проект вырос из домашнего задания курса **VK NoSQL (2025)** — реализация DAO поверх LSM-дерева.

- **Мой код:** пакет `ru.vk.itmo.solution` (`MemorySegmentDao`, `SSTable`, `Utils`, `MergeIterator`, `PeekIterator`, `MemorySegmentIterator`) и фабрика `ru.vk.itmo.test.solution.MemorySegmentDaoFactory`.
- **Предоставлено курсом:** интерфейсы (`Dao`, `Entry`, `BaseEntry`, `Config`), тестовая обвязка (пакет `ru.vk.itmo.test`) и набор тестов (`src/test`) — оставлены для воспроизводимой проверки корректности.

---

<div align="center">

Встраиваемое LSM key-value хранилище · **Java 21** · Foreign Function & Memory API

Сделано с ❤️ и ☕

</div>
