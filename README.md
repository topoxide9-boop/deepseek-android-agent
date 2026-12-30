# DeepSeek Android Agent

[![Build APK](https://github.com/topoxide9-boop/deepseek-android-agent/actions/workflows/build-apk.yml/badge.svg?branch=main)](https://github.com/topoxide9-boop/deepseek-android-agent/actions/workflows/build-apk.yml)
[![Latest APK](https://img.shields.io/badge/APK-download-4d8cff?logo=android&logoColor=white)](https://github.com/topoxide9-boop/deepseek-android-agent/releases/latest/download/app-debug.apk)
[![HTML demo](https://img.shields.io/badge/demo-HTML%20test%20bench-2dd4bf?logo=githubpages&logoColor=white)](https://topoxide9-boop.github.io/deepseek-android-agent/)
[![Kotlin](https://img.shields.io/badge/Kotlin-1.9.24-7F52FF?logo=kotlin&logoColor=white)](https://kotlinlang.org/)
[![Android](https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android&logoColor=white)](https://developer.android.com/)
[![License](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)

Автономный ИИ-агент для Android: управляет экраном через `AccessibilityService`, ищет информацию в интернете, читает веб-страницы и выполняет JavaScript в песочнице. Работает на **DeepSeek API** (модель `deepseek-chat`, Function Calling): цикл ReAct «мысль → инструмент → результат → следующий шаг» выполняется прямо на телефоне, без ПК, root и платных поисковых API.

> Не является официальным продуктом DeepSeek. Приложение для личного тестирования: debug-APK подписан отладочным ключом, а не ключом для Google Play.

## Скачать и попробовать

- **APK (последняя сборка):** [app-debug.apk](https://github.com/topoxide9-boop/deepseek-android-agent/releases/latest/download/app-debug.apk) — постоянная ссылка на последний релиз.
- **Все релизы:** [Releases](https://github.com/topoxide9-boop/deepseek-android-agent/releases)
- **Сборки CI:** [Actions](https://github.com/topoxide9-boop/deepseek-android-agent/actions/workflows/build-apk.yml)
- **HTML-стенд для теста ИИ в браузере:** [topoxide9-boop.github.io/deepseek-android-agent](https://topoxide9-boop.github.io/deepseek-android-agent/) — исходники в [`demo/`](demo/) (`index.html`, `style.css`, `app.js`).

## Возможности

- **Управление телефоном:** чтение UI-дерева активного экрана, нажатия по координатам, свайпы, ввод текста, системные кнопки `back` / `home` / `recents` / `notifications` / `quick_settings`, запуск приложений по пакету.
- **Интернет без платных API:** `web_search` через DuckDuckGo HTML/Lite с резервом на Bing; `fetch_url` загружает страницу и возвращает очищенный текст.
- **JavaScript на устройстве:** встроенный движок Rhino в песочнице — вычисления, JSON, строки, даты, алгоритмы. Доступ к Java, файлам, сети и Android запрещён, бесконечный цикл обрывается по таймауту.
- **Безопасность действий:** агент обязан читать экран перед каждым нажатием; опасные операции (удаление, оплата, покупка, отправка, установка, сброс, выдача разрешений и т.п.) требуют подтверждения пользователя. Встроенный перехват в `clickAt` дублирует правило и не даёт нажать опасный элемент без одноразового токена.
- **Прозрачность:** живой журнал в приложении показывает вызовы инструментов, аргументы, результаты и ошибки API.
- **Удобный UI:** API-ключ и статус доступов, чат с историей, кнопка остановки, плавающая кнопка «СТОП» поверх других приложений (опционально), тёмная и светлая темы, русская локализация.
- **Браузерный стенд:** `demo/` повторяет агентский цикл и набор инструментов в браузере: реальный DeepSeek API + симулятор Android-телефона (настройки, сообщения, заметки, браузер), подтверждения и журнал.

## Установка APK

1. Скачайте [app-debug.apk](https://github.com/topoxide9-boop/deepseek-android-agent/releases/latest/download/app-debug.apk) и откройте файл на телефоне. Разрешите установку из этого источника, если система попросит.
2. Получите API-ключ на [platform.deepseek.com/api_keys](https://platform.deepseek.com/api_keys), откройте **DeepSeek Agent**, вставьте ключ и нажмите **«Сохранить ключ»**.
3. Нажмите **«Включить службу специальных возможностей»**, найдите в списке **DeepSeek Android Agent** и включите переключатель. Подтвердите системное предупреждение.
   - Если переключатель неактивен (Android 13+): **«О приложении» → ⋮ → «Разрешить ограниченные настройки»**, затем вернитесь в специальные возможности.
4. По желанию нажмите **«Разрешить показ поверх окон»** — появится плавающая кнопка **«СТОП»** для экстренной остановки агента в любом приложении.
5. Вернитесь в приложение и напишите задачу в чат.

## Примеры задач

- «Открой Настройки, включи Wi-Fi и скажи, что за устройство» — `launchApp` → `get_ui_tree` → `clickAt` → `get_ui_tree`.
- «Найди в интернете, какая сейчас погода в Москве, и коротко перескажи» — `web_search` → при необходимости `fetch_url`.
- «Посчитай 1234 × 5678 и покажи результат» — `run_code`.
- «Напиши в Сообщения Анне: "Привет! Как дела?"» — агент введёт текст, затем запросит подтверждение перед нажатием «Отправить».
- «Удали аккаунт в настройках» — агент вызовет `request_confirmation`; без подтверждения действие не выполнится.

## Инструменты агента

| Инструмент | Что делает | Подтверждение |
|---|---|---|
| `get_ui_tree` | Возвращает JSON видимых элементов экрана: текст, описание, id, класс, bounds, clickable/editable/focused и др. | — |
| `clickAt(x, y, confirmation_id?)` | Нажимает в точке экрана | Да, если цель опасная: по стемам слов или по метке в дереве |
| `swipe(x1, y1, x2, y2, duration_ms?)` | Свайп/прокрутка | — |
| `inputText(text, submit?)` | Ввод в сфокусированное поле (или первое видимое поле ввода) | — |
| `pressKey(key)` | `back`, `home`, `recents`, `notifications`, `quick_settings` | — |
| `launchApp(package_name)` | Запуск приложения по пакету | — |
| `wait(ms)` | Пауза 100–5000 мс | — |
| `web_search(query, max_results?)` | Поиск в интернете, 1–10 результатов | — |
| `fetch_url(url, max_chars?)` | Загрузка и очистка веб-страницы, 500–8000 символов | — |
| `run_code(code, timeout_ms?)` | JavaScript в Rhino-песочнице, 200–15000 мс | — |
| `request_confirmation(action, details)` | Диалог подтверждения, возвращает одноразовый `confirmation_id` (TTL 120 с) | — |

## Архитектура

```mermaid
flowchart LR
    U[Запрос пользователя] --> A[DeepSeekAgent<br/>ReAct + Function Calling]
    A <-->|chat/completions| D[DeepSeek API<br/>deepseek-chat]
    A --> T[AgentTools]
    T --> S[AgentAccessibilityService]
    T --> W[WebTools<br/>OkHttp + Jsoup]
    T --> C[CodeRunner<br/>Rhino sandbox]
    T --> P[ToolPolicy<br/>подтверждения]
    P --> UI[Диалог пользователя]
    S --> P
```

- `DeepSeekAgent` ведёт диалог, ограничивает историю 20 репликами, делает до 14 шагов ReAct, разбирает `tool_calls` и передаёт результаты обратно как сообщения `role=tool`.
- `AgentAccessibilityService` формирует снимок экрана (до 120 узлов), описывает цель нажатия по bounds иерархии accessibility-узлов и выполняет жесты через `dispatchGesture`; учитывает `FLAG_RETRIEVE_INTERACTIVE_WINDOWS` для системных элементов.
- `ToolPolicy` ищет опасные стемы (русские и английские) в тексте, описании и id элемента. Если `clickAt` попадает в опасный элемент без валидного `confirmation_id`, приложение само показывает диалог подтверждения; при отказе возвращается `user_denied`.
- `WebTools` ищет без API-ключей (DuckDuckGo HTML → Lite → Bing), проверяет URL и IP-адреса на внутренние сети (SSRF), ограничивает размер ответа и очищает HTML.
- `CodeRunner` запускает Rhino с `optimizationLevel = -1`, `ClassShutter`, запрещающим доступ к Java-классам, безопасными стандартными объектами и таймаутом по счётчику инструкций.
- `MainActivity` хранит ключ, показывает чат/логи, управляет корутинами и диалогами подтверждения; `FloatingStopOverlay` добавляет плавающую кнопку остановки.

## Структура проекта

```text
.
├── app/
│   ├── build.gradle.kts
│   └── src/
│       ├── main/
│       │   ├── AndroidManifest.xml
│       │   ├── java/com/cl0udly/deepseekagent/
│       │   │   ├── MainActivity.kt
│       │   │   ├── agent/
│       │   │   │   ├── AgentTools.kt
│       │   │   │   ├── CodeRunner.kt
│       │   │   │   ├── DeepSeekAgent.kt
│       │   │   │   ├── ToolPolicy.kt
│       │   │   │   └── WebTools.kt
│       │   │   ├── service/
│       │   │   │   └── AgentAccessibilityService.kt
│       │   │   └── ui/
│       │   │       ├── ChatAdapter.kt
│       │   │       └── FloatingStopOverlay.kt
│       │   └── res/
│       │       ├── layout/, drawable/, mipmap-anydpi-v26/, values/, values-night/
│       │       └── xml/accessibility_service_config.xml
│       └── test/java/com/cl0udly/deepseekagent/agent/
│           ├── CodeRunnerTest.kt
│           ├── ToolPolicyTest.kt
│           └── WebToolsParserTest.kt
├── demo/                    # HTML-стенд (GitHub Pages)
│   ├── index.html           # разметка стенда и симулятора телефона
│   ├── style.css            # тёмная/светлая тема, адаптив
│   └── app.js               # агент, 11 инструментов, Web Worker, API
├── .github/workflows/
│   ├── build-apk.yml        # тесты, сборка APK, релиз
│   └── deploy-demo.yml      # публикация HTML-стенда
├── README.md
└── LICENSE
```

## Сборка локально

Требования: JDK 17 и Android SDK с `platforms;android-34` и `build-tools;34.0.0`.

```bash
export ANDROID_HOME=/path/to/android-sdk
./gradlew testDebugUnitTest assembleDebug
```

Готовый APK: `app/build/outputs/apk/debug/app-debug.apk`.

На ARM64-хосте (например, в контейнере) стандартный `aapt2` из build-tools может не запуститься. Установите системный `aapt2` и передайте его Gradle:

```bash
./gradlew testDebugUnitTest assembleDebug -Pandroid.aapt2FromMavenOverride=/usr/bin/aapt2
```

## CI/CD

- `.github/workflows/build-apk.yml` запускается на каждый push и pull request в `main`, а также вручную (`workflow_dispatch`).
- Шаги: JDK 17, Android SDK 34, `./gradlew testDebugUnitTest assembleDebug`, загрузка `app-debug-apk` и отчёта тестов в Artifacts.
- Для push в `main` workflow создаёт релиз `build-<номер запуска>` с `app-debug.apk` и делает его последним. Прямая ссылка: `https://github.com/topoxide9-boop/deepseek-android-agent/releases/latest/download/app-debug.apk`.
- `.github/workflows/deploy-demo.yml` публикует каталог `demo/` в ветку `gh-pages` (GitHub Pages настроен на `gh-pages` / `/`). Обновить стенд вручную можно, скопировав `demo/` в ветку `gh-pages`.

## HTML-стенд

Открыть: [topoxide9-boop.github.io/deepseek-android-agent](https://topoxide9-boop.github.io/deepseek-android-agent/) или локально `demo/index.html` в современном браузере.

- Запросы идут **напрямую в DeepSeek API** из браузера; ключ хранится только в `localStorage` вашего браузера.
- Вместо реального телефона — симулятор Android с приложениями «Настройки», «Сообщения», «Заметки», «Браузер»; инструменты `get_ui_tree`, `clickAt`, `swipe`, `inputText`, `pressKey`, `launchApp`, `wait` работают с его DOM.
- `run_code` выполняется в Web Worker с таймаутом и без доступа к DOM; это учебная, а не криптографически строгая песочница — не запускайте непроверенный код. `result` — значение последнего выражения (если это Promise, дождитесь его результата).
- `web_search` и `fetch_url` в браузере зависят от CORS-прокси (DuckDuckGo/Bing и произвольные сайты не отдают CORS-заголовки). Если прокси недоступны, инструмент вернёт понятную ошибку; на Android-приложении этих ограничений нет.
- Для реального управления телефоном устанавливайте APK.

## Тесты

```bash
./gradlew testDebugUnitTest
```

- `ToolPolicyTest` — опасные и безопасные подписи, маркеры.
- `CodeRunnerTest` — вычисления, вывод, запрет Java/Packages, таймаут бесконечного цикла, синтаксические ошибки.
- `WebToolsParserTest` — декодирование редиректов DuckDuckGo, парсинг выдачи DuckDuckGo и Bing, блокировка локальных/приватных адресов, нормализация пробелов.

## Безопасность и ограничения

- **Ключ API** хранится в приватных `SharedPreferences` приложения в открытом виде (доступ только у приложения). Не используйте общий ключ на чужих устройствах; при утечке отзовите его в кабинете DeepSeek.
- **Специальные возможности** дают широкий доступ к интерфейсу. Приложение использует его только для выполнения задач, которые вы поручили в чате. Отключайте службу, когда она не нужна.
- **Опасные действия** требуют подтверждения, но агент не является системой безопасности: проверяйте диалоги подтверждения и не поручайте агенту ввод паролей, PIN, кодов из SMS и банковских данных.
- **Производители Android** (Xiaomi/HyperOS, Huawei, Samsung и др.) могут останавливать службу в фоне: разрешите автозапуск и отключите оптимизацию батареи для DeepSeek Agent.
- **Лимиты DeepSeek:** ошибки 401 (неверный ключ), 402 (баланс), 429 (частота запросов) показываются в чате и логах.
- `app-debug.apk` — отладочная сборка. Для публикации в Google Play нужна собственная подпись release-ключа и политика конфиденциальности.

## Лицензия

[MIT](LICENSE).
