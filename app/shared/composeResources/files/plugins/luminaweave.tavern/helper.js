// 酒馆助手适配层：依赖酒馆运行时，提供变量作用域、消息、世界书、宏、Slash 与 TavernHelper/SillyTavern 接口。
function createTavernHelper(rt) {
    const {
        clone, index, getCurrentMessageId, getLastMessageId, currentMessage, messageIndex, scopeKey,
        events, iframeEvents, getIframeName, errorCatched, eventOn, eventOnce, eventMakeFirst, eventMakeLast,
        eventRemoveListener, eventClearListener, eventClearEvent, eventClearAll, emitToChat,
        initializeGlobal, waitGlobalInitialized, action
    } = rt;

    function getVariables(option = {}) {
        const state = rt.state;
        if (option.type === 'message') return state.messages.length ? clone(state.messages[messageIndex(option)].data) : {};
        if (option.type && option.type !== 'chat') return clone((state.scopes || {})[scopeKey(option)] || {});
        return clone(state.variables);
    }

    function replaceVariables(value, option = {}) {
        const state = rt.state;
        if (!value || typeof value !== 'object' || Array.isArray(value)) throw new TypeError('变量应为对象');
        const next = clone(value);
        if (option.type === 'message') {
            const i = messageIndex(option, true);
            if (JSON.stringify(state.messages[i].data) === JSON.stringify(next)) return;
            const data = next.stat_data === undefined ? next : {...next, stat_data: rt.validateStat(next.stat_data, i)};
            state.messages[i].data = data;
            const change = action();
            if (!change.messages) change.messages = {};
            change.messages[i] = next;
        } else if (option.type && option.type !== 'chat') {
            const key = scopeKey(option);
            if (JSON.stringify(getVariables(option)) === JSON.stringify(next)) return;
            if (!state.scopes) state.scopes = {};
            state.scopes[key] = next;
            const change = action();
            if (!change.scopes) change.scopes = {};
            change.scopes[key] = next;
        } else {
            const change = action();
            if (!change.chat) change.chat = Object.create(null);
            for (const key of new Set([...Object.keys(state.variables), ...Object.keys(next)])) {
                if (JSON.stringify(state.variables[key]) !== JSON.stringify(next[key])) {
                    change.chat[key] = Object.prototype.hasOwnProperty.call(next, key) ? next[key] : null;
                }
            }
            state.variables = next;
        }
    }

    function updateVariablesWith(fn, option) {
        const result = fn(getVariables(option));
        const save = value => { replaceVariables(value, option); return value; };
        return result && typeof result.then === 'function' ? result.then(save) : save(result);
    }
    const variableSchemas = {};
    function registerVariableSchema(schema, option = {}) {
        if (!schema || typeof schema.safeParse !== 'function') throw TypeError('需要 Zod Schema');
        if (['global', 'preset', 'character', 'chat', 'message'].includes(option.type)) {
            variableSchemas[option.type] = schema;
        }
    }
    const mergeVars = (target, source) => window._
        ? window._.mergeWith(target, source, (_, rhs) => Array.isArray(rhs) ? rhs : undefined)
        : Object.assign(target, source);
    const insertOrAssignVariables = (value, option) => updateVariablesWith(old => mergeVars(old, clone(value)), option);
    const insertVariables = (value, option) => updateVariablesWith(old => mergeVars(clone(value), old), option);
    function deleteVariable(key, option) {
        const vars = getVariables(option);
        const removed = window._
            ? window._.has(vars, key) && window._.unset(vars, key)
            : Object.prototype.hasOwnProperty.call(vars, key) && delete vars[key];
        replaceVariables(vars, option);
        return {variables: vars, delete_occurred: removed};
    }

    function expandTyped(text) {
        return text.replace(/\{\{(get|format)_(message|chat|character|preset|global)_variable(_quoted)?::([^{}]+)\}\}/gi,
            (_, act, type, quoted, path, pos) => {
                const option = {type: type.toLowerCase()};
                const data = option.type === 'message' && rt.messageVariables ? rt.messageVariables(option) : getVariables(option);
                const value = window._.get(data, window._.unescape(path.trim()), null);
                const json = JSON.stringify(value, (key, v) => key.startsWith('$') ? undefined : v);
                const format = act.toLowerCase() === 'format';
                const output = typeof value === 'string' ? value : !format ? json :
                    window.jsyaml.dump(JSON.parse(json), {forceQuotes: !!quoted, quotingType: '"', lineWidth: -1, noRefs: true}).trimEnd();
                return format ? output.replace(/\n/g, '\n' + ' '.repeat(pos - text.lastIndexOf('\n', pos - 1) - 1)) : output;
            });
    }

    function expandMacros(text, snapshot) {
        const state = snapshot || rt.state;
        const list = state.messages || [];
        const lastByRole = isUser => {
            for (let i = list.length - 1; i >= 0; i--) {
                if (Boolean(list[i].user) === isUser) return list[i].text || '';
            }
            return '';
        };
        const lastId = list.length - 1;
        const names = {
            user: state.user, char: state.character, lastmessageid: lastId,
            lastmessage: list.length ? list[lastId].text : '',
            lastusermessage: lastByRole(true), lastcharmessage: lastByRole(false),
            messageid: snapshot ? lastId : getCurrentMessageId()
        };
        const vars = state.variables || {};
        return expandTyped(String(text))
            .replace(/\{\{(user|char|lastMessageId|lastMessage|lastUserMessage|lastCharMessage|messageId|getvar::([^{}]+))\}\}/gi,
                (_, token, key) => key ? String(vars[key.trim()] == null ? '' : vars[key.trim()]) : names[token.toLowerCase()])
            .replace(/<(user|char)>/gi, (match, token) => {
                const value = names[token.toLowerCase()];
                return value == null ? match : String(value);
            });
    }
    const substitudeMacros = text => expandMacros(text);

    const messageData = i => rt.messageVariables
        ? rt.messageVariables({type: 'message', message_id: i})
        : clone(rt.state.messages[i].data);

    function getChatMessages(range = 'all', options = {}) {
        const state = rt.state;
        const spec = substitudeMacros(range).trim();
        const match = /^(-?\d+)(?:\s*-\s*(-?\d+))?$/.exec(spec);
        const a = match ? index(match[1]) : 0, b = match ? index(match[2] || match[1]) : getLastMessageId();
        if ((!match && spec !== 'all') || options.hide_state === 'hidden') return [];
        const result = [];
        state.messages.forEach((m, i) => {
            const role = m.user ? 'user' : 'assistant';
            if (i < Math.min(a, b) || i > Math.max(a, b) || (options.role && options.role !== 'all' && options.role !== role)) return;
            const row = {message_id: i, name: m.name, role, is_hidden: false, message: m.text, data: messageData(i), extra: {}};
            if (options.include_swipes) {
                row.swipes = i === 0 && state.swipes ? state.swipes.slice() : [m.text];
                row.swipe_id = i === 0 ? state.swipe || 0 : 0;
                row.swipes_data = row.swipes.map((_, idx) => idx === row.swipe_id ? messageData(i) : {});
                row.swipes_info = row.swipes.map(() => ({}));
            }
            result.push(row);
        });
        return result;
    }

    async function setChatMessages(changes) {
        const state = rt.state;
        if (changes.length !== 1) throw Error('一次只能修改一个楼层');
        const row = changes[0];
        if (row.message_id === 0 && Number.isInteger(row.swipe_id) && state.swipes && state.swipes[row.swipe_id] != null) {
            action().opening = row.swipe_id;
        } else if (row.data && row.message == null) {
            replaceVariables(row.data, {type: 'message', message_id: row.message_id});
        } else throw Error('支持切换开场及更新楼层变量');
    }

    const booksOf = source => (rt.state.books || []).filter(b => b.sources.includes(source)).map(b => b.name);
    function getCharWorldbookNames() {
        const [primary = null, ...additional] = booksOf('Character');
        return {primary, additional};
    }
    const getGlobalWorldbookNames = () => booksOf('Global');
    const getChatWorldbookName = () => booksOf('Chat')[0] || null;
    const getWorldbookNames = () => (rt.state.books || []).map(b => b.name);
    async function getWorldbook(name) {
        const book = (rt.state.books || []).find(b => b.name === name);
        if (!book) throw Error('未关联此世界书');
        return clone(book.entries);
    }
    const getLorebookEntries = async name => (await getWorldbook(name)).map(entry => ({
        ...entry, comment: entry.name, keys: entry.strategy.keys, constant: entry.strategy.type === 'constant'
    }));
    const getCurrentChatId = () => rt.state.chatId;
    const buttons = clone(rt.state.buttons || {});
    const scriptId = () => window.getScriptId ? window.getScriptId() : '';
    const buttonEvent = (id, name) => 'script_button_' + id + ':' + name;
    const getButtonEvent = name => buttonEvent(scriptId(), name);
    const getScriptButtons = (id = scriptId()) => clone(buttons[id] || []);
    function replaceScriptButtons(list, id = scriptId()) {
        buttons[id] = list.map(({name, visible}) => ({name, visible: visible !== false}));
        if (typeof document !== 'undefined') {
            let bar = document.getElementById('script-buttons-' + id);
            if (!bar) {
                bar = document.createElement('div');
                bar.id = 'script-buttons-' + id;
                document.body.appendChild(bar);
            }
            bar.textContent = '';
            for (const {name, visible} of buttons[id]) if (visible) {
                const button = document.createElement('button');
                button.textContent = name;
                button.onclick = () => rt.eventEmit(buttonEvent(id, name));
                bar.appendChild(button);
            }
        } else {
            const batch = action();
            if (!batch.buttons) batch.buttons = {};
            batch.buttons[id] = buttons[id];
        }
    }
    function updateScriptButtonsWith(fn, id = scriptId()) {
        const value = fn(getScriptButtons(id));
        const save = next => { replaceScriptButtons(next, id); return next; };
        return value && typeof value.then === 'function' ? value.then(save) : save(value);
    }
    function appendInexistentScriptButtons(list, id = scriptId()) {
        const all = getScriptButtons(id);
        for (const item of list) if (!all.some(b => b.name === item.name)) all.push(item);
        replaceScriptButtons(all, id);
    }
    const fill = text => { action().draft = String(text); };

    async function triggerSlash(command) {
        const parts = String(command).trim().split(/\s*\|\s*(?=\/)/);
        const call = parts.shift();
        if (parts.length && (parts.length !== 1 || parts[0] !== '/trigger')) throw Error('不支持此命令组合');
        if (call === '/trigger') { action().trigger = true; return ''; }
        if (/^\/echo\s+/i.test(call)) { console.info(call); return ''; }
        const match = /^\/(send|setinput|input)\s+([\s\S]+)$/i.exec(call);
        if (!match) throw Error('不支持此酒馆命令');
        const text = substitudeMacros(match[2].replace(/\\([|{}\\])/g, '$1'));
        if (match[1].toLowerCase() === 'send') action().send = text;
        else fill(text);
        if (parts.length) action().trigger = true;
        return '';
    }

    async function createChatMessages(messages) {
        if (messages.length !== 1 || messages[0].role !== 'user') throw Error('仅支持追加一条用户消息');
        action().send = messages[0].message != null ? messages[0].message : messages[0].content;
    }

    const getTavernHelperVersion = () => '4.13.1';
    const getTavernVersion = () => '1.16.0';
    const getTavernHelperExtensionId = () => 'third-party/JS-Slash-Runner';
    const getCurrentCharacterName = () => rt.state.character;
    const getCurrentPersonaName = () => rt.state.user;
    const getCurrentCharPrimaryLorebook = () => getCharWorldbookNames().primary;
    const eventOnButton = (name, fn) => eventOn(getButtonEvent(name), fn);
    const builtin = {
        duringGenerating: () => false,
        uuidv4: () => typeof crypto !== 'undefined' && crypto.randomUUID
            ? crypto.randomUUID()
            : 'xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx'.replace(/[xy]/g, c => {
                const r = Math.random() * 16 | 0;
                return (c === 'x' ? r : (r & 3 | 8)).toString(16);
            }),
        copyText: text => typeof navigator !== 'undefined' && navigator.clipboard
            ? navigator.clipboard.writeText(String(text)) : Promise.resolve()
    };

    let extensionSettings = getVariables({type: 'character'}).extensionSettings || {};
    const context = {
        eventSource: {
            on: eventOn, once: eventOnce, removeListener: eventRemoveListener, off: eventRemoveListener,
            emit: emitToChat, emitAndWait: emitToChat, makeFirst: eventMakeFirst, makeLast: eventMakeLast
        },
        eventTypes: events, event_types: events, getCurrentChatId: () => rt.state.chatId,
        get chatId() { return rt.state.chatId; }, get chat_id() { return rt.state.chatId; },
        get name1() { return rt.state.user; }, get name2() { return rt.state.character; },
        get chat() {
            const state = rt.state;
            return state.messages.map((m, i) => {
                const swipe_id = i === 0 ? state.swipe || 0 : 0;
                const swipes = i === 0 && state.swipes ? state.swipes.slice() : [m.text];
                return {
                    name: m.name, mes: m.text, is_user: m.user, is_system: false, swipe_id, swipes,
                    variables: swipes.map((_, n) => n === swipe_id ? messageData(i) : {}), extra: {}
                };
            });
        },
        get chatMetadata() { return {variables: getVariables()}; },
        variables: {local: {get: key => getVariables()[key], set: (key, v) => insertOrAssignVariables({[key]: v})}},
        substituteParams: substitudeMacros, sendMessageAsUser: text => { action().send = text; },
        executeSlashCommandsWithOptions: async cmd => ({pipe: await triggerSlash(cmd)}),
        get extensionSettings() { return extensionSettings; },
        set extensionSettings(value) { extensionSettings = value || {}; },
        saveSettingsDebounced: () => insertOrAssignVariables({extensionSettings}, {type: 'character'})
    };
    const sillyTavern = Object.defineProperties({getContext: () => context}, Object.getOwnPropertyDescriptors(context));

    const api = {
        builtin,
        getTavernHelperVersion, getFrontendVersion: getTavernHelperVersion, getTavernVersion, getTavernHelperExtensionId,
        getCurrentCharacterName, getCurrentPersonaName,
        getCharWorldbookNames, getChatWorldbookName, getGlobalWorldbookNames, getWorldbookNames, getWorldbook,
        getCharLorebooks: getCharWorldbookNames, getCurrentCharPrimaryLorebook, getLorebooks: getWorldbookNames,
        getChatLorebook: getChatWorldbookName, getLorebookEntries,
        getLorebookSettings: () => ({selected_global_lorebooks: getGlobalWorldbookNames()}),
        getScriptButtons, replaceScriptButtons, updateScriptButtonsWith, appendInexistentScriptButtons,
        getCurrentChatId, getButtonEvent, getIframeName, setChatMessages, getChatMessages,
        getCurrentMessageId, getMessageId: getCurrentMessageId, getLastMessageId,
        registerVariableSchema, getVariables, replaceVariables, updateVariablesWith,
        insertOrAssignVariables, insertVariables, deleteVariable,
        getAllVariables: () => ({
            ...getVariables({type: 'global'}), ...getVariables({type: 'preset'}),
            ...getVariables({type: 'character'}), ...(window.getScriptId ? getVariables({type: 'script'}) : {}),
            ...getVariables(), ...getVariables(currentMessage())
        }),
        substitudeMacros, substituteMacros: substitudeMacros, triggerSlash, triggerSlashWithResult: triggerSlash,
        createChatMessages, errorCatched, initializeGlobal, waitGlobalInitialized,
        tavern_events: events, iframe_events: iframeEvents,
        eventOn, eventOnButton, eventOnce, eventRemoveListener, eventEmit: emitToChat, eventEmitAndWait: emitToChat,
        eventMakeFirst, eventMakeLast, eventClearEvent, eventClearListener, eventClearAll
    };

    Object.assign(window, api, {TavernHelper: api, SillyTavern: sillyTavern});

    function extend(extra) {
        Object.assign(api, extra);
        Object.assign(window, extra);
    }

    function scriptApi(id, name) {
        const local = option => option && option.type === 'script' && !option.script_id ? {...option, script_id: id} : option;
        return {
            ...api,
            getButtonEvent: name => buttonEvent(id, name),
            eventOnButton: (name, fn) => eventOn(buttonEvent(id, name), fn),
            getScriptButtons: () => getScriptButtons(id),
            replaceScriptButtons: list => replaceScriptButtons(list, id),
            updateScriptButtonsWith: fn => updateScriptButtonsWith(fn, id),
            appendInexistentScriptButtons: list => appendInexistentScriptButtons(list, id),
            getScriptId: () => id,
            getScriptName: () => name,
            getIframeName: () => 'TH-script--' + name + '--' + id,
            getVariables: opt => getVariables(local(opt)),
            replaceVariables: (v, opt) => replaceVariables(v, local(opt)),
            updateVariablesWith: (fn, opt) => updateVariablesWith(fn, local(opt)),
            insertOrAssignVariables: (v, opt) => insertOrAssignVariables(v, local(opt)),
            insertVariables: (v, opt) => insertVariables(v, local(opt)),
            deleteVariable: (key, opt) => deleteVariable(key, local(opt))
        };
    }

    return {api, extend, fill, getVariables, replaceVariables, substitudeMacros, expandMacros, scriptApi};
}
