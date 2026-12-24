// 酒馆运行时底座：快照状态、事件总线、全局对象同步、动作批提交与生命周期调度。
function createTavernRuntime(initialState, messageId, post) {
    let state = initialState;
    const clone = value => JSON.parse(JSON.stringify(value));
    const getLastMessageId = () => state.messages.length - 1;
    const getCurrentMessageId = () => messageId == null ? getLastMessageId() : state.messages.findIndex(m => m.id === messageId);
    const currentMessage = () => ({type: 'message', message_id: getCurrentMessageId()});
    const index = n => Number(n) < 0 ? state.messages.length + Number(n) : Number(n);
    const events = {
        APP_READY: 'app_ready', CHAT_CHANGED: 'chat_id_changed',
        MESSAGE_SENT: 'message_sent', MESSAGE_RECEIVED: 'message_received', MESSAGE_EDITED: 'message_edited',
        CHARACTER_MESSAGE_RENDERED: 'character_message_rendered', USER_MESSAGE_RENDERED: 'user_message_rendered',
        MESSAGE_UPDATED: 'message_updated', MESSAGE_DELETED: 'message_deleted', MESSAGE_SWIPED: 'message_swiped',
        MESSAGE_REASONING_EDITED: 'message_reasoning_edited', MESSAGE_REASONING_DELETED: 'message_reasoning_deleted',
        MESSAGE_SWIPE_DELETED: 'message_swipe_deleted', MORE_MESSAGES_LOADED: 'more_messages_loaded',
        GENERATION_AFTER_COMMANDS: 'GENERATION_AFTER_COMMANDS',
        GENERATION_STARTED: 'generation_started', GENERATION_ENDED: 'generation_ended',
        GENERATION_STOPPED: 'generation_stopped', STREAM_TOKEN_RECEIVED: 'stream_token_received',
        CHAT_COMPLETION_SETTINGS_READY: 'chat_completion_settings_ready',
        CHAT_COMPLETION_PROMPT_READY: 'chat_completion_prompt_ready', CHARACTER_EDITED: 'character_edited',
        PRESET_CHANGED: 'preset_changed', SETTINGS_UPDATED: 'settings_updated',
        EXTENSIONS_FIRST_LOAD: 'extensions_first_load', EXTENSION_SETTINGS_LOADED: 'extension_settings_loaded',
        WORLDINFO_UPDATED: 'worldinfo_updated', WORLDINFO_SETTINGS_UPDATED: 'worldinfo_settings_updated',
        WORLDINFO_ENTRIES_LOADED: 'worldinfo_entries_loaded', WORLDINFO_SCAN_DONE: 'worldinfo_scan_done'
    };
    const iframeEvents = {
        MESSAGE_IFRAME_RENDER_STARTED: 'message_iframe_render_started',
        MESSAGE_IFRAME_RENDER_ENDED: 'message_iframe_render_ended',
        GENERATION_REQUESTED: 'js_generation_requested',
        GENERATION_STARTED: 'js_generation_started',
        STREAM_TOKEN_RECEIVED_FULLY: 'js_stream_token_received_fully',
        STREAM_TOKEN_RECEIVED_INCREMENTALLY: 'js_stream_token_received_incrementally',
        REASONING_TOKEN_RECEIVED_FULLY: 'js_reasoning_token_received_fully',
        REASONING_TOKEN_RECEIVED_INCREMENTALLY: 'js_reasoning_token_received_incrementally',
        GENERATION_ENDED: 'js_generation_ended'
    };
    const getIframeName = () => window.getScriptId
        ? 'TH-script--' + (window.getScriptName ? window.getScriptName() : '') + '--' + window.getScriptId()
        : 'TH-message--' + getCurrentMessageId() + '--0';
    if (!window.YAML && window.jsyaml) {
        window.YAML = {
            parse: (text, options) => window.jsyaml.load(text, options),
            stringify: (value, a, b) => {
                const options = b && typeof b === 'object' ? b : (a && typeof a === 'object' ? a : null);
                const opts = {lineWidth: -1, noRefs: true};
                if (options && (options.defaultStringType === 'QUOTE_DOUBLE' || options.forceQuotes)) {
                    opts.forceQuotes = true;
                    opts.quotingType = '"';
                }
                return window.jsyaml.dump(value, opts);
            }
        };
    }
    if (!window.toastr) {
        const notify = (level, message, title) => {
            const text = title ? '[' + title + '] ' + message : String(message == null ? '' : message);
            (console[level] || console.info)(text);
        };
        window.toastr = {
            options: {},
            info: (msg, title) => notify('info', msg, title),
            success: (msg, title) => notify('info', msg, title),
            warning: (msg, title) => notify('warn', msg, title),
            error: (msg, title) => notify('error', msg, title),
            clear() {},
            remove() {}
        };
    }
    const listeners = new Map();

    function errorCatched(fn) {
        function report(error) {
            console.error(error && error.stack || error);
            throw error;
        }
        return function (...args) {
            try {
                const result = fn.apply(this, args);
                return result && typeof result.then === 'function' ? result.then(undefined, report) : result;
            } catch (error) {
                report(error);
            }
        };
    }

    function subscribe(name, fn, once, order) {
        const list = listeners.get(name) || new Map();
        if (order) list.delete(fn);
        const entry = {once, id: window.getScriptId, script: window.getScriptName};
        if (order === 'first') listeners.set(name, new Map([[fn, entry], ...list]));
        else {
            list.set(fn, entry);
            listeners.set(name, list);
        }
        return {stop: () => eventRemoveListener(name, fn)};
    }
    const eventOn = (name, fn) => subscribe(name, fn, false);
    const eventOnce = (name, fn) => subscribe(name, fn, true);
    const eventMakeFirst = (name, fn) => subscribe(name, fn, false, 'first');
    const eventMakeLast = (name, fn) => subscribe(name, fn, false, 'last');
    function eventRemoveListener(name, fn) {
        if (listeners.has(name)) listeners.get(name).delete(fn);
    }
    function eventClearListener(fn) {
        for (const list of listeners.values()) list.delete(fn);
    }
    const eventClearEvent = name => listeners.delete(name);
    const eventClearAll = () => listeners.clear();
    async function eventEmit(name, ...args) {
        for (const [fn, entry] of Array.from(listeners.get(name) || [])) {
            if (entry.once) eventRemoveListener(name, fn);
            const id = window.getScriptId, script = window.getScriptName;
            if (entry.id) { window.getScriptId = entry.id; window.getScriptName = entry.script; }
            try { await fn(...args); }
            finally {
                if (entry.id) { window.getScriptId = id; window.getScriptName = script; }
            }
        }
    }
    function emitToChat(name, ...args) {
        if (!state.relay) return eventEmit(name, ...args);
        post({signal: [name, ...args]});
        return Promise.resolve();
    }

    // Android WebView 绘制悬浮工具的 SVG 按钮时可能重复绘制背景。只分离图标的合成层。
    if (messageId == null && window.document && window.CSSStyleSheet && window.CSSStyleSheet.prototype.replaceSync) {
        const icons = new CSSStyleSheet();
        icons.replaceSync(':where(button svg) { will-change: transform }');
        document.adoptedStyleSheets = [...document.adoptedStyleSheets, icons];
        const widgets = new MutationObserver(records => {
            for (const record of records) for (const node of record.addedNodes) {
                const root = node.shadowRoot;
                if (root && !root.adoptedStyleSheets.includes(icons)) root.adoptedStyleSheets = [...root.adoptedStyleSheets, icons];
            }
        });
        widgets.observe(document.documentElement, {childList: true, subtree: true});
    }

    // 每个 WebView 有独立的 window。等待者可早于发布者启动。
    function initializeGlobal(name, value) {
        window[name] = value;
        eventEmit('global_' + name + '_initialized');
    }
    async function waitGlobalInitialized(name) {
        if (window[name] !== undefined) return window[name];
        return new Promise(resolve => eventOnce('global_' + name + '_initialized', () => resolve(window[name])));
    }

    // 同一按键可能同时选择路线、扣除体力并填写输入框，只提交一次。
    let pending;
    function action() {
        if (!pending) {
            pending = {};
            // await createChatMessages() 后紧接的 /trigger 仍属于同一次点击。
            Promise.resolve().then(() => {
                const flush = () => { post(pending); pending = null; };
                if (pending.send && !pending.trigger) Promise.resolve().then(flush);
                else flush();
            });
        }
        return pending;
    }

    function messageIndex(option, writing = false) {
        const id = option.message_id;
        if (id == null || id === 'latest') {
            const current = getCurrentMessageId();
            if (current >= 0 && (writing || Object.keys(state.messages[current].data).length)) return current;
            return getLastMessageId();
        }
        const i = index(id);
        if (!state.messages[i]) throw new RangeError('无效的消息楼层');
        return i;
    }

    function scopeKey(option) {
        if (option.type === 'script') return 'script:' + (option.script_id || (window.getScriptId && window.getScriptId()) || '');
        if (['global', 'character', 'preset'].includes(option.type)) return option.type;
        throw new Error('未知的变量范围');
    }

    function boot(helper, mvu) {
        window.addEventListener('DOMContentLoaded', () => {
            // 部分卡片通过父页面的酒馆输入框提交选项。在 WebView 中父页面就是当前文档。
            if (typeof document !== 'undefined' && !document.querySelector('#send_form, #send_textarea, #send_but')) {
                const form = document.createElement('form');
                form.id = 'send_form';
                form.hidden = true;
                form.innerHTML = '<textarea id="send_textarea"></textarea><button id="send_but" type="submit"></button>';
                const input = form.querySelector('textarea');
                input.addEventListener('input', () => helper.fill(input.value));
                form.onsubmit = e => { e.preventDefault(); helper.fill(input.value); };
                document.body.appendChild(form);
            }
            eventEmit(events.APP_READY);
            eventEmit(events.CHAT_CHANGED, state.chatId);
            if (mvu) mvu.onDomReady();
            if (state.swipes) eventEmit(events.MESSAGE_SWIPED, 0);
            if (messageId != null) eventEmit(events.CHARACTER_MESSAGE_RENDERED, getCurrentMessageId());
        }, {once: true});

        const update = async next => {
            const prev = state;
            const prepared = mvu && mvu.prepare(next);
            if (prepared && typeof prepared.then === 'function') await prepared;
            state = next;
            for (const [i, m] of next.messages.entries()) {
                const old = prev.messages[i];
                const before = old || prev.messages[prev.messages.length - 1];
                if (mvu && !m.stopped && (messageId == null || m.id === messageId || i === getLastMessageId()) &&
                    before && JSON.stringify(before.data) !== JSON.stringify(m.data)) {
                    await mvu.onMessageDataChange(m, before, i);
                }
                if (old && old.id === m.id && old.text === m.text) continue;
                if (m.stopped) continue;
                if (old && old.id === m.id) {
                    await eventEmit(events.MESSAGE_EDITED, i);
                    await eventEmit(events.MESSAGE_UPDATED, i);
                }
                else await eventEmit(m.user ? events.MESSAGE_SENT : events.MESSAGE_RECEIVED, i);
                await eventEmit(m.user ? events.USER_MESSAGE_RENDERED : events.CHARACTER_MESSAGE_RENDERED, i);
            }
        };
        update.activate = async () => { if (mvu) await mvu.activate(); };
        update.scriptApi = helper.scriptApi;
        update.emit = eventEmit;
        update.frames = () => mvu ? mvu.frames() : {};
        update.validate = messages => mvu ? mvu.validateMessages(messages) : true;
        return update;
    }

    return {
        get state() { return state; },
        messageId, clone, index, getCurrentMessageId, getLastMessageId, currentMessage, messageIndex, scopeKey,
        events, iframeEvents, getIframeName, listeners, errorCatched, eventOn, eventOnce, eventMakeFirst, eventMakeLast,
        eventRemoveListener, eventClearListener, eventClearEvent, eventClearAll, eventEmit, emitToChat,
        initializeGlobal, waitGlobalInitialized, action, boot,
        validateStat: stat => stat,
        messageVariables: null
    };
}
