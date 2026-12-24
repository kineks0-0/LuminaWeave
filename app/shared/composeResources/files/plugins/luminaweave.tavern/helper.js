// 酒馆助手适配层：依赖酒馆运行时，提供变量作用域、消息、世界书、宏、Slash 与 TavernHelper/SillyTavern 接口。
function createTavernHelper(rt) {
    const {
        clone, index, getCurrentMessageId, getLastMessageId, messageIndex, scopeKey,
        events, iframeEvents, getIframeName, errorCatched, eventOn, eventOnce, eventMakeFirst, eventMakeLast,
        eventRemoveListener, eventClearListener, eventClearEvent, eventClearAll, emitToChat,
        initializeGlobal, waitGlobalInitialized, action
    } = rt;

    function getVariables(option = {}) {
        const state = rt.state;
        if (option.type === 'message') return clone(state.messages[messageIndex(option)]?.data || {});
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

    function variable(op, key, value, global, args = {}, snapshot) {
        if (!key) throw Error('缺少变量名');
        const state = snapshot || rt.state;
        const vars = global ? state.scopes?.global || {} : state.variables || {};
        const own = Object.prototype.hasOwnProperty.call(vars, key);
        let old = own ? vars[key] : undefined;
        let result = value;
        if (op === 'has' || op === 'exists') return own;
        if (args.index !== undefined && (op === 'get' || op === 'set')) {
            try {
                const index = isNaN(Number(args.index)) ? args.index : Number(args.index);
                const obj = JSON.parse(old ?? 'null') ?? (typeof index === 'number' ? [] : {});
                if (op === 'get') {
                    old = obj[index];
                    if (typeof old === 'object') old = JSON.stringify(old);
                } else {
                    obj[index] = args.as === 'number' ? Number(value) : args.as === 'boolean' ? /^(true|1|yes|on)$/i.test(value) : value;
                    value = JSON.stringify(obj);
                }
            } catch (_) { return op === 'get' ? old ?? '' : value; }
        }
        const current = old?.trim?.() === '' || isNaN(Number(old)) ? old || '' : Number(old);
        if (op === 'get') return current;
        if (['add', 'inc', 'dec'].includes(op)) {
            const delta = op === 'add' ? value : op === 'inc' ? 1 : -1;
            let array;
            if (typeof current === 'string' && current.trimStart().startsWith('[')) {
                try { array = JSON.parse(current); } catch (_) {}
            }
            if (Array.isArray(array)) {
                array.push(delta);
                result = array;
                value = JSON.stringify(array);
            } else result = value = isNaN(Number(current)) || isNaN(Number(delta))
                ? String(current || '') + delta : Number(current) + Number(delta);
        }
        const next = {...vars, [key]: value};
        if (op === 'flush' || op === 'delete') { delete next[key]; result = ''; }
        if (!snapshot) replaceVariables(next, {type: global ? 'global' : 'chat'});
        else if (global) snapshot.scopes = {...snapshot.scopes, global: next};
        else snapshot.variables = next;
        return result;
    }

    function expandMacros(text, snapshot) {
        if (snapshot) snapshot = {...snapshot};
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
        return expandTyped(String(text))
            .replace(/\{\{(set|add|get|inc|dec|has|flush|delete)(global)?var::([^{}:]+)(?:::([^{}]*))?\}\}/gi,
                (token, act, global, name, value) => {
                    const op = act.toLowerCase();
                    if (['set','add'].includes(op) && value === undefined) return token;
                    const result = variable(op, name.trim(), value, !!global, {}, snapshot);
                    return op === 'set' || op === 'add' ? '' : String(result);
                })
            .replace(/\{\{(user|char|lastMessageId|lastMessage|lastUserMessage|lastCharMessage|messageId)\}\}/gi,
                (_, token) => names[token.toLowerCase()])
            .replace(/<(user|char)>/gi, (match, token) => {
                const value = names[token.toLowerCase()];
                return value == null ? match : String(value);
            });
    }
    const substitudeMacros = text => expandMacros(text);

    const messageData = i => rt.messageVariables
        ? rt.messageVariables({type: 'message', message_id: i})
        : clone(rt.state.messages[i].data);

    const roleOf = m => m.role || (m.user ? 'user' : 'assistant');
    const clamp = (i, max) => Math.max(0, Math.min(i, max));
    function variants(m, i) {
        const opening = i === 0 && !m.swipes && rt.state.swipes;
        const swipe_id = m.swipe_id ?? (opening ? rt.state.swipe : 0) ?? 0;
        const swipes = (m.swipes || opening || [m.text]).slice();
        swipes[swipe_id] = m.text;
        const swipes_data = swipes.map((_, n) => n === swipe_id ? messageData(i) : clone(m.swipes_data?.[n] || {}));
        const swipes_info = swipes.map((_, n) => clone((n === swipe_id ? m.extra : m.swipes_info?.[n]) || {}));
        return {swipe_id, swipes, swipes_data, swipes_info};
    }

    function getChatMessages(range = 'all', options = {}) {
        const spec = substitudeMacros(range).trim();
        const match = /^(-?\d+)(?:\s*-\s*(-?\d+))?$/.exec(spec);
        if (!match && spec !== 'all') return [];
        const last = getLastMessageId();
        const a = match ? clamp(index(match[1]), last) : 0;
        const b = match ? clamp(index(match[2] ?? match[1]), last) : last;
        const result = [];
        for (let i = Math.min(a,b); i <= Math.max(a,b); i++) {
            const m = rt.state.messages[i];
            if (!m) continue;
            const role = roleOf(m), is_hidden = !!m.is_hidden;
            if (options.role && options.role !== 'all' && options.role !== role) continue;
            if (options.hide_state && options.hide_state !== 'all' && (options.hide_state === 'hidden') !== is_hidden) continue;
            const row = {message_id: i, name: m.name, role, is_hidden, ...variants(m, i)};
            if (!options.include_swipes) {
                row.message = m.text ?? '';
                row.data = row.swipes_data[row.swipe_id];
                row.extra = row.swipes_info[row.swipe_id];
                delete row.swipes_info;
            }
            result.push(row);
        }
        return result;
    }

    // 同一次点击的多条写入按调用顺序提交，await 后可以立即查询新楼层。
    function spliceRows(at, remove, rows) {
        const messages = rt.state.messages;
        const old = remove === 1 && rows.length === 1 ? messages[at] : null;
        const next = rows.map(row => {
            const m = {...old, ...clone(row)};
            if (!['user', 'assistant', 'system'].includes(m.role) || typeof m.text !== 'string') throw Error('无效的消息');
            m.user = m.role === 'user';
            m.name ??= m.user ? rt.state.user : m.role === 'system' ? 'system' : rt.state.character;
            m.data ??= {};
            if (m.data.stat_data !== undefined) m.data.stat_data = rt.validateStat(m.data.stat_data, at);
            return m;
        });
        const batch = action();
        if (batch.messages) {
            const shifted = {};
            for (const [key, value] of Object.entries(batch.messages)) {
                const i = Number(key);
                if (i < at || i >= at + remove) shifted[i < at ? i : i + rows.length - remove] = value;
                else if (next.length && !rows[0].data) shifted[i] = value;
            }
            batch.messages = shifted;
        }
        if (typeof batch.send === 'string') batch.send = [{at: messages.length - 1, remove: 0, rows: [{role:'user', text:batch.send}]}];
        if (batch.send == null && at === messages.length && !remove && rows.length === 1 && rows[0].role === 'user'
            && Object.keys(rows[0]).every(k => k === 'role' || k === 'text')) batch.send = rows[0].text;
        else (batch.send ??= []).push({at, remove, rows});
        rt.splice(at, remove, next);
    }

    function createRows(messages, options = {}) {
        const n = rt.state.messages.length;
        const target = options.insert_at ?? options.insert_before ?? 'end';
        const at = target === 'end' ? n : clamp(index(target), n);
        if (!Number.isInteger(at)) throw Error('无效的插入楼层');
        if (messages.length) spliceRows(at, 0, messages.map(({role, message, content, name, is_hidden, data, extra}) =>
            clone({role, text: message ?? content, name, is_hidden, data, extra})));
        return at;
    }
    function createChatMessages(messages, options) {
        const at = createRows(messages, options);
        for (let i = at; i < at + messages.length; i++) rt.state.messages[i].announced = true;
        return rt.created(at, messages);
    }
    async function deleteChatMessages(ids) {
        for (const i of [...new Set(ids.map(index))].sort((a,b) => b-a)) {
            if (rt.state.messages[i]) spliceRows(i, 1, []);
        }
    }
    async function setChatMessages(changes) {
        const state = rt.state;
        const merged = new Map();
        for (const row of changes) {
            const i = index(row.message_id);
            if (state.messages[i]) merged.set(i, {...merged.get(i), ...row});
        }
        for (const [i, row] of merged) {
            const m = state.messages[i];
            const {message, role, name, is_hidden, data, extra} = row;
            if (i === 0 && !m.swipes && state.swipes?.[row.swipe_id] != null && Object.keys(row).length === 2) {
                action().opening = row.swipe_id;
                continue;
            }
            if (data && Object.keys(row).length === 2) {
                replaceVariables(data, {type:'message', message_id:i});
                continue;
            }
            const patch = clone({role: role ?? roleOf(m), name, is_hidden, text:message, data, extra});
            if (message != null && m.swipes) {
                patch.swipes = m.swipes.slice();
                patch.swipes[m.swipe_id || 0] = message;
            }
            if (message == null && !data && ['swipe_id','swipes','swipes_data','swipes_info'].some(key => key in row)) {
                const current = variants(m,i);
                const size = Math.max(row.swipes?.length || 0, row.swipes_data?.length || 0, row.swipes_info?.length || 0) || current.swipes.length;
                const id = patch.swipe_id = clamp(row.swipe_id ?? current.swipe_id, size - 1);
                for (const key of ['swipes','swipes_data','swipes_info']) {
                    patch[key] = Array.from({length:size}, (_, n) => (row[key] || current[key])[n] ?? (key === 'swipes' ? '' : {}));
                }
                patch.text = patch.swipes[id];
                patch.data = patch.swipes_data[id];
                patch.extra = patch.swipes_info[id];
            }
            spliceRows(i, 1, [patch]);
        }
    }

    const booksOf = source => (rt.state.books || []).filter(b => b.sources.includes(source)).map(b => b.name);
    function getCharWorldbookNames() {
        const [primary = null, ...additional] = booksOf('Character');
        return {primary, additional};
    }
    const getGlobalWorldbookNames = () => booksOf('Global');
    const getChatWorldbookName = () => booksOf('Chat')[0] || null;
    const getWorldbookNames = () => (rt.state.books || []).map(b => b.name);
    function linkedBook(name) {
        const book = (rt.state.books || []).find(b => b.name === name);
        if (!book) throw Error('未关联此世界书');
        return book;
    }
    function asKey(key) {
        const pattern = /^\/(.+)\/([a-z]*)$/i.exec(key);
        if (pattern) try { return new RegExp(pattern[1], pattern[2]); } catch (_) {}
        return key;
    }
    async function getWorldbook(name) {
        const rows = clone(linkedBook(name).entries);
        for (const row of rows) {
            if (row.strategy?.keys) row.strategy.keys = row.strategy.keys.map(asKey);
            const secondary = row.strategy?.keys_secondary;
            if (secondary) secondary.keys = secondary.keys.map(asKey);
        }
        return rows;
    }
    async function replaceWorldbook(name, entries) {
        const book = linkedBook(name);
        const ids = new Set();
        const rows = entries.map(row => {
            let uid = row.uid ?? Math.floor(Math.random() * 2147483647);
            for (let i = 1; ids.has(uid); i++) uid = (uid + i*i) % 2147483647;
            ids.add(uid);
            const s = row.strategy || {}, secondary = s.keys_secondary || {};
            return {
                ...row, uid, name: row.name ?? '', enabled: row.enabled ?? true, content: row.content ?? '',
                strategy: {type: s.type ?? 'constant', keys: (s.keys || []).map(String),
                    keys_secondary: {logic: secondary.logic ?? 'and_any', keys: (secondary.keys || []).map(String)},
                    scan_depth: s.scan_depth ?? 'same_as_global'},
                position: {type:'at_depth', role:'system', depth:4, order:100, ...row.position},
                probability: row.probability ?? 100,
                recursion: {prevent_incoming:false, prevent_outgoing:false, delay_until:null, ...row.recursion},
                effect: {sticky:null, cooldown:null, delay:null, ...row.effect}
            };
        });
        const encoded = clone(rows);
        if (JSON.stringify(book.entries) === JSON.stringify(encoded)) return;
        book.entries = encoded;
        (action().books ||= Object.create(null))[name] = encoded;
    }
    async function updateWorldbookWith(name, updater) {
        await replaceWorldbook(name, await updater(await getWorldbook(name)));
        return getWorldbook(name);
    }
    async function createWorldbookEntries(name, rows) {
        const worldbook = await updateWorldbookWith(name, old => [...old, ...rows]);
        return {worldbook, new_entries: worldbook.slice(worldbook.length - rows.length)};
    }
    async function deleteWorldbookEntries(name, predicate) {
        const deleted_entries = [];
        const worldbook = await updateWorldbookWith(name, old => old.filter((row, i) => {
            if (!predicate(row, i, old)) return true;
            deleted_entries.push(row);
            return false;
        }));
        return {worldbook, deleted_entries};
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
        let pipe = '';
        const locals = new Map();
        const calls = String(command).match(/(?:\\.|"(?:\\.|[^"\\])*"|[^|\\"])+/gs) || [];
        const expand = text => substitudeMacros(text.replace(/\{\{pipe\}\}/gi, () => pipe)
            .replace(/\{\{var::([^{}]+)\}\}/gi, (_, key) => locals.get(key.trim()) ?? ''))
            .replace(/\\([|{}"\\])/g, '$1');
        for (const call of calls) {
            const match = /^\/([\w-]+)(?:\s+([\s\S]*))?$/.exec(call.trim());
            if (!match) throw Error('无效的酒馆命令');
            const name = match[1].toLowerCase().replace(/chatvar$/, 'var');
            let raw = match[2] || '';
            const args = {};
            let param;
            while ((param = /^(\w+)=(?:"((?:\\.|[^"\\])*)"|(\S+))\s*/.exec(raw))) {
                args[param[1]] = expand(param[2] ?? param[3]);
                raw = raw.slice(param[0].length);
            }
            const value = raw ? expand(raw.replace(/^"([\s\S]*)"$/, '$1')) : pipe;
            const cmd = /^(set|add|get|inc|dec|flush|delete|has)(global)?var$/.exec(name);
            if (cmd) {
                const key = args.key || args.name || (!['set','add'].includes(cmd[1]) && value);
                pipe = String(variable(cmd[1], key, value, !!cmd[2], args));
            } else if (name === 'let' || name === 'var') {
                const [key, ...rest] = args.key ? [args.key, value] : value.split(/\s+/);
                if (name === 'let' || rest.length) locals.set(key, rest.join(' '));
                pipe = locals.get(key) ?? '';
            } else if (name === 'pass') pipe = value;
            else if (name === 'echo') { console.info(value); pipe = value; }
            else if (name === 'setinput' || name === 'input') { fill(value); pipe = value; }
            else if (name === 'trigger') { action().trigger = true; pipe = ''; }
            else if (name === 'send' || name === 'sendas' || name === 'sys') {
                const role = name === 'send' ? 'user' : name === 'sys' ? 'system' : 'assistant';
                createRows([{role, message: value, name: args.name}], {insert_at: args.at});
                pipe = args.return === 'string' ? value : '';
            } else throw Error('不支持此酒馆命令 /' + name);
        }
        return pipe;
    }

    const getTavernHelperVersion = () => '4.13.1';
    const getTavernVersion = () => '1.19.0';
    const getTavernHelperExtensionId = () => 'third-party/JS-Slash-Runner';
    const getCurrentCharacterName = () => rt.state.character;
    const getCurrentPersonaName = () => rt.state.user;
    const getCurrentCharPrimaryLorebook = () => getCharWorldbookNames().primary;
    const eventOnButton = (name, fn) => eventOn(getButtonEvent(name), fn);
    const builtin = {
        duringGenerating: rt.duringGenerating,
        uuidv4: () => typeof crypto !== 'undefined' && crypto.randomUUID
            ? crypto.randomUUID()
            : 'xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx'.replace(/[xy]/g, c => {
                const r = Math.random() * 16 | 0;
                return (c === 'x' ? r : (r & 3 | 8)).toString(16);
            }),
        copyText: text => typeof navigator !== 'undefined' && navigator.clipboard
            ? navigator.clipboard.writeText(String(text)) : Promise.resolve()
    };

    function variableApi(global) {
        return {
            get: (key, args) => variable('get', key, undefined, global, args),
            set: (key, value, args) => variable('set', key, value, global, args),
            add: (key, value) => variable('add', key, value, global),
            inc: key => variable('inc', key, 1, global), dec: key => variable('dec', key, -1, global),
            has: key => variable('has', key, undefined, global),
            del: key => variable('delete', key, undefined, global)
        };
    }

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
                const {swipe_id, swipes, swipes_data, swipes_info} = variants(m,i);
                return {
                    name: m.name, mes: m.text, is_user: m.user, is_system: !!m.is_hidden, swipe_id, swipes,
                    variables: swipes_data, swipe_info: swipes_info, extra: swipes_info[swipe_id]
                };
            });
        },
        get chatMetadata() { return {variables: getVariables()}; },
        variables: {local: variableApi(false), global: variableApi(true)},
        substituteParams: substitudeMacros, sendMessageAsUser: text => createChatMessages([{role: 'user', message: text}]),
        executeSlashCommandsWithOptions: async cmd => ({pipe: await triggerSlash(cmd)}),
        get extensionSettings() { return extensionSettings; },
        set extensionSettings(value) { extensionSettings = value || {}; },
        saveSettingsDebounced: () => insertOrAssignVariables({extensionSettings}, {type: 'character'})
    };
    const sillyTavern = Object.defineProperties({getContext: () => context}, Object.getOwnPropertyDescriptors(context));

    function allVariables(id) {
        const result = {...getVariables({type: 'global'}), ...getVariables({type: 'character'})};
        if (id) Object.assign(result, getVariables({type: 'script', script_id: id}));
        Object.assign(result, getVariables());
        if (!id && rt.messageId != null) {
            const end = getCurrentMessageId();
            for (let i = 0; i <= end; i++) Object.assign(result, rt.state.messages[i].data);
        }
        return clone(result);
    }

    const api = {
        builtin,
        getTavernHelperVersion, getFrontendVersion: getTavernHelperVersion, getTavernVersion, getTavernHelperExtensionId,
        getCurrentCharacterName, getCurrentPersonaName,
        getCharWorldbookNames, getChatWorldbookName, getGlobalWorldbookNames, getWorldbookNames, getWorldbook,
        replaceWorldbook, updateWorldbookWith, createWorldbookEntries, deleteWorldbookEntries,
        getCharLorebooks: getCharWorldbookNames, getCurrentCharPrimaryLorebook, getLorebooks: getWorldbookNames,
        getChatLorebook: getChatWorldbookName, getLorebookEntries,
        getLorebookSettings: () => ({selected_global_lorebooks: getGlobalWorldbookNames()}),
        getScriptButtons, replaceScriptButtons, updateScriptButtonsWith, appendInexistentScriptButtons,
        getCurrentChatId, getButtonEvent, getIframeName, setChatMessages, getChatMessages,
        getCurrentMessageId, getMessageId: getCurrentMessageId, getLastMessageId,
        registerVariableSchema, getVariables, replaceVariables, updateVariablesWith,
        insertOrAssignVariables, insertVariables, deleteVariable,
        getAllVariables: () => allVariables(scriptId()),
        substitudeMacros, substituteMacros: substitudeMacros, triggerSlash, triggerSlashWithResult: triggerSlash,
        createChatMessages, deleteChatMessages, errorCatched, initializeGlobal, waitGlobalInitialized,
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
        const scoped = rt.eventsFor(() => id);
        const scopedContext = Object.create(context);
        scopedContext.eventSource = {
            ...context.eventSource, on: scoped.eventOn, once: scoped.eventOnce,
            removeListener: scoped.eventRemoveListener, off: scoped.eventRemoveListener,
            makeFirst: scoped.eventMakeFirst, makeLast: scoped.eventMakeLast
        };
        const tavern = Object.create(scopedContext);
        tavern.getContext = () => scopedContext;
        return {
            SillyTavern: tavern,
            ...api, ...scoped,
            getAllVariables: () => allVariables(id),
            getButtonEvent: name => buttonEvent(id, name),
            eventOnButton: (name, fn) => scoped.eventOn(buttonEvent(id, name), fn),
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
