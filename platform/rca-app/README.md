# rca-app

Приложение диагностики: принимает алерты, запускает стратегии S1–S6, хранит протоколы, считает оценку по карточке.

## Слои

```mermaid
flowchart TD
    api["api<br/>контроллеры, мапперы, ошибки"] --> application["application<br/>сервисы, транзакции, фоновые запуски"]
    application --> diagnosis["diagnosis<br/>стратегии S1–S6, промпты, порты"]
    application --> storage["storage<br/>SQL, формат колонок"]
    application --> infrastructure["infrastructure<br/>LLM, MCP, HolmesGPT, карточки"]
    infrastructure -. "реализует порты" .-> diagnosis
    diagnosis --> domain["domain<br/>инцидент, граф, ранжирование, оценка"]
    storage --> domain
    infrastructure --> domain
```

Направление зависимостей и отсутствие циклов между пакетами проверяет `ArchitectureTest`.

| Нужно | Куда |
|---|---|
| Новая стратегия | Компонент с `DiagnosisStrategy` в `diagnosis`; запуск, протокол и оценка — общие |
| Новая операция API | `openapi.yaml` → сборка → контроллер реализует сгенерированный интерфейс |
| Новая колонка | Миграция Flyway + репозиторий в `storage` |

`DigestPreparation` — общая подготовка данных S1, S3, S4 и старта S5. `RunJournal` — журнал запуска: стратегия пишет в него по ходу, поэтому при сбое сохраняется то, что успели.

## API

Контракт — [openapi.yaml](src/main/resources/openapi/openapi.yaml): 11 операций. Интерфейсы и модели генерируются при сборке в `target/generated-sources/openapi`, править их руками не нужно. Локально: <http://localhost:8090/swagger-ui.html> (выключить — `VKR_SWAGGER_UI=false`).

- **Запрос отклонён** — 4xx/5xx, `{code, error, details}`; в базе ничего не изменилось.
- **Эксперимент не удался** — 200, `stop_reason: error`, `error_code` и `error`; протокол сохранён.

## Сборка и проверка

```bash
mvn -B -f platform/pom.xml clean verify
```

Для тестов с PostgreSQL нужен Docker, без него они пропускаются. Промпты сверяются с эталоном `src/test/resources/golden/prompts.json`: меняется промпт — меняется и `PROMPT_VERSION`, и эталон.
