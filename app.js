/* DeepSeek Agent — HTML test bench: real DeepSeek API + simulated Android tools. */
(() => {
  'use strict';

  const API_URL = 'https://api.deepseek.com/chat/completions';
  const MODEL = 'deepseek-chat';
  const STORAGE_KEY = 'ds_html_demo_api_key_v1';
  const MAX_STEPS = 14;
  const MAX_TOOL_RESULT_CHARS = 32000;
  const MAX_HISTORY_MESSAGES = 20;
  const CONFIRMATION_TTL_MS = 120000;
  const SCREEN_W = 1080;
  const SCREEN_H = 1920;

  const $ = (id) => document.getElementById(id);

  const els = {
    phoneScreen: $('phoneScreen'),
    phoneToast: $('phoneToast'),
    activeAppLabel: $('activeAppLabel'),
    statusClock: $('statusClock'),
    statusWifi: $('statusWifi'),
    homeDate: $('homeDate'),
    wifiRow: $('wifiRow'),
    wifiState: $('wifiState'),
    accountAvatar: $('accountAvatar'),
    accountName: $('accountName'),
    accountEmail: $('accountEmail'),
    accountDeletedNote: $('accountDeletedNote'),
    deleteAccountBtn: $('deleteAccountBtn'),
    imThread: $('imThread'),
    messageInput: $('messageInput'),
    sendMessageBtn: $('sendMessageBtn'),
    noteInput: $('noteInput'),
    noteList: $('noteList'),
    notesEmpty: $('notesEmpty'),
    resetPhoneBtn: $('resetPhoneBtn'),
    toggleLogBtn: $('toggleLogBtn'),
    logPanel: $('logPanel'),
    clearLogBtn: $('clearLogBtn'),
    logList: $('logList'),
    logCount: $('logCount'),
    chatPanel: $('chatPanel'),
    chatSubtitle: $('chatSubtitle'),
    keyState: $('keyState'),
    openKeyBtn: $('openKeyBtn'),
    clearChatBtn: $('clearChatBtn'),
    keyForm: $('keyForm'),
    apiKeyInput: $('apiKeyInput'),
    removeKeyBtn: $('removeKeyBtn'),
    keyError: $('keyError'),
    messages: $('messages'),
    suggestions: $('suggestions'),
    composer: $('composer'),
    promptInput: $('promptInput'),
    sendBtn: $('sendBtn'),
    stopBtn: $('stopBtn'),
    confirmModal: $('confirmModal'),
    confirmAction: $('confirmAction'),
    confirmDetails: $('confirmDetails'),
    confirmOkBtn: $('confirmOkBtn'),
    confirmCancelBtn: $('confirmCancelBtn')
  };

  /* State */

  let currentScreen = 'home';
  let wifiOn = false;
  let accountDeleted = false;
  let toastTimer = null;
  let activeConfirmation = null;
  let pendingConfirmation = null;
  let apiHistory = [];
  let isRunning = false;
  let runController = null;
  let logs = [];
  let codeJobSeq = 0;

  /* Small helpers */

  function escapeHtml(value) {
    return String(value ?? '').replace(/[&<>"']/g, (ch) => ({
      '&': '&amp;',
      '<': '&lt;',
      '>': '&gt;',
      '"': '&quot;',
      "'": '&#39;'
    }[ch]));
  }

  function truncate(value, max) {
    const text = String(value ?? '');
    if (text.length <= max) return text;
    return text.slice(0, Math.max(0, max - 1)) + '…';
  }

  function normalizeWhitespace(text) {
    return String(text ?? '').replace(/\s+/g, ' ').trim();
  }

  function nowTime() {
    return new Date().toLocaleTimeString('ru-RU', { hour: '2-digit', minute: '2-digit', second: '2-digit' });
  }

  function abortError() {
    return new DOMException('Операция отменена', 'AbortError');
  }

  function isAbortError(err) {
    return Boolean(err) && (err.name === 'AbortError' || err.code === 20);
  }

  function throwIfAborted(signal) {
    if (signal && signal.aborted) throw abortError();
  }

  function sleep(ms, signal) {
    return new Promise((resolve, reject) => {
      if (signal && signal.aborted) {
        reject(abortError());
        return;
      }
      const onAbort = () => {
        clearTimeout(timer);
        reject(abortError());
      };
      const timer = setTimeout(() => {
        if (signal) signal.removeEventListener('abort', onAbort);
        resolve();
      }, ms);
      if (signal) signal.addEventListener('abort', onAbort, { once: true });
    });
  }

  async function fetchWithSignal(url, options = {}, timeoutMs = 15000, outerSignal = null) {
    throwIfAborted(outerSignal);
    const controller = new AbortController();
    let timedOut = false;
    const timer = setTimeout(() => {
      timedOut = true;
      controller.abort();
    }, timeoutMs);
    const onAbort = () => controller.abort();
    if (outerSignal) outerSignal.addEventListener('abort', onAbort, { once: true });
    try {
      return await fetch(url, Object.assign({}, options, { signal: controller.signal }));
    } catch (err) {
      if (outerSignal && outerSignal.aborted) throw abortError();
      if (timedOut) {
        const timeoutError = new Error('Превышено время ожидания ответа');
        timeoutError.name = 'TimeoutError';
        throw timeoutError;
      }
      throw err;
    } finally {
      clearTimeout(timer);
      if (outerSignal) outerSignal.removeEventListener('abort', onAbort);
    }
  }

  function intArg(value, fallback) {
    const number = Number(value);
    return Number.isFinite(number) ? Math.round(number) : fallback;
  }

  /* System prompt and tool definitions */

  const SYSTEM_PROMPT = `
Ты — DeepSeek Android Agent, автономный ИИ-агент. Сейчас ты работаешь в HTML-стенде: экран Android симулируется в браузере, а инструменты get_ui_tree, clickAt, swipe, inputText, pressKey, launchApp и wait управляют этим симулятором. Дополнительно доступны web_search, fetch_url, run_code и request_confirmation.

## Инструменты
- get_ui_tree(max_nodes?) — дерево видимых элементов активного экрана. Формат JSON: screen=[ширина, высота] в пикселях, package, nodes[]. Поля узла: i, parent, depth, class, text, desc, id, hint, bounds=[left, top, right, bottom] в пикселях экрана, clickable, editable, focused, checkable/checked, enabled=false.
- clickAt(x, y, confirmation_id?) — нажатие в точке экрана.
- swipe(x1, y1, x2, y2, duration_ms?) — свайп.
- inputText(text, submit?) — ввод текста в активное поле ввода.
- pressKey(key) — back | home | recents | notifications | quick_settings.
- launchApp(package_name) — запуск приложения по имени пакета.
- wait(ms) — пауза 100–5000 мс.
- web_search(query, max_results?) — поиск актуальной информации в интернете.
- fetch_url(url, max_chars?) — чтение публичной веб-страницы.
- run_code(code, timeout_ms?) — выполнение JavaScript (print, console.log; без доступа к сети и файлам).
- request_confirmation(action, details) — запрос подтверждения у пользователя.

## Железные правила безопасности
1. НИКОГДА не нажимай вслепую. Перед КАЖДЫМ вызовом clickAt сначала вызови get_ui_tree и вычисли центр нужного элемента: x=(left+right)/2, y=(top+bottom)/2. Бери координаты только из последнего дерева. После любого действия, меняющего экран (нажатие, свайп, ввод, запуск приложения, системная кнопка), снова вызывай get_ui_tree.
2. Перед опасными действиями — удаление файлов, данных или аккаунта, сброс настроек, покупка, оплата, перевод денег, оформление заказа, подписка, установка или удаление приложений, выдача разрешений, отправка или публикация — ОБЯЗАТЕЛЬНО вызови request_confirmation(action, details) с точным описанием того, что произойдёт. Продолжай только если confirmed=true, и передай полученный confirmation_id в следующий опасный clickAt. Если confirmed=false — немедленно остановись, не повторяй действие и не ищи обходной путь.
3. Встроенная защита приложения также перехватывает нажатия на элементы с опасными словами («Удалить», «Оплатить», «Купить», «Сбросить», «Отправить», «Подтвердить», «Установить» и т.п.) и сама показывает пользователю диалог. Не пытайся обойти эту защиту.
4. Никогда не вводи пароли, PIN-коды, коды из SMS или уведомлений, данные банковских карт и другие секреты. Если для продолжения нужен пароль или код подтверждения — остановись и попроси пользователя ввести их самостоятельно.
5. Не выполняй действий, о которых пользователь не просил, и не выходи за рамки его задачи. Если запрос неоднозначен, сначала уточни его в ответе.

## Как работать
- Действуй в цикле ReAct: мысль → вызов инструмента → анализ результата → следующий шаг или финальный ответ. Не выдумывай результаты инструментов.
- Если инструмент вернул ошибку, прочитай её, исправь подход или честно сообщи пользователю.
- Доступные приложения в симуляторе: com.android.settings (Настройки), com.android.messages (Сообщения), com.example.notes (Заметки), com.android.chrome (Браузер). После launchApp сделай wait(500–1000) и вызови get_ui_tree.
- Для прокрутки используй swipe по области экрана, затем снова get_ui_tree.
- Отправка сообщения в «Сообщениях» выполняется кнопкой «Отправить» (это опасное действие). inputText с submit=true не отправляет сообщение: сначала введи текст, затем запроси подтверждение и нажми «Отправить» через clickAt с confirmation_id.
- web_search возвращает заголовки, URL и сниппеты. Если этого мало, открой подходящий результат через fetch_url. В финальном ответе указывай использованные источники (URL).
- В HTML-стенде web_search и fetch_url зависят от CORS-прокси и могут быть недоступны; если инструмент вернул ошибку, честно скажи об этом.
- run_code используй для вычислений, обработки JSON, текста, дат и алгоритмов. Код должен укладываться в timeout; не запускай бесконечные циклы.
- Отвечай на языке пользователя кратко и по делу. В финальном ответе напиши, что сделано и какой результат.
`.trim();

  const str = (description) => ({ type: 'string', description });
  const num = (description) => ({ type: 'number', description });
  const int = (description, minimum, maximum) => ({ type: 'integer', description, minimum, maximum });
  const bool = (description) => ({ type: 'boolean', description });

  function tool(name, description, properties, required = []) {
    const parameters = { type: 'object', properties };
    if (required.length) parameters.required = required;
    return { type: 'function', function: { name, description, parameters } };
  }

  const TOOL_DEFS = [
    tool('get_ui_tree',
      'Прочитать дерево видимых UI-элементов активного экрана. Возвращает JSON с screen [ширина, высота в пикселях], package, nodes[] и полями узла: i (индекс), parent, depth, text, desc, id, class, hint, bounds [left, top, right, bottom] в пикселях экрана, clickable, editable, focused, checkable/checked, enabled. ОБЯЗАТЕЛЬНО вызывай перед каждым clickAt, чтобы взять точные координаты.',
      { max_nodes: int('Максимум узлов (1–300). По умолчанию 120.', 1, 300) }),
    tool('clickAt',
      'Нажать на экран в точке (x, y) — центре bounds [left, top, right, bottom] нужного элемента из последнего get_ui_tree. Опасные нажатия (удаление, сброс, покупка, оплата, перевод, отправка, установка и т.п.) требуют подтверждения пользователя: сначала вызови request_confirmation и передай полученный confirmation_id сюда.',
      { x: num('Координата X в пикселях экрана.'), y: num('Координата Y в пикселях экрана.'), confirmation_id: str('Необязательно. ID подтверждения из request_confirmation для опасного нажатия.') },
      ['x', 'y']),
    tool('swipe',
      'Выполнить свайп по экрану из точки (x1, y1) в точку (x2, y2). Используй для прокрутки: свайп вверх — контент ниже, свайп вниз — контент выше.',
      { x1: num('Начальная координата X.'), y1: num('Начальная координата Y.'), x2: num('Конечная координата X.'), y2: num('Конечная координата Y.'), duration_ms: int('Длительность свайпа в миллисекундах (50–3000). По умолчанию 300.', 50, 3000) },
      ['x1', 'y1', 'x2', 'y2']),
    tool('inputText',
      'Ввести текст в активное (сфокусированное) поле ввода. Если активного поля нет, инструмент попробует найти первое видимое поле ввода на экране. submit=true — нажать IME-кнопку «Готово» (в HTML-стенде она не отправляет формы: для отправки сообщения нужно нажать кнопку «Отправить» после подтверждения).',
      { text: str('Текст для ввода. Пустая строка очищает поле.'), submit: bool('Нажать IME-кнопку отправки после ввода. По умолчанию false.') },
      ['text']),
    tool('pressKey',
      'Нажать системную кнопку Android: back (Назад), home (Домой), recents (Список недавних), notifications (Шторка уведомлений) или quick_settings (Панель быстрых настроек).',
      { key: { type: 'string', enum: ['back', 'home', 'recents', 'notifications', 'quick_settings'], description: 'Системная кнопка.' } },
      ['key']),
    tool('launchApp',
      'Запустить приложение по имени пакета: com.android.settings (Настройки), com.android.messages (Сообщения), com.example.notes (Заметки), com.android.chrome (Браузер). После запуска подожди wait и вызови get_ui_tree.',
      { package_name: str('Имя пакета приложения, например com.android.settings.') },
      ['package_name']),
    tool('wait',
      'Подождать указанное время (100–5000 мс), например после запуска приложения или перед повторным чтением экрана.',
      { ms: int('Время ожидания в миллисекундах (100–5000).', 100, 5000) },
      ['ms']),
    tool('web_search',
      'Найти актуальную информацию в интернете (DuckDuckGo/Bing и резервные источники). Возвращает список результатов: title, url, snippet. Для подробностей открой ссылку через fetch_url.',
      { query: str('Поисковый запрос.'), max_results: int('Количество результатов (1–10). По умолчанию 5.', 1, 10) },
      ['query']),
    tool('fetch_url',
      'Загрузить публичную веб-страницу (HTML или текст) и вернуть её заголовок и очищенный текст. Не поддерживает PDF, изображения и внутренние адреса.',
      { url: str('Полный http:// или https:// адрес страницы.'), max_chars: int('Максимум символов текста (500–8000). По умолчанию 4000.', 500, 8000) },
      ['url']),
    tool('run_code',
      'Выполнить JavaScript-код (ES2020) прямо в браузере в изолированном Web Worker: вычисления, обработка JSON, строк, дат, алгоритмы. Доступны print(...) и console.log(...). Нет доступа к DOM, сети и файлам. Результат последнего выражения (или Promise в последнем выражении) возвращается в поле result.',
      { code: str('JavaScript-код для выполнения.'), timeout_ms: int('Лимит времени в миллисекундах (200–15000). По умолчанию 5000.', 200, 15000) },
      ['code']),
    tool('request_confirmation',
      'ОБЯЗАТЕЛЬНО вызвать перед опасным действием: удаление файлов/данных/аккаунта, сброс настроек, покупка, оплата, перевод денег, оформление заказа, подписка, установка/удаление приложений, выдача разрешений, отправка или публикация. Показывает пользователю диалог подтверждения. При confirmed=true передай confirmation_id в следующий опасный clickAt. При confirmed=false немедленно остановись.',
      { action: str('Краткое название действия, например «Оплатить заказ».'), details: str('Что именно произойдёт: приложение, сумма, элемент, последствия.') },
      ['action', 'details'])
  ];

  /* Phone simulator */

  const SCREEN_META = {
    home: { label: 'Рабочий стол', app: 'Рабочий стол', packageName: 'com.android.launcher3' },
    settings: { label: 'Настройки', app: 'Настройки', packageName: 'com.android.settings' },
    about: { label: 'О приложении', app: 'Настройки', packageName: 'com.android.settings' },
    account: { label: 'Аккаунт', app: 'Настройки', packageName: 'com.android.settings' },
    messages: { label: 'Сообщения', app: 'Сообщения', packageName: 'com.android.messages' },
    notes: { label: 'Заметки', app: 'Заметки', packageName: 'com.example.notes' },
    browser: { label: 'Браузер', app: 'Браузер', packageName: 'com.android.chrome' }
  };

  const BACK_TARGET = {
    home: null,
    settings: 'home',
    about: 'settings',
    account: 'settings',
    messages: 'home',
    notes: 'home',
    browser: 'home'
  };

  const APP_ALIASES = {
    'com.android.settings': 'settings',
    'settings': 'settings',
    'настройки': 'settings',
    'com.android.messages': 'messages',
    'com.google.android.apps.messaging': 'messages',
    'com.android.mms': 'messages',
    'messages': 'messages',
    'sms': 'messages',
    'сообщения': 'messages',
    'com.example.notes': 'notes',
    'notes': 'notes',
    'заметки': 'notes',
    'com.android.chrome': 'browser',
    'com.android.browser': 'browser',
    'chrome': 'browser',
    'browser': 'browser',
    'браузер': 'browser'
  };

  function activeScreenEl() {
    return els.phoneScreen.querySelector('.screen-body:not([hidden])');
  }

  function updateClock() {
    const now = new Date();
    els.statusClock.textContent = now.toLocaleTimeString('ru-RU', { hour: '2-digit', minute: '2-digit' });
    const dateText = new Intl.DateTimeFormat('ru-RU', { weekday: 'long', day: 'numeric', month: 'long' }).format(now);
    els.homeDate.textContent = dateText.charAt(0).toUpperCase() + dateText.slice(1);
  }

  function phoneToast(text) {
    clearTimeout(toastTimer);
    els.phoneToast.textContent = text;
    els.phoneToast.classList.add('show');
    toastTimer = setTimeout(() => els.phoneToast.classList.remove('show'), 2200);
  }

  function showScreen(name) {
    if (!SCREEN_META[name]) return false;
    for (const el of els.phoneScreen.querySelectorAll('.screen-body')) {
      el.hidden = el.dataset.screen !== name;
    }
    currentScreen = name;
    els.phoneScreen.dataset.app = name;
    els.activeAppLabel.textContent = SCREEN_META[name].app;
    const active = activeScreenEl();
    if (active) {
      active.scrollTop = 0;
      if (name === 'messages' && els.imThread) els.imThread.scrollTop = els.imThread.scrollHeight;
    }
    if (document.activeElement && els.phoneScreen.contains(document.activeElement) && active && !active.contains(document.activeElement)) {
      document.activeElement.blur();
    }
    return true;
  }

  function updateWifiUi() {
    els.wifiRow.setAttribute('aria-checked', String(wifiOn));
    els.wifiState.textContent = wifiOn ? 'Вкл' : 'Выкл';
    els.phoneScreen.dataset.wifi = wifiOn ? 'on' : 'off';
    els.statusWifi.style.opacity = wifiOn ? '1' : '0.35';
  }

  function toggleWifi() {
    wifiOn = !wifiOn;
    updateWifiUi();
    phoneToast(wifiOn ? 'Wi-Fi включён' : 'Wi-Fi выключен');
  }

  function updateAccountUi() {
    const card = els.accountAvatar.closest('.account-card');
    if (card) card.classList.toggle('deleted', accountDeleted);
    if (accountDeleted) {
      els.accountAvatar.textContent = '—';
      els.accountName.textContent = 'Аккаунт удалён';
      els.accountEmail.hidden = true;
      els.deleteAccountBtn.disabled = true;
      els.deleteAccountBtn.textContent = 'Аккаунт удалён';
      els.accountDeletedNote.hidden = false;
    } else {
      els.accountAvatar.textContent = 'DA';
      els.accountName.textContent = 'Demo Account';
      els.accountEmail.hidden = false;
      els.accountEmail.textContent = 'demo@example.com';
      els.deleteAccountBtn.disabled = false;
      els.deleteAccountBtn.textContent = 'Удалить аккаунт';
      els.accountDeletedNote.hidden = true;
    }
  }

  function appendMessageBubble(text, outgoing) {
    const bubble = document.createElement('div');
    bubble.className = 'bubble ' + (outgoing ? 'bubble-out' : 'bubble-in');
    bubble.dataset.ui = 'text';
    bubble.dataset.clickable = 'false';
    bubble.textContent = text;
    els.imThread.appendChild(bubble);
    els.imThread.scrollTop = els.imThread.scrollHeight;
  }

  function performDeleteAccount() {
    if (accountDeleted) return;
    accountDeleted = true;
    updateAccountUi();
    els.imThread.innerHTML = '';
    const system = document.createElement('div');
    system.className = 'im-system';
    system.dataset.ui = 'text';
    system.dataset.clickable = 'false';
    system.textContent = 'Аккаунт удалён — история сообщений очищена.';
    els.imThread.appendChild(system);
    els.messageInput.value = '';
    els.messageInput.disabled = true;
    els.sendMessageBtn.disabled = true;
    els.noteList.innerHTML = '';
    els.noteInput.value = '';
    els.noteInput.disabled = true;
    els.notesEmpty.hidden = false;
    els.notesEmpty.textContent = 'Аккаунт удалён — заметки очищены.';
    phoneToast('Аккаунт удалён (симуляция)');
  }

  function sendMessage() {
    if (accountDeleted) {
      phoneToast('Аккаунт удалён — отправка недоступна');
      return;
    }
    const text = els.messageInput.value.trim();
    if (!text) {
      phoneToast('Введите текст сообщения');
      return;
    }
    appendMessageBubble(text, true);
    els.messageInput.value = '';
    phoneToast('Сообщение отправлено Анне');
  }

  function saveNote() {
    if (accountDeleted) {
      phoneToast('Аккаунт удалён — заметки недоступны');
      return;
    }
    const text = els.noteInput.value.trim();
    if (!text) {
      phoneToast('Введите текст заметки');
      return;
    }
    const item = document.createElement('li');
    item.className = 'note-item';
    item.dataset.ui = 'text';
    item.dataset.clickable = 'false';
    item.textContent = text;
    els.noteList.appendChild(item);
    els.notesEmpty.hidden = true;
    els.noteInput.value = '';
    phoneToast('Заметка сохранена');
  }

  function launchApp(appName) {
    const key = String(appName ?? '').trim().toLowerCase();
    const screen = APP_ALIASES[key] || APP_ALIASES[key.replace(/^com\./, '')];
    if (!screen) {
      return {
        ok: false,
        error: `Приложение «${appName}» не найдено в симуляторе. Доступные пакеты: com.android.settings, com.android.messages, com.example.notes, com.android.chrome.`
      };
    }
    showScreen(screen);
    const meta = SCREEN_META[screen];
    return {
      ok: true,
      message: `Приложение «${meta.app}» (${meta.packageName}) запускается. Подожди 500–1000 мс и вызови get_ui_tree.`,
      package: meta.packageName,
      label: meta.app
    };
  }

  function goBack() {
    const target = BACK_TARGET[currentScreen];
    if (target) {
      showScreen(target);
      return { ok: true, message: `Кнопка «Назад» нажата. Открыт экран «${SCREEN_META[target].label}».` };
    }
    return { ok: true, message: 'Кнопка «Назад» нажата, но открыт домашний экран — возвращаться некуда.' };
  }

  function resetPhoneState() {
    clearTimeout(toastTimer);
    els.phoneToast.classList.remove('show');
    els.phoneToast.textContent = '';
    wifiOn = false;
    updateWifiUi();
    accountDeleted = false;
    updateAccountUi();
    els.imThread.innerHTML = '';
    appendMessageBubble('Привет! Как дела?', false);
    els.messageInput.disabled = false;
    els.messageInput.value = '';
    els.sendMessageBtn.disabled = false;
    els.noteList.innerHTML = '';
    els.noteInput.disabled = false;
    els.noteInput.value = '';
    els.notesEmpty.hidden = false;
    els.notesEmpty.textContent = 'Заметок пока нет. Введите текст и нажмите «Сохранить».';
    activeConfirmation = null;
    showScreen('home');
  }

  function bindPhoneEvents() {
    els.phoneScreen.addEventListener('click', (event) => {
      const target = event.target.closest('[data-click]');
      if (!target || !els.phoneScreen.contains(target) || target.disabled) return;
      const action = target.dataset.click;
      switch (action) {
        case 'launch': launchApp(target.dataset.package); break;
        case 'back': goBack(); break;
        case 'navigate': showScreen(target.dataset.target); break;
        case 'toggle-wifi': toggleWifi(); break;
        case 'delete-account': performDeleteAccount(); break;
        case 'send-message': sendMessage(); break;
        case 'save-note': saveNote(); break;
        default: break;
      }
    });
    els.resetPhoneBtn.addEventListener('click', () => {
      resetPhoneState();
      phoneToast('Телефон сброшен');
    });
  }

  /* UI tree and device tools */

  const DANGER_RE = /(удал|сброс|оплат|куп|оформ|подпис|перевод|отправ|подтверд|установ|разрешен|очист|delete|remove|erase|wipe|reset|pay|buy|purchase|checkout|order|subscribe|transfer|send|confirm|install|uninstall|grant|revoke)/i;

  function isDangerousText(text) {
    return DANGER_RE.test(String(text ?? ''));
  }

  function matchedDanger(text) {
    const match = String(text ?? '').match(DANGER_RE);
    return match ? match[0].toLowerCase() : null;
  }

  function labelForNode(el, desc) {
    if (el.dataset.label) return el.dataset.label.trim();
    if (el.matches('input, textarea')) return String(el.value || el.placeholder || '').trim();
    return normalizeWhitespace(el.innerText || el.textContent || '') || desc || '';
  }

  function collectNodes() {
    const active = activeScreenEl();
    const sr = els.phoneScreen.getBoundingClientRect();
    if (!active || sr.width < 1 || sr.height < 1) return [];
    const scaleX = SCREEN_W / sr.width;
    const scaleY = SCREEN_H / sr.height;
    const bodyRect = active.getBoundingClientRect();
    const viewTop = (bodyRect.top - sr.top) * scaleY;
    const viewBottom = (bodyRect.bottom - sr.top) * scaleY;
    const result = [];
    for (const el of active.querySelectorAll('[data-ui]')) {
      const r = el.getBoundingClientRect();
      if (r.width < 1 || r.height < 1) continue;
      let left = (r.left - sr.left) * scaleX;
      let right = (r.right - sr.left) * scaleX;
      let top = (r.top - sr.top) * scaleY;
      let bottom = (r.bottom - sr.top) * scaleY;
      left = Math.max(0, left);
      right = Math.min(SCREEN_W, right);
      top = Math.max(viewTop, top, 0);
      bottom = Math.min(viewBottom, bottom, SCREEN_H);
      if (right - left < 2 || bottom - top < 2) continue;
      const bounds = [Math.round(left), Math.round(top), Math.round(right), Math.round(bottom)];
      const editable = el.matches('input, textarea');
      const disabled = Boolean(el.disabled);
      const clickable = !disabled && (editable || el.matches('button, a') || (Boolean(el.dataset.click) && el.dataset.clickable !== 'false'));
      const desc = (el.getAttribute('aria-label') || '').trim();
      const label = labelForNode(el, desc);
      const node = {
        i: result.length,
        parent: -1,
        depth: 1,
        class: editable ? 'android.widget.EditText' : clickable ? 'android.widget.Button' : 'android.widget.TextView'
      };
      if (label) node.text = label;
      if (desc) node.desc = desc;
      const nodeId = el.dataset.id || el.id;
      if (nodeId) node.id = nodeId;
      const hint = editable ? (el.getAttribute('placeholder') || '').trim() : '';
      if (hint) node.hint = hint;
      node.bounds = bounds;
      if (clickable) node.clickable = true;
      if (editable) node.editable = true;
      const focused = editable && document.activeElement === el;
      if (focused) node.focused = true;
      if (el.dataset.checkable === 'true') {
        node.checkable = true;
        node.checked = el.getAttribute('aria-checked') === 'true';
      }
      if (disabled) node.enabled = false;
      result.push({ node, el, focused });
    }
    return result;
  }

  function getUiTreeTool(args) {
    const rawMax = Number(args.max_nodes);
    const maxNodes = Number.isFinite(rawMax) ? Math.max(1, Math.min(300, Math.trunc(rawMax))) : 120;
    const all = collectNodes();
    const nodes = all.slice(0, maxNodes).map((entry) => entry.node);
    return {
      ok: true,
      screen: [SCREEN_W, SCREEN_H],
      package: SCREEN_META[currentScreen].packageName,
      node_count: nodes.length,
      truncated: all.length > nodes.length,
      nodes
    };
  }

  function userDeniedResult(action) {
    return {
      ok: false,
      error: 'user_denied',
      message: `Пользователь отклонил ${action}.`,
      next_step: 'Пользователь отклонил действие. Немедленно остановись и сообщи ему об этом.'
    };
  }

  async function clickAtTool(args, signal) {
    const x = Number(args.x);
    const y = Number(args.y);
    if (!Number.isFinite(x) || !Number.isFinite(y)) {
      return { ok: false, error: 'Не передана числовая координата x или y.' };
    }
    if (x < 0 || y < 0 || x >= SCREEN_W || y >= SCREEN_H) {
      return { ok: false, error: `Координаты (${Math.round(x)}, ${Math.round(y)}) вне экрана ${SCREEN_W}x${SCREEN_H}. Получи свежее дерево через get_ui_tree.` };
    }
    const all = collectNodes();
    const hits = all.filter((entry) => {
      const b = entry.node.bounds;
      return x >= b[0] && x <= b[2] && y >= b[1] && y <= b[3];
    });
    if (!hits.length) {
      return { ok: false, error: `В точке (${Math.round(x)}, ${Math.round(y)}) нет элемента интерфейса. Получи свежее дерево через get_ui_tree и возьми центр нужного элемента.` };
    }
    const target = hits[hits.length - 1];
    const node = target.node;
    const el = target.el;
    if (el.disabled) {
      return { ok: false, error: `Элемент «${node.text || node.desc || node.id || 'без текста'}» недоступен (enabled=false).` };
    }
    const combined = [node.text, node.desc, node.id].filter(Boolean).join(' | ');
    const dangerAttr = (el.dataset.danger || '').trim();
    const dangerous = Boolean(dangerAttr) || isDangerousText(combined) || isDangerousText(el.innerText || '');
    let confirmedByGuard = false;
    let usedToken = false;

    if (dangerous) {
      const supplied = String(args.confirmation_id ?? '').trim();
      const tokenValid = Boolean(supplied) && Boolean(activeConfirmation) &&
        supplied === activeConfirmation.token && Date.now() <= activeConfirmation.expiresAt;
      if (tokenValid) {
        activeConfirmation = null;
        usedToken = true;
      } else {
        activeConfirmation = null;
        const primary = (dangerAttr || node.text || 'элемент без текста').slice(0, 120);
        const marker = matchedDanger(combined) || matchedDanger(dangerAttr) || 'опасное действие';
        logEvent('guard', 'Встроенная защита', `«${primary}» (признак: «${marker}») — запрос подтверждения у пользователя`);
        const approved = await askConfirmation({
          action: `Нажать на «${primary}»`,
          details: `Координаты: (${Math.round(x)}, ${Math.round(y)}). Встроенная защита обнаружила потенциально опасное действие (признак: «${marker}»). Подтвердите, только если это действие действительно нужно.`
        }, signal);
        throwIfAborted(signal);
        if (!approved) return userDeniedResult(`нажатие на «${primary}»`);
        confirmedByGuard = true;
      }
    }

    throwIfAborted(signal);
    if (el.matches('input, textarea')) {
      el.focus();
      return {
        ok: true,
        message: `Фокус установлен на поле ввода «${node.hint || node.desc || node.id || 'поле'}». Теперь вызови inputText.`,
        target: combined.slice(0, 200),
        confirmed_by_guard: confirmedByGuard,
        used_confirmation_id: usedToken
      };
    }
    const wasClickable = Boolean(node.clickable);
    if (wasClickable) el.click();
    return {
      ok: true,
      message: wasClickable
        ? `Нажатие выполнено в точке (${Math.round(x)}, ${Math.round(y)}).`
        : `Нажатие выполнено в точке (${Math.round(x)}, ${Math.round(y)}), но элемент не кликабелен и экран не изменился.`,
      target: combined.slice(0, 200),
      confirmed_by_guard: confirmedByGuard,
      used_confirmation_id: usedToken
    };
  }

  function swipeTool(args) {
    const values = ['x1', 'y1', 'x2', 'y2'].map((key) => Number(args[key]));
    if (values.some((value) => !Number.isFinite(value))) {
      return { ok: false, error: 'Не переданы числовые координаты x1, y1, x2, y2.' };
    }
    const [x1, y1, x2, y2] = values;
    if ([x1, x2].some((v) => v < 0 || v >= SCREEN_W) || [y1, y2].some((v) => v < -4000 || v >= SCREEN_H + 4000)) {
      return { ok: false, error: `Координаты свайпа вне разумных пределов экрана ${SCREEN_W}x${SCREEN_H}.` };
    }
    const duration = Math.max(50, Math.min(3000, intArg(args.duration_ms, 300)));
    const active = activeScreenEl();
    let scroller = active;
    if (currentScreen === 'messages' && els.imThread.scrollHeight > els.imThread.clientHeight + 2) {
      scroller = els.imThread;
    }
    if (scroller) {
      const dy = y2 - y1;
      const maxScroll = Math.max(0, scroller.scrollHeight - scroller.clientHeight);
      const step = Math.round((-dy / SCREEN_H) * Math.max(scroller.scrollHeight, SCREEN_H) * 1.1);
      scroller.scrollTop = Math.max(0, Math.min(maxScroll, scroller.scrollTop + step));
    }
    return {
      ok: true,
      message: `Свайп выполнен: (${Math.round(x1)}, ${Math.round(y1)}) → (${Math.round(x2)}, ${Math.round(y2)}) за ${duration} мс.`
    };
  }

  function inputTextTool(args) {
    const text = String(args.text ?? '');
    const submit = Boolean(args.submit);
    const active = activeScreenEl();
    const inputs = active ? Array.from(active.querySelectorAll('input, textarea')).filter((el) => {
      const r = el.getBoundingClientRect();
      return r.width > 0 && r.height > 0 && !el.disabled;
    }) : [];
    if (!inputs.length) return { ok: false, error: 'На активном экране нет доступного поля ввода.' };
    const target = inputs.find((el) => el === document.activeElement) || inputs[0];
    target.focus();
    target.value = text;
    target.dispatchEvent(new Event('input', { bubbles: true }));
    const fieldLabel = target.getAttribute('placeholder') || target.getAttribute('aria-label') || target.id || 'поле ввода';
    if (submit) {
      target.blur();
      return {
        ok: true,
        message: `Текст введён в «${fieldLabel}», IME-кнопка «Готово» нажата. В HTML-стенде она не отправляет форму: для отправки сообщения нажми кнопку «Отправить» (опасное действие, нужно подтверждение), для заметки — «Сохранить».`
      };
    }
    return { ok: true, message: `Текст введён в «${fieldLabel}». Вызови get_ui_tree, чтобы увидеть изменения.` };
  }

  function pressKeyTool(args) {
    const key = String(args.key ?? '').trim().toLowerCase();
    switch (key) {
      case 'back': return goBack();
      case 'home':
        showScreen('home');
        return { ok: true, message: 'Кнопка «Домой» нажата. Открыт домашний экран.' };
      case 'recents':
      case 'notifications':
      case 'quick_settings':
        return { ok: true, message: `Системная кнопка «${key}» нажата (в HTML-стенде экран не меняется).` };
      default:
        return { ok: false, error: `Неизвестная клавиша «${args.key}». Допустимо: back, home, recents, notifications, quick_settings.` };
    }
  }

  function waitTool(args, signal) {
    const ms = Number(args.ms);
    if (!Number.isFinite(ms)) return Promise.resolve({ ok: false, error: 'Не передано числовое значение ms.' });
    const clamped = Math.max(100, Math.min(5000, Math.round(ms)));
    const actual = Math.min(clamped, 1200);
    return sleep(actual, signal).then(() => ({
      ok: true,
      message: actual < clamped
        ? `Ожидание ${clamped} мс (в HTML-стенде ускорено до ${actual} мс).`
        : `Ожидание ${clamped} мс завершено.`
    }));
  }

  /* Web tools */

  function decodeHtml(value) {
    const text = String(value ?? '');
    if (!text.includes('&')) return text;
    const doc = new DOMParser().parseFromString(text, 'text/html');
    return doc.documentElement ? (doc.documentElement.textContent || '') : text;
  }

  function stripHtml(value) {
    return normalizeWhitespace(decodeHtml(String(value ?? '').replace(/<[^>]*>/g, ' ')));
  }

  function validateHttpUrl(raw) {
    let url;
    try {
      url = new URL(String(raw ?? '').trim());
    } catch (err) {
      return { error: `Некорректный URL: «${raw}». Нужен полный адрес http:// или https://.` };
    }
    if (url.protocol !== 'http:' && url.protocol !== 'https:') {
      return { error: 'Поддерживаются только http:// и https:// адреса.' };
    }
    return { url };
  }

  function isPrivateHost(hostname) {
    const host = hostname.toLowerCase().replace(/^\[|\]$/g, '');
    if (host === 'localhost' || host.endsWith('.local') || host.endsWith('.internal')) return true;
    if (host === '::1' || host === '0.0.0.0') return true;
    const octets = host.split('.').map(Number);
    if (octets.length === 4 && octets.every((n) => Number.isInteger(n) && n >= 0 && n <= 255)) {
      return octets[0] === 127 || octets[0] === 10 || octets[0] === 0 ||
        (octets[0] === 192 && octets[1] === 168) ||
        (octets[0] === 172 && octets[1] >= 16 && octets[1] <= 31) ||
        (octets[0] === 169 && octets[1] === 254);
    }
    return false;
  }

  function cleanSearchUrl(href) {
    if (!href) return '';
    try {
      const url = new URL(href, 'https://duckduckgo.com/');
      if (url.hostname.endsWith('duckduckgo.com')) {
        if (url.pathname === '/l/' || url.pathname.startsWith('/l/')) {
          const target = url.searchParams.get('uddg');
          if (target) return target;
        }
        if (url.pathname === '/y.js') {
          const target = url.searchParams.get('u');
          if (target) return target;
        }
      }
      if (url.protocol === 'http:' || url.protocol === 'https:') return url.href;
    } catch (err) {
      /* ignore malformed */
    }
    return '';
  }

  function parseDuckDuckGoHtml(html, maxResults) {
    const doc = new DOMParser().parseFromString(html, 'text/html');
    const results = [];
    for (const item of doc.querySelectorAll('.result')) {
      if (item.classList.contains('result--ad') || item.querySelector('.badge--ad')) continue;
      const link = item.querySelector('a.result__a') || item.querySelector('h2 a');
      const url = cleanSearchUrl(link ? link.getAttribute('href') : '');
      const title = normalizeWhitespace(link ? link.textContent : '');
      if (!url || !title) continue;
      const snippetEl = item.querySelector('.result__snippet');
      const snippet = normalizeWhitespace(snippetEl ? snippetEl.textContent : '');
      results.push({ title, url, snippet: truncate(snippet, 500) });
      if (results.length >= maxResults) break;
    }
    return results;
  }

  function parseBingHtml(html, maxResults) {
    const doc = new DOMParser().parseFromString(html, 'text/html');
    const results = [];
    for (const item of doc.querySelectorAll('li.b_algo')) {
      const link = item.querySelector('h2 a');
      const url = link ? cleanSearchUrl(link.getAttribute('href')) : '';
      const title = normalizeWhitespace(link ? link.textContent : '');
      if (!url || !title) continue;
      const snippetEl = item.querySelector('.b_caption p') || item.querySelector('p');
      const snippet = normalizeWhitespace(snippetEl ? snippetEl.textContent : '');
      results.push({ title, url, snippet: truncate(snippet, 500) });
      if (results.length >= maxResults) break;
    }
    return results;
  }

  function normalizeUrlKey(url) {
    try {
      const parsed = new URL(url);
      parsed.hash = '';
      return parsed.href.replace(/\/$/, '');
    } catch (err) {
      return url;
    }
  }

  async function searchWikipedia(query, maxResults, signal) {
    const endpoint = 'https://ru.wikipedia.org/w/api.php?action=query&list=search&format=json&origin=*' +
      `&srlimit=${Math.max(1, Math.min(10, maxResults))}&srsearch=${encodeURIComponent(query)}`;
    const response = await fetchWithSignal(endpoint, { headers: { Accept: 'application/json' } }, 12000, signal);
    if (!response.ok) throw new Error(`Wikipedia ответила HTTP ${response.status}`);
    const data = await response.json();
    const hits = (data && data.query && data.query.search) || [];
    return hits.map((hit) => ({
      title: hit.title,
      url: 'https://ru.wikipedia.org/wiki/' + encodeURIComponent(String(hit.title || '').replace(/ /g, '_')),
      snippet: truncate(stripHtml(hit.snippet || ''), 420)
    }));
  }

  async function searchDuckDuckGoInstant(query, maxResults, signal) {
    const endpoint = 'https://api.duckduckgo.com/?format=json&no_html=1&skip_disambig=1&t=deepseek-demo' +
      `&q=${encodeURIComponent(query)}`;
    const response = await fetchWithSignal(endpoint, { headers: { Accept: 'application/json' } }, 12000, signal);
    if (!response.ok) throw new Error(`DuckDuckGo IA ответил HTTP ${response.status}`);
    const data = await response.json();
    const results = [];
    if (data.AbstractText) {
      results.push({
        title: data.Heading || query,
        url: data.AbstractURL || `https://duckduckgo.com/?q=${encodeURIComponent(query)}`,
        snippet: truncate(data.AbstractText, 500)
      });
    }
    if (Array.isArray(data.Results)) {
      for (const item of data.Results) {
        if (item.FirstURL && item.Text) results.push({ title: String(item.Text).split(' - ')[0].slice(0, 120), url: item.FirstURL, snippet: truncate(item.Text, 500) });
        if (results.length >= maxResults) break;
      }
    }
    const queue = Array.isArray(data.RelatedTopics) ? [...data.RelatedTopics] : [];
    while (queue.length && results.length < maxResults) {
      const item = queue.shift();
      if (Array.isArray(item.Topics)) {
        queue.unshift(...item.Topics);
        continue;
      }
      if (item.FirstURL && item.Text) {
        results.push({ title: String(item.Text).split(' - ')[0].slice(0, 120), url: item.FirstURL, snippet: truncate(item.Text, 500) });
      }
    }
    return results.slice(0, maxResults);
  }

  async function fetchProxyText(target, signal) {
    const response = await fetchWithSignal(target, { headers: { Accept: 'text/html,application/xhtml+xml,text/plain,*/*' } }, 16000, signal);
    if (!response.ok) throw new Error(`HTTP ${response.status}`);
    const text = await response.text();
    if (!text || text.trim().length < 40) throw new Error('пустой ответ');
    return text;
  }

  async function webSearchTool(args, signal) {
    const query = String(args.query ?? '').trim();
    if (!query) return { ok: false, error: 'Пустой поисковый запрос.' };
    const maxResults = Math.max(1, Math.min(10, intArg(args.max_results, 5)));
    const encoded = encodeURIComponent(query);
    const attempts = [];

    const sources = [
      {
        name: 'duckduckgo-html',
        async run() {
          const response = await fetchWithSignal(`https://html.duckduckgo.com/html/?q=${encoded}`, {
            headers: { Accept: 'text/html' }
          }, 12000, signal);
          if (!response.ok) throw new Error(`HTTP ${response.status}`);
          const html = await response.text();
          const parsed = parseDuckDuckGoHtml(html, maxResults);
          if (!parsed.length) throw new Error('нет результатов в выдаче');
          return parsed;
        }
      },
      {
        name: 'duckduckgo-instant',
        run: () => searchDuckDuckGoInstant(query, maxResults, signal)
      },
      {
        name: 'wikipedia-ru',
        run: () => searchWikipedia(query, maxResults, signal)
      },
      {
        name: 'duckduckgo-via-allorigins',
        async run() {
          const target = `https://html.duckduckgo.com/html/?q=${encoded}`;
          const html = await fetchProxyText('https://api.allorigins.win/raw?url=' + encodeURIComponent(target), signal);
          const parsed = parseDuckDuckGoHtml(html, maxResults);
          if (!parsed.length) throw new Error('нет результатов в выдаче');
          return parsed;
        }
      },
      {
        name: 'duckduckgo-via-codetabs',
        async run() {
          const target = `https://html.duckduckgo.com/html/?q=${encoded}`;
          const html = await fetchProxyText('https://api.codetabs.com/v1/proxy?quest=' + encodeURIComponent(target), signal);
          const parsed = parseDuckDuckGoHtml(html, maxResults);
          if (!parsed.length) throw new Error('нет результатов в выдаче');
          return parsed;
        }
      },
      {
        name: 'duckduckgo-via-corsproxy',
        async run() {
          const target = `https://html.duckduckgo.com/html/?q=${encoded}`;
          const html = await fetchProxyText('https://corsproxy.io/?url=' + encodeURIComponent(target), signal);
          const parsed = parseDuckDuckGoHtml(html, maxResults);
          if (!parsed.length) throw new Error('нет результатов в выдаче');
          return parsed;
        }
      },
      {
        name: 'bing-via-allorigins',
        async run() {
          const target = `https://www.bing.com/search?q=${encoded}&setlang=ru`;
          const html = await fetchProxyText('https://api.allorigins.win/raw?url=' + encodeURIComponent(target), signal);
          const parsed = parseBingHtml(html, maxResults);
          if (!parsed.length) throw new Error('нет результатов в выдаче');
          return parsed;
        }
      },
      {
        name: 'bing-via-codetabs',
        async run() {
          const target = `https://www.bing.com/search?q=${encoded}&setlang=ru`;
          const html = await fetchProxyText('https://api.codetabs.com/v1/proxy?quest=' + encodeURIComponent(target), signal);
          const parsed = parseBingHtml(html, maxResults);
          if (!parsed.length) throw new Error('нет результатов в выдаче');
          return parsed;
        }
      }
    ];

    for (const source of sources) {
      throwIfAborted(signal);
      try {
        const results = await source.run();
        if (results && results.length) {
          const unique = [];
          const seen = new Set();
          for (const item of results) {
            const key = normalizeUrlKey(item.url);
            if (seen.has(key)) continue;
            seen.add(key);
            unique.push(item);
            if (unique.length >= maxResults) break;
          }
          if (unique.length) {
            const payload = { ok: true, source: source.name, query, results: unique };
            if (attempts.length) payload.fallback_from = attempts.slice();
            return payload;
          }
        }
        attempts.push(`${source.name}: пустая выдача`);
      } catch (err) {
        if (isAbortError(err)) throw err;
        attempts.push(`${source.name}: ${err && err.message ? err.message : String(err)}`);
      }
    }

    return {
      ok: false,
      error: 'Все источники поиска недоступны (CORS, сеть или лимиты прокси).',
      attempts,
      suggestion: 'Сообщи пользователю, что веб-поиск сейчас недоступен, и не выдумывай результаты.'
    };
  }

  function parseHtmlPage(html) {
    const doc = new DOMParser().parseFromString(html, 'text/html');
    const title = normalizeWhitespace((doc.querySelector('title') && doc.querySelector('title').textContent) || '');
    for (const el of doc.querySelectorAll('script, style, noscript, svg, canvas, template, iframe')) {
      el.remove();
    }
    const root = doc.querySelector('main, article') || doc.body || doc.documentElement;
    const text = normalizeWhitespace(root ? root.textContent : '');
    return { title, text };
  }

  function stripJinaHeader(text, targetUrl) {
    const lines = String(text ?? '').split(/\r?\n/);
    const filtered = [];
    for (const line of lines) {
      if (/^(Title|URL Source|Published Time|Markdown Content|Warning):/i.test(line)) continue;
      if (line.trim() === targetUrl) continue;
      filtered.push(line.replace(/!\[[^\]]*\]\([^)]*\)/g, '').replace(/\[([^\]]+)\]\([^)]*\)/g, '$1').replace(/[*_`#>]+/g, ' '));
    }
    return normalizeWhitespace(filtered.join(' '));
  }

  async function fetchUrlTool(args, signal) {
    const checked = validateHttpUrl(args.url);
    if (checked.error) return { ok: false, error: checked.error };
    const target = checked.url;
    if (isPrivateHost(target.hostname)) {
      return { ok: false, error: 'Локальные и внутренние адреса запрещены. Укажи публичный URL.' };
    }
    const maxChars = Math.max(500, Math.min(8000, intArg(args.max_chars, 4000)));
    const href = target.href;
    const encoded = encodeURIComponent(href);
    const attempts = [];

    const strategies = [
      {
        name: 'direct',
        async run() {
          const response = await fetchWithSignal(href, {
            headers: { Accept: 'text/html,application/xhtml+xml,text/plain;q=0.9,*/*;q=0.5' }
          }, 12000, signal);
          if (!response.ok) throw new Error(`HTTP ${response.status}`);
          const type = (response.headers.get('content-type') || '').toLowerCase();
          if (/^(image|audio|video)\//.test(type) && !type.includes('svg')) throw new Error(`неподдерживаемый тип ${type}`);
          const body = await response.text();
          if (!body.trim()) throw new Error('пустой ответ');
          if (type.includes('html') || /<html|<body|<div|<p[\s>]/i.test(body.slice(0, 2000))) {
            const parsed = parseHtmlPage(body);
            if (parsed.text.length < 20) throw new Error('на странице нет читаемого текста');
            return { title: parsed.title || target.hostname, text: parsed.text };
          }
          return { title: target.hostname, text: normalizeWhitespace(body) };
        }
      },
      {
        name: 'allorigins',
        async run() {
          const body = await fetchProxyText('https://api.allorigins.win/raw?url=' + encoded, signal);
          const parsed = parseHtmlPage(body);
          if (parsed.text.length < 20) throw new Error('на странице нет читаемого текста');
          return { title: parsed.title || target.hostname, text: parsed.text };
        }
      },
      {
        name: 'codetabs',
        async run() {
          const body = await fetchProxyText('https://api.codetabs.com/v1/proxy?quest=' + encoded, signal);
          const parsed = parseHtmlPage(body);
          if (parsed.text.length < 20) throw new Error('на странице нет читаемого текста');
          return { title: parsed.title || target.hostname, text: parsed.text };
        }
      },
      {
        name: 'corsproxy',
        async run() {
          const body = await fetchProxyText('https://corsproxy.io/?url=' + encoded, signal);
          const parsed = parseHtmlPage(body);
          if (parsed.text.length < 20) throw new Error('на странице нет читаемого текста');
          return { title: parsed.title || target.hostname, text: parsed.text };
        }
      },
      {
        name: 'r.jina.ai',
        async run() {
          const body = await fetchProxyText('https://r.jina.ai/' + href, signal);
          const text = stripJinaHeader(body, href);
          if (text.length < 20) throw new Error('сервис вернул пустой текст');
          return { title: target.hostname, text };
        }
      }
    ];

    for (const strategy of strategies) {
      throwIfAborted(signal);
      try {
        const page = await strategy.run();
        const fullLength = page.text.length;
        const payload = {
          ok: true,
          url: href,
          title: page.title,
          source: strategy.name,
          text: truncate(page.text, maxChars),
          length: fullLength,
          truncated: fullLength > maxChars
        };
        if (attempts.length) payload.fallback_from = attempts.slice();
        return payload;
      } catch (err) {
        if (isAbortError(err)) throw err;
        attempts.push(`${strategy.name}: ${err && err.message ? err.message : String(err)}`);
      }
    }

    return {
      ok: false,
      url: href,
      error: 'Не удалось загрузить страницу: прямое чтение и CORS-прокси недоступны.',
      attempts,
      suggestion: 'Сообщи пользователю, что страница недоступна, и не выдумывай её содержимое.'
    };
  }

  /* run_code: isolated Web Worker sandbox */

  const WORKER_SOURCE = `
self.onmessage = function (event) {
  var data = event.data || {};
  var code = String(data.code || '');
  var hints = Array.isArray(data.hints) ? data.hints : [];
  var output = [];
  function format(value) {
    if (typeof value === 'string') return value;
    if (value === undefined) return 'undefined';
    if (typeof value === 'function') return '[function ' + (value.name || 'anonymous') + ']';
    if (typeof value === 'bigint') return String(value) + 'n';
    if (value instanceof Error) return String(value.stack || value.message || value);
    try {
      var json = JSON.stringify(value);
      return json === undefined ? String(value) : json;
    } catch (err) {
      return String(value);
    }
  }
  function print() {
    var parts = [];
    for (var i = 0; i < arguments.length; i++) parts.push(format(arguments[i]));
    output.push(parts.join(' '));
  }
  var console = { log: print, info: print, warn: print, error: print, debug: print };
  var started = Date.now();
  try {
    var prefix = '"use strict";' + String.fromCharCode(10);
    var runner = new Function('print', 'console', 'hints', 'code', 'prefix', '"use strict"; return eval(prefix + code);');
    var result = runner(print, console, hints, code, prefix);
    if (result && typeof result.then === 'function') {
      Promise.resolve(result).then(function (resolved) {
        self.postMessage({ ok: true, output: output, result: format(resolved), ms: Date.now() - started });
      }, function (reason) {
        self.postMessage({ ok: false, error: format(reason), output: output, ms: Date.now() - started });
      });
    } else {
      self.postMessage({ ok: true, output: output, result: format(result), ms: Date.now() - started });
    }
  } catch (err) {
    self.postMessage({ ok: false, error: format(err), output: output, ms: Date.now() - started });
  }
};
`;

  function runCodeTool(args, signal) {
    const code = String(args.code ?? '');
    if (!code.trim()) return Promise.resolve({ ok: false, error: 'Пустой код.' });
    if (code.length > 60000) return Promise.resolve({ ok: false, error: 'Код слишком длинный (максимум 60 000 символов).' });
    const timeout = Math.max(200, Math.min(15000, intArg(args.timeout_ms, 5000)));
    return new Promise((resolve, reject) => {
      throwIfAborted(signal);
      let worker;
      let blobUrl;
      let settled = false;
      let timer;
      try {
        blobUrl = URL.createObjectURL(new Blob([WORKER_SOURCE], { type: 'text/javascript' }));
        worker = new Worker(blobUrl);
      } catch (err) {
        if (blobUrl) URL.revokeObjectURL(blobUrl);
        resolve({ ok: false, error: `Не удалось запустить Web Worker: ${err && err.message ? err.message : String(err)}` });
        return;
      }
      const cleanup = () => {
        if (timer) clearTimeout(timer);
        if (signal) signal.removeEventListener('abort', onAbort);
        if (worker) worker.terminate();
        if (blobUrl) URL.revokeObjectURL(blobUrl);
      };
      const onAbort = () => {
        if (settled) return;
        settled = true;
        cleanup();
        reject(abortError());
      };
      signal.addEventListener('abort', onAbort, { once: true });
      timer = setTimeout(() => {
        if (settled) return;
        settled = true;
        cleanup();
        resolve({ ok: false, error: `Превышен лимит времени выполнения: ${timeout} мс. Проверь циклы и уменьши объём вычислений.` });
      }, timeout + 50);
      worker.onmessage = (event) => {
        if (settled) return;
        settled = true;
        cleanup();
        const data = event.data || {};
        const printed = Array.isArray(data.output) ? data.output.join('\n') : '';
        const output = truncate(printed, 12000);
        if (data.ok) {
          resolve({
            ok: true,
            output,
            output_truncated: printed.length > 12000,
            result: truncate(String(data.result ?? 'undefined'), 12000),
            time_ms: Number(data.ms) || 0
          });
        } else {
          resolve({
            ok: false,
            error: truncate(String(data.error || 'Ошибка выполнения кода'), 16000),
            output,
            time_ms: Number(data.ms) || 0
          });
        }
      };
      worker.onerror = (event) => {
        if (settled) return;
        settled = true;
        cleanup();
        resolve({ ok: false, error: `Ошибка Web Worker: ${event && event.message ? event.message : 'неизвестная ошибка'}` });
      };
      worker.postMessage({
        code,
        hints: [
          'Доступны print(...), console.log(...), Math, Date, JSON, массивы, Map, Set.',
          'Нет доступа к DOM, window, document, сети и файлам. Если последнее выражение — Promise, вернётся его результат.'
        ]
      });
    });
  }

  /* Confirmation dialogs */

  let confirmationSeq = 0;

  function askConfirmation({ action, details }, signal) {
    return new Promise((resolve, reject) => {
      throwIfAborted(signal);
      if (pendingConfirmation) pendingConfirmation.finish(false);
      const token = `c${++confirmationSeq}-${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 8)}`;
      const expiresAt = Date.now() + CONFIRMATION_TTL_MS;
      let settled = false;
      let timer = null;

      const finish = (approved) => {
        if (settled) return;
        settled = true;
        clearTimeout(timer);
        if (signal) signal.removeEventListener('abort', onAbort);
        els.confirmModal.hidden = true;
        els.confirmModal.setAttribute('aria-hidden', 'true');
        document.body.classList.remove('modal-open');
        if (pendingConfirmation && pendingConfirmation.token === token) pendingConfirmation = null;
        if (approved) {
          activeConfirmation = { token, expiresAt: Date.now() + CONFIRMATION_TTL_MS };
          logEvent('confirm', 'Подтверждено', action);
        } else {
          activeConfirmation = null;
          logEvent('confirm', 'Отклонено', action);
        }
        resolve(approved);
      };

      const onAbort = () => {
        if (settled) return;
        finish(false);
        reject(abortError());
      };

      pendingConfirmation = { token, expiresAt, finish };
      els.confirmAction.textContent = action || 'Опасное действие';
      els.confirmDetails.textContent = details || action || 'Подтвердите выполнение действия.';
      els.confirmModal.hidden = false;
      els.confirmModal.setAttribute('aria-hidden', 'false');
      document.body.classList.add('modal-open');
      timer = setTimeout(() => finish(false), CONFIRMATION_TTL_MS);
      if (signal) signal.addEventListener('abort', onAbort, { once: true });
      setTimeout(() => {
        if (!settled) els.confirmCancelBtn.focus();
      }, 30);
    });
  }

  function bindConfirmationEvents() {
    els.confirmOkBtn.addEventListener('click', () => {
      if (pendingConfirmation) pendingConfirmation.finish(true);
    });
    els.confirmCancelBtn.addEventListener('click', () => {
      if (pendingConfirmation) pendingConfirmation.finish(false);
    });
    els.confirmModal.addEventListener('click', (event) => {
      if (event.target === els.confirmModal && pendingConfirmation) pendingConfirmation.finish(false);
    });
    document.addEventListener('keydown', (event) => {
      if (event.key === 'Escape' && pendingConfirmation) {
        event.preventDefault();
        pendingConfirmation.finish(false);
      }
    });
  }

  function requestConfirmationTool(args, signal) {
    const action = truncate(normalizeWhitespace(args.action) || 'Опасное действие', 240);
    const details = truncate(normalizeWhitespace(args.details) || action, 1200);
    return askConfirmation({ action, details }, signal).then((approved) => {
      throwIfAborted(signal);
      if (!approved) return userDeniedResult(`действие «${action}»`);
      const token = activeConfirmation ? activeConfirmation.token : '';
      return {
        ok: true,
        confirmed: true,
        action,
        confirmation_id: token,
        expires_at_ms: activeConfirmation ? activeConfirmation.expiresAt : 0,
        ttl_ms: CONFIRMATION_TTL_MS,
        message: `Пользователь подтвердил действие «${action}». Передай confirmation_id="${token}" в следующий опасный вызов clickAt. Подтверждение одноразовое и действует ${Math.round(CONFIRMATION_TTL_MS / 1000)} секунд. Если пользователь откажется — остановись.`
      };
    });
  }

  /* Tool dispatcher */

  async function executeTool(name, args, signal) {
    switch (name) {
      case 'get_ui_tree': return getUiTreeTool(args);
      case 'clickAt': return clickAtTool(args, signal);
      case 'swipe': return swipeTool(args);
      case 'inputText': return inputTextTool(args);
      case 'pressKey': return pressKeyTool(args);
      case 'launchApp': {
        const packageName = String(args.package_name ?? args.package ?? '').trim();
        if (!packageName) return { ok: false, error: 'Не передано имя пакета package_name.' };
        return launchApp(packageName);
      }
      case 'wait': return waitTool(args, signal);
      case 'web_search': return webSearchTool(args, signal);
      case 'fetch_url': return fetchUrlTool(args, signal);
      case 'run_code': return runCodeTool(args, signal);
      case 'request_confirmation': return requestConfirmationTool(args, signal);
      default:
        return { ok: false, error: `Неизвестный инструмент «${name}». Доступны: ${TOOL_DEFS.map((def) => def.function.name).join(', ')}.` };
    }
  }

  /* Agent journal */

  const LOG_META = {
    api: { label: 'API', type: 'api' },
    assistant: { label: 'Ассистент', type: 'assistant' },
    thought: { label: 'Мысль', type: 'assistant' },
    tool: { label: 'Инструмент', type: 'tool' },
    result: { label: 'Результат', type: 'result' },
    error: { label: 'Ошибка', type: 'error' },
    guard: { label: 'Защита', type: 'guard' },
    confirm: { label: 'Подтверждение', type: 'guard' },
    info: { label: 'Инфо', type: 'result' },
    final: { label: 'Финальный ответ', type: 'assistant' }
  };

  let logSeq = 0;

  function logEvent(kind, title, detail = '') {
    const meta = LOG_META[kind] || LOG_META.info;
    const entry = {
      id: ++logSeq,
      kind,
      type: meta.type,
      label: meta.label,
      title: String(title ?? ''),
      detail: String(detail ?? ''),
      time: nowTime()
    };
    logs.push(entry);
    while (logs.length > 300) logs.shift();

    const empty = $('logEmpty');
    if (empty) empty.hidden = true;

    const item = document.createElement('li');
    item.className = 'log-item';
    item.dataset.type = entry.type;
    item.dataset.kind = entry.kind;
    const body = document.createElement('div');
    body.className = 'log-body';
    const strong = document.createElement('strong');
    strong.textContent = `${entry.label}: ${truncate(entry.title, 160)}`;
    body.appendChild(strong);
    if (entry.detail) {
      const text = document.createElement('div');
      text.className = 'log-text';
      text.textContent = truncate(entry.detail, 3000);
      body.appendChild(text);
    }
    const time = document.createElement('span');
    time.className = 'log-time';
    time.textContent = entry.time;
    item.appendChild(time);
    item.appendChild(body);

    while (els.logList.children.length >= 300) {
      const firstItem = els.logList.querySelector('.log-item');
      if (!firstItem) break;
      firstItem.remove();
    }
    els.logList.appendChild(item);
    els.logCount.textContent = String(logs.length);
    els.logList.scrollTop = els.logList.scrollHeight;
  }

  function clearLogs() {
    logs = [];
    for (const item of Array.from(els.logList.querySelectorAll('.log-item'))) item.remove();
    const empty = $('logEmpty');
    if (empty) empty.hidden = false;
    els.logCount.textContent = '0';
  }

  /* Chat rendering */

  let statusSeq = 0;

  function scrollMessages() {
    els.messages.scrollTop = els.messages.scrollHeight;
  }

  function renderInline(text) {
    const tokens = [];
    const stash = (html) => {
      tokens.push(html);
      return `\u0000${tokens.length - 1}\u0000`;
    };
    let out = escapeHtml(text);
    out = out.replace(/`([^`\n]+)`/g, (match, code) => stash(`<code>${code}</code>`));
    out = out.replace(/\[([^\]\n]+)\]\((https?:\/\/[^\s)]+)\)/g, (match, label, url) =>
      stash(`<a href="${url}" target="_blank" rel="noopener noreferrer">${label}</a>`));
    out = out.replace(/(^|[\s(])(https?:\/\/[^\s<>"']+)/g, (match, prefix, rawUrl) => {
      let url = rawUrl;
      let tail = '';
      while (/[.,;:!?)]$/.test(url)) {
        tail = url.slice(-1) + tail;
        url = url.slice(0, -1);
      }
      if (!url) return match;
      return prefix + stash(`<a href="${url}" target="_blank" rel="noopener noreferrer">${url}</a>`) + tail;
    });
    out = out.replace(/\*\*([^*\n]+)\*\*/g, '<strong>$1</strong>');
    out = out.replace(/\u0000(\d+)\u0000/g, (match, index) => tokens[Number(index)] ?? '');
    return out;
  }

  function renderMarkdown(markdown) {
    const source = String(markdown ?? '').replace(/\r\n/g, '\n').trim();
    if (!source) return '<p></p>';
    const parts = [];
    const pushText = (text) => {
      const chunks = text.split(/\n{2,}/).map((chunk) => chunk.trim()).filter(Boolean);
      for (const chunk of chunks) {
        if (/^#{1,4}\s+/.test(chunk)) {
          parts.push('<p><strong>' + renderInline(chunk.replace(/^#{1,4}\s+/, '')) + '</strong></p>');
          continue;
        }
        const lines = chunk.split('\n');
        if (lines.length > 1 && lines.every((line) => /^\s*[-*•]\s+/.test(line))) {
          parts.push('<ul>' + lines.map((line) => '<li>' + renderInline(line.replace(/^\s*[-*•]\s+/, '')) + '</li>').join('') + '</ul>');
          continue;
        }
        if (lines.length > 1 && lines.every((line) => /^\s*\d+[.)]\s+/.test(line))) {
          parts.push('<ol>' + lines.map((line) => '<li>' + renderInline(line.replace(/^\s*\d+[.)]\s+/, '')) + '</li>').join('') + '</ol>');
          continue;
        }
        parts.push('<p>' + lines.map(renderInline).join('<br>') + '</p>');
      }
    };
    const fence = /```([^\n`]*)\n?([\s\S]*?)```/g;
    let lastIndex = 0;
    let match;
    while ((match = fence.exec(source))) {
      pushText(source.slice(lastIndex, match.index));
      const code = match[2].replace(/\n$/, '');
      parts.push('<pre><code>' + escapeHtml(code) + '</code></pre>');
      lastIndex = fence.lastIndex;
    }
    pushText(source.slice(lastIndex));
    return parts.join('') || '<p></p>';
  }

  function appendUserMessage(text) {
    const el = document.createElement('div');
    el.className = 'msg msg-user';
    el.textContent = text;
    els.messages.appendChild(el);
    scrollMessages();
  }

  function appendAssistantMessage(markdown) {
    const el = document.createElement('div');
    el.className = 'msg msg-assistant';
    el.innerHTML = renderMarkdown(markdown);
    els.messages.appendChild(el);
    scrollMessages();
    return el;
  }

  function appendError(message) {
    const el = document.createElement('div');
    el.className = 'msg-error';
    el.textContent = message;
    els.messages.appendChild(el);
    scrollMessages();
    return el;
  }

  function appendStatus(initialText) {
    const el = document.createElement('div');
    el.className = 'msg-status';
    el.innerHTML = '<span class="typing" aria-hidden="true"><i></i><i></i><i></i></span> <span class="status-text"></span>';
    const textEl = el.querySelector('.status-text');
    textEl.textContent = initialText;
    els.messages.appendChild(el);
    scrollMessages();
    return {
      el,
      setText(text) {
        if (!textEl.isConnected) return;
        textEl.textContent = text;
        scrollMessages();
      },
      remove() {
        if (el.isConnected) el.remove();
      }
    };
  }

  function renderWelcome() {
    els.messages.innerHTML = '';
    const card = document.createElement('div');
    card.className = 'msg msg-assistant';
    card.innerHTML = [
      '<p><strong>HTML-стенд DeepSeek Agent готов к работе.</strong></p>',
      '<p>Агент управляет симулированным телефоном слева теми же инструментами, что и Android-приложение: читает дерево экрана, нажимает по координатам, вводит текст, ищет в интернете, читает страницы и выполняет JavaScript в песочнице.</p>',
      '<p>Введите API-ключ DeepSeek кнопкой <strong>«Ключ»</strong>, затем опишите задачу в поле ниже или выберите готовый пример. Опасные действия (удаление аккаунта, отправка сообщения) будут выполнены только после вашего подтверждения.</p>'
    ].join('');
    els.messages.appendChild(card);
  }

  /* API key */

  function getApiKey() {
    try {
      return (localStorage.getItem(STORAGE_KEY) || '').trim();
    } catch (err) {
      return '';
    }
  }

  function setStoredKey(value) {
    try {
      if (value) localStorage.setItem(STORAGE_KEY, value);
      else localStorage.removeItem(STORAGE_KEY);
      return true;
    } catch (err) {
      return false;
    }
  }

  function maskKey(key) {
    if (!key) return '';
    return key.length <= 10 ? 'sk-…' : `${key.slice(0, 6)}…${key.slice(-4)}`;
  }

  function updateKeyUi() {
    const key = getApiKey();
    const hasKey = Boolean(key);
    els.keyState.textContent = hasKey ? `Ключ сохранён · ${maskKey(key)}` : 'Ключ не задан';
    els.keyState.classList.toggle('ok', hasKey);
    els.chatSubtitle.textContent = isRunning
      ? 'Агент выполняет задачу…'
      : hasKey
        ? `Готов к работе · модель ${MODEL}`
        : 'Введите API-ключ, чтобы начать';
  }

  function showKeyForm(show) {
    els.keyForm.hidden = !show;
    els.openKeyBtn.setAttribute('aria-expanded', String(show));
    if (show) {
      els.keyError.hidden = true;
      setTimeout(() => els.apiKeyInput.focus(), 20);
    }
  }

  /* DeepSeek API */

  async function callDeepSeek(messages, signal) {
    const apiKey = getApiKey();
    if (!apiKey) throw new Error('API-ключ не сохранён. Нажмите «Ключ» и сохраните ключ DeepSeek.');
    const body = {
      model: MODEL,
      messages,
      tools: TOOL_DEFS,
      tool_choice: 'auto',
      temperature: 0.2,
      max_tokens: 2048,
      stream: false
    };
    const response = await fetchWithSignal(API_URL, {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        'Accept': 'application/json',
        'Authorization': `Bearer ${apiKey}`
      },
      body: JSON.stringify(body)
    }, 90000, signal);
    const raw = await response.text();
    if (!response.ok) {
      let detail = raw;
      try {
        const parsed = JSON.parse(raw);
        detail = (parsed && parsed.error && parsed.error.message) || raw;
      } catch (err) {
        /* keep raw */
      }
      if (response.status === 401) {
        throw new Error('DeepSeek API: неверный API-ключ (401). Проверьте ключ кнопкой «Ключ».');
      }
      if (response.status === 402) {
        throw new Error('DeepSeek API: недостаточно средств на балансе (402).');
      }
      if (response.status === 429) {
        throw new Error('DeepSeek API: превышен лимит запросов (429). Попробуйте позже.');
      }
      if (response.status >= 500) {
        throw new Error(`DeepSeek API временно недоступен (${response.status}). Попробуйте ещё раз.`);
      }
      throw new Error(`DeepSeek API (${response.status}): ${truncate(normalizeWhitespace(detail), 500)}`);
    }
    let data;
    try {
      data = JSON.parse(raw);
    } catch (err) {
      throw new Error('DeepSeek API вернул некорректный JSON.');
    }
    const choice = data && Array.isArray(data.choices) ? data.choices[0] : null;
    if (!choice || !choice.message) throw new Error('DeepSeek API вернул пустой ответ (нет choices).');
    return { message: choice.message, finishReason: choice.finish_reason || '', usage: data.usage || null };
  }

  function trimHistory() {
    if (apiHistory.length > MAX_HISTORY_MESSAGES) {
      apiHistory = apiHistory.slice(-MAX_HISTORY_MESSAGES);
    }
  }

  function setRunning(running) {
    isRunning = running;
    els.sendBtn.disabled = running;
    els.stopBtn.hidden = !running;
    els.promptInput.disabled = running;
    for (const chip of document.querySelectorAll('#suggestions .chip')) chip.disabled = running;
    els.chatPanel.classList.toggle('is-running', running);
    updateKeyUi();
    if (running) {
      els.chatSubtitle.textContent = 'Агент выполняет задачу…';
    } else {
      els.promptInput.focus();
    }
  }

  function stopRun() {
    if (!isRunning || !runController) return;
    logEvent('info', 'Кнопка «Стоп»', 'Пользователь остановил выполнение задачи.');
    if (pendingConfirmation) pendingConfirmation.finish(false);
    runController.abort();
  }

  /* Agent loop */

  async function runAgent(task) {
    if (isRunning) return;
    if (!getApiKey()) {
      appendError('Сначала сохраните API-ключ DeepSeek: нажмите «Ключ» и введите ключ.');
      showKeyForm(true);
      return;
    }

    const controller = new AbortController();
    runController = controller;
    activeConfirmation = null;
    setRunning(true);

    appendUserMessage(task);
    logEvent('api', 'Задача пользователя', task);

    const userMessage = { role: 'user', content: task };
    const messages = [{ role: 'system', content: SYSTEM_PROMPT }, ...apiHistory, userMessage];
    const status = appendStatus('Агент думает…');
    let finalAnswer = '';
    let aborted = false;
    let failed = false;

    try {
      for (let step = 1; step <= MAX_STEPS; step++) {
        throwIfAborted(controller.signal);
        status.setText(`Шаг ${step}/${MAX_STEPS}: запрос к ${MODEL}…`);
        logEvent('api', `Запрос к DeepSeek · шаг ${step}/${MAX_STEPS}`, `${API_URL} · model=${MODEL} · tools=${TOOL_DEFS.length}`);
        const startedAt = performance.now();
        const result = await callDeepSeek(messages, controller.signal);
        const elapsed = Math.round(performance.now() - startedAt);
        const assistantMessage = result.message;
        messages.push(assistantMessage);

        const content = typeof assistantMessage.content === 'string' ? assistantMessage.content.trim() : '';
        const toolCalls = Array.isArray(assistantMessage.tool_calls) ? assistantMessage.tool_calls : [];
        const meta = `finish_reason=${result.finishReason || '—'}${result.usage ? `, tokens=${result.usage.total_tokens}` : ''}, ${elapsed} мс`;
        if (content) {
          logEvent('assistant', `Ответ модели · шаг ${step}`, content);
        } else if (toolCalls.length) {
          logEvent('assistant', `Ответ модели · шаг ${step}`, `Без текста, tool_calls: ${toolCalls.map((call) => call.function && call.function.name).join(', ')} · ${meta}`);
        } else {
          logEvent('assistant', `Ответ модели · шаг ${step}`, `Пустой ответ · ${meta}`);
        }
        logEvent('info', 'Статистика шага', meta);

        if (toolCalls.length) {
          if (content) status.setText(content);
          for (const call of toolCalls) {
            throwIfAborted(controller.signal);
            const fn = call.function || {};
            const name = String(fn.name || '');
            const callId = call.id || `call_${step}_${Math.random().toString(36).slice(2, 8)}`;
            const rawArgs = typeof fn.arguments === 'string'
              ? fn.arguments
              : JSON.stringify(fn.arguments === undefined ? {} : fn.arguments);
            status.setText(`Вызов инструмента: ${name}…`);
            logEvent('tool', `Вызов ${name}`, rawArgs);

            let toolResult;
            let parsedArgs = null;
            try {
              const parsed = JSON.parse(rawArgs || '{}');
              parsedArgs = parsed && typeof parsed === 'object' && !Array.isArray(parsed) ? parsed : {};
            } catch (err) {
              toolResult = { ok: false, error: `Некорректный JSON аргументов инструмента ${name}: ${err && err.message ? err.message : String(err)}` };
            }
            if (parsedArgs) {
              try {
                toolResult = await executeTool(name, parsedArgs, controller.signal);
              } catch (err) {
                if (isAbortError(err) || controller.signal.aborted) throw abortError();
                toolResult = { ok: false, error: `Сбой инструмента ${name}: ${err && err.message ? err.message : String(err)}` };
              }
            }
            throwIfAborted(controller.signal);

            const resultText = JSON.stringify(toolResult);
            const clipped = truncate(resultText, MAX_TOOL_RESULT_CHARS);
            if (resultText.length > MAX_TOOL_RESULT_CHARS) {
              logEvent('info', 'Результат обрезан', `${name}: ${resultText.length} → ${MAX_TOOL_RESULT_CHARS} символов`);
            }
            logEvent('result', `${name} → результат`, clipped);
            messages.push({ role: 'tool', tool_call_id: callId, content: clipped });
          }
          continue;
        }

        finalAnswer = content;
        break;
      }

      if (!finalAnswer) {
        finalAnswer = `Достигнут лимит шагов (${MAX_STEPS}). Задача могла остаться незавершённой — попробуйте разбить её на части или уточнить формулировку.`;
        logEvent('info', 'Лимит шагов', finalAnswer);
      }

      status.remove();
      logEvent('final', 'Финальный ответ', finalAnswer);
      appendAssistantMessage(finalAnswer);
      apiHistory.push(userMessage, { role: 'assistant', content: finalAnswer });
      trimHistory();
      logEvent('info', 'История диалога', `Сохранено сообщений: ${apiHistory.length} из ${MAX_HISTORY_MESSAGES}`);
    } catch (err) {
      if (isAbortError(err) || controller.signal.aborted) {
        aborted = true;
        status.remove();
        appendError('Выполнение остановлено пользователем. Телефон остался в текущем состоянии.');
        logEvent('info', 'Остановлено', 'Задача прервана пользователем; незавершённый шаг не добавлен в историю как ответ.');
        apiHistory.push(userMessage, { role: 'assistant', content: 'Задача остановлена пользователем до завершения.' });
        trimHistory();
      } else {
        failed = true;
        status.remove();
        const text = err && err.message ? err.message : String(err);
        appendError(`Ошибка: ${text}`);
        logEvent('error', 'Ошибка выполнения', text);
      }
    } finally {
      if (status.el.isConnected) status.remove();
      if (pendingConfirmation) pendingConfirmation.finish(false);
      activeConfirmation = null;
      if (runController === controller) runController = null;
      setRunning(false);
      if (!aborted && !failed) {
        logEvent('info', 'Задача завершена', 'Агент вернул финальный ответ.');
      }
    }
  }

  /* Events and initialization */

  function autoResizePrompt() {
    els.promptInput.style.height = 'auto';
    const next = Math.min(els.promptInput.scrollHeight, 180);
    els.promptInput.style.height = `${Math.max(46, next)}px`;
  }

  function bindChatEvents() {
    els.openKeyBtn.addEventListener('click', () => {
      showKeyForm(els.keyForm.hidden);
    });

    els.keyForm.addEventListener('submit', (event) => {
      event.preventDefault();
      const key = els.apiKeyInput.value.trim();
      if (!/^sk-[A-Za-z0-9_-]{10,}$/.test(key)) {
        els.keyError.textContent = 'Ключ должен начинаться с «sk-» и содержать не менее 13 символов. Скопируйте ключ на platform.deepseek.com.';
        els.keyError.hidden = false;
        els.apiKeyInput.focus();
        return;
      }
      if (!setStoredKey(key)) {
        els.keyError.textContent = 'Браузер запретил доступ к localStorage. Ключ не сохранён — проверьте настройки приватности.';
        els.keyError.hidden = false;
        return;
      }
      els.apiKeyInput.value = '';
      els.keyError.hidden = true;
      showKeyForm(false);
      updateKeyUi();
      logEvent('info', 'API-ключ сохранён', `Ключ ${maskKey(key)} сохранён в localStorage этого браузера.`);
    });

    els.removeKeyBtn.addEventListener('click', () => {
      setStoredKey('');
      els.apiKeyInput.value = '';
      updateKeyUi();
      showKeyForm(true);
      logEvent('info', 'API-ключ удалён', 'Ключ удалён из localStorage.');
    });

    els.clearChatBtn.addEventListener('click', () => {
      if (isRunning) return;
      apiHistory = [];
      renderWelcome();
      logEvent('info', 'Диалог очищен', 'История сообщений для модели сброшена.');
      els.promptInput.focus();
    });

    els.composer.addEventListener('submit', (event) => {
      event.preventDefault();
      if (isRunning) return;
      const task = els.promptInput.value.trim();
      if (!task) return;
      if (!getApiKey()) {
        appendError('Сначала сохраните API-ключ DeepSeek: нажмите «Ключ» и введите ключ.');
        showKeyForm(true);
        return;
      }
      els.promptInput.value = '';
      autoResizePrompt();
      runAgent(task);
    });

    els.promptInput.addEventListener('input', autoResizePrompt);
    els.promptInput.addEventListener('keydown', (event) => {
      if (event.key === 'Enter' && !event.shiftKey && !event.isComposing) {
        event.preventDefault();
        if (isRunning) return;
        if (typeof els.composer.requestSubmit === 'function') els.composer.requestSubmit();
        else els.composer.dispatchEvent(new Event('submit', { cancelable: true }));
      }
    });

    els.stopBtn.addEventListener('click', stopRun);

    els.toggleLogBtn.addEventListener('click', () => {
      const willShow = els.logPanel.hidden;
      els.logPanel.hidden = !willShow;
      els.toggleLogBtn.setAttribute('aria-expanded', String(willShow));
    });

    els.clearLogBtn.addEventListener('click', clearLogs);

    els.suggestions.addEventListener('click', (event) => {
      const chip = event.target.closest('.chip');
      if (!chip || chip.disabled || isRunning) return;
      els.promptInput.value = chip.dataset.prompt || chip.textContent.trim();
      autoResizePrompt();
      els.promptInput.focus();
    });
  }

  function init() {
    updateClock();
    setInterval(updateClock, 15000);
    updateWifiUi();
    updateAccountUi();
    resetPhoneState();
    bindPhoneEvents();
    bindConfirmationEvents();
    bindChatEvents();
    renderWelcome();
    updateKeyUi();
    showKeyForm(!getApiKey());
    autoResizePrompt();
    if (!getApiKey()) {
      els.chatSubtitle.textContent = 'Введите API-ключ, чтобы начать';
    }
  }

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', init);
  } else {
    init();
  }
})();
