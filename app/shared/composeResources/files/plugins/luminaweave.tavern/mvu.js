// MVU 变量引擎：依赖酒馆运行时与酒馆助手，负责 [initvar]、更新指令/JSONPatch、Zod 校验与楼层重放。
function createTavernMvu(rt, helper) {
    const {
        clone, getCurrentMessageId, currentMessage, messageIndex,
        listeners, eventEmit, initializeGlobal
    } = rt;
    const {getVariables, replaceVariables, expandMacros} = helper;

    const mvuEvents = {
        VARIABLE_INITIALIZED: 'mag_variable_initialized',
        VARIABLE_UPDATE_STARTED: 'mag_variable_update_started',
        COMMAND_PARSED: 'mag_command_parsed',
        VARIABLE_UPDATE_ENDED: 'mag_variable_update_ended',
        BEFORE_MESSAGE_UPDATE: 'mag_before_message_update',
        SINGLE_VARIABLE_UPDATED: 'mag_variable_updated'
    };
    const mvuHookEvents = [
        mvuEvents.VARIABLE_INITIALIZED,
        mvuEvents.VARIABLE_UPDATE_STARTED,
        mvuEvents.COMMAND_PARSED,
        mvuEvents.SINGLE_VARIABLE_UPDATED,
        mvuEvents.VARIABLE_UPDATE_ENDED,
        mvuEvents.BEFORE_MESSAGE_UPDATE
    ];
    const hasListener = name => {
        const list = listeners.get(name);
        return Boolean(list && list.size > 0);
    };
    const hasMvuListeners = () => mvuHookEvents.some(hasListener);
    const isVwd = value => Array.isArray(value) && value.length === 2 && typeof value[1] === 'string' && !Array.isArray(value[0]);
    const opAlias = {remove: 'delete', unset: 'delete', assign: 'insert', push: 'insert'};
    const parsedCommandsSet = new WeakSet();
    const notifiedInit = new WeakSet();
    const notifiedUpdate = new WeakSet();
    let initializedEmitted = false;

    function parseInitVar(text, snapshot) {
        const yaml = window.jsyaml;
        const wrapped = /<initvar\b[^>]*>([\s\S]*?)<\/initvar>/i.exec(text);
        const obj = yaml.load((wrapped ? wrapped[1] : text).trim().replace(/^```(?:yaml|json)?\s*|\s*```$/gi, ''), {schema: yaml.JSON_SCHEMA});
        if (!obj || typeof obj !== 'object' || Array.isArray(obj)) return null;
        const expandName = (match, token) => {
            const value = token.toLowerCase() === 'user' ? snapshot.user : snapshot.character;
            return value == null ? match : JSON.stringify(String(value)).slice(1, -1);
        };
        const expanded = JSON.stringify(obj)
            .replace(/\{\{(user|char)\}\}/gi, expandName)
            .replace(/<(user|char)>/gi, expandName);
        return JSON.parse(expanded);
    }

    // 初始状态只作为读取时的默认值，加载网页不会把它写入聊天记录。
    function initialVariables(snapshot) {
        let initial;
        for (const text of snapshot.initvars || []) {
            try {
                const obj = parseInitVar(text, snapshot);
                if (obj) initial = window._.merge(initial || {}, obj);
            } catch (error) {
                console.warn('[initvar] 解析失败', error.mark ? error.mark.line + 1 : error.name);
            }
        }
        return initial;
    }

    // 旧版 MVU 命令只解析数据参数，不执行回复里的 JavaScript。
    function legacyCommands(text) {
        const calls = /_\.(set|add|assign|insert|remove|delete|unset|push)\s*\(/g;
        const result = [];
        let match;
        while ((match = calls.exec(text))) {
            let quote, end = calls.lastIndex;
            for (; end < text.length; end++) {
                const ch = text[end];
                if (quote) {
                    if (ch === '\\') end++;
                    else if (ch === quote) quote = null;
                } else if (ch === '"' || ch === "'") quote = ch;
                else if (ch === ')') break;
            }
            if (end === text.length) throw Error('未闭合的命令');
            const args = window.jsyaml.load('[' + text.slice(calls.lastIndex, end) + ']', {schema: window.jsyaml.JSON_SCHEMA});
            let tail = end + 1;
            if (text[tail] === ';') tail++;
            const note = /^\s*\/\/([^\r\n]*)/.exec(text.slice(tail));
            const reason = note ? note[1].trim() : '';
            if (note) tail += note[0].length;
            const cmd = {type: opAlias[match[1]] || match[1], full_match: text.slice(match.index, tail), args, reason};
            parsedCommandsSet.add(cmd);
            result.push(cmd);
            calls.lastIndex = tail;
        }
        return result;
    }

    function parseLiteral(value) {
        if (typeof value !== 'string') return value;
        const trimmed = value.trim();
        if (trimmed === 'true') return true;
        if (trimmed === 'false') return false;
        if (trimmed === 'null') return null;
        if (trimmed === 'undefined') return undefined;
        try { return JSON.parse(trimmed); } catch (_) { /* 尝试 YAML 标量。 */ }
        if (trimmed.startsWith("'") && trimmed.endsWith("'")) {
            try { return window.jsyaml.load(trimmed, {schema: window.jsyaml.JSON_SCHEMA}); } catch (_) {}
        }
        return value;
    }

    function trimPath(raw) {
        const parsed = parseLiteral(raw);
        const text = typeof parsed === 'string' ? parsed : String(raw == null ? '' : raw);
        return text.replace(/^[\\"'` ]*(.*?)[\\"'` ]*$/, '$1');
    }

    function coerceNumber(before, value) {
        return typeof before === 'number' && value !== null && typeof value === 'string' &&
            value.trim() !== '' && Number.isFinite(Number(value))
            ? Number(value) : value;
    }

    function applyCommand(stat, cmd) {
        const _ = window._;
        const rawType = cmd.type || cmd.op;
        const type = opAlias[rawType] || rawType;
        const isParsed = parsedCommandsSet.has(cmd);
        const rawArgs = cmd.args || [];
        if (!rawArgs.length) return stat;
        const args = isParsed ? rawArgs : rawArgs.map((arg, idx) => idx === 0 ? trimPath(arg) : parseLiteral(arg));
        const pathStr = isParsed ? String(args[0] == null ? '' : args[0]).replace(/^[\\"'` ]*(.*?)[\\"'` ]*$/, '$1') : args[0];
        const path = pathStr === '' ? [] : _.toPath(pathStr);
        if (path.some(key => ['__proto__', 'constructor', 'prototype'].includes(key))) throw Error('路径无效');
        const current = path.length ? _.get(stat, path) : stat;
        const value = args[args.length - 1];
        if (type === 'set' || type === 'add') {
            if (args.length < 2) throw Error('参数不足');
            if (current === undefined) {
                if (type === 'set') {
                    console.warn('MVU 变量不存在，已跳过', pathStr);
                    return stat;
                }
                throw Error('变量不存在');
            }
            const pair = isVwd(current);
            const before = pair ? current[0] : current;
            if (type === 'add' && (!Number.isFinite(before) || !Number.isFinite(Number(value)))) throw Error('无法相加');
            const next = type === 'add' ? before + Number(value) : coerceNumber(before, value);
            if (!path.length) return next;
            if (pair && !Array.isArray(next)) current[0] = next;
            else _.set(stat, path, next);
        } else if (type === 'insert') {
            if (Array.isArray(current)) current.splice(args.length === 3 ? Number(args[1]) : current.length, 0, value);
            else if (args.length === 3) _.set(stat, [...path, args[1]], value);
            else if (current && typeof current === 'object' && value && typeof value === 'object') _.merge(current, value);
            else throw Error('无法插入');
        } else if (type === 'delete') {
            const key = args.length === 1 ? path.pop() : args[1];
            const parent = path.length ? _.get(stat, path) : stat;
            if (Array.isArray(parent) && /^\d+$/.test(String(key))) parent.splice(Number(key), 1);
            else if (parent) delete parent[key];
        } else if (type === 'move') {
            const to = _.toPath(String(args[1] == null ? '' : args[1]));
            if (to.some(key => ['__proto__', 'constructor', 'prototype'].includes(key))) throw Error('路径无效');
            if (current !== undefined && to.length) {
                _.set(stat, to, current);
                const key = path.pop();
                const parent = path.length ? _.get(stat, path) : stat;
                if (Array.isArray(parent) && /^\d+$/.test(String(key))) parent.splice(Number(key), 1);
                else if (parent) delete parent[key];
            }
        }
        return stat;
    }

    function applyPatch(stat, op) {
        const copy = {...op};
        if (copy.op === 'insert') copy.op = 'add';
        if (copy.op === 'move' && copy.to) copy.path = copy.to;
        if (copy.op === 'delta') {
            const current = window.jsonpatch.getValueByPointer(stat, copy.path);
            const pair = isVwd(current);
            const before = pair ? current[0] : current;
            if (!Number.isFinite(before) || !Number.isFinite(Number(copy.value))) throw Error('delta');
            if (pair) {
                current[0] = before + Number(copy.value);
                return stat;
            }
            copy.op = 'replace';
            copy.value = before + Number(copy.value);
        }
        if (copy.op === 'replace' && !Array.isArray(copy.value)) {
            const current = window.jsonpatch.getValueByPointer(stat, copy.path);
            if (isVwd(current)) {
                current[0] = coerceNumber(current[0], copy.value);
                return stat;
            }
        }
        return window.jsonpatch.applyOperation(stat, copy, true).newDocument;
    }

    function parseBlock(text) {
        const patchTag = /<json_?patch\b[^>]*>([\s\S]*?)<\/json_?patch>/gi;
        const patches = [];
        let hasPatchTag = false, match;
        while ((match = patchTag.exec(text))) {
            hasPatchTag = true;
            const raw = match[1].trim().replace(/^```(?:json)?\s*|\s*```$/gi, '');
            if (!raw) continue;
            const ops = JSON.parse(raw);
            if (!Array.isArray(ops)) throw Error('JSONPatch');
            // 点路径补丁由 COMMAND_PARSED 监听器（自定义范式脚本）接管。
            const isPointer = value => typeof value === 'string' && (value === '' || value.startsWith('/'));
            if (ops.every(op => op && typeof op === 'object' && (isPointer(op.path) || (op.op === 'move' && isPointer(op.to))))) {
                patches.push(...ops);
            }
        }
        const cleaned = text
            .replace(/<Analysis\b[^>]*>[\s\S]*?<\/Analysis>/gi, '')
            .replace(/<initvar\b[^>]*>[\s\S]*?<\/initvar>/gi, '')
            .replace(/<json_?patch\b[^>]*>[\s\S]*?<\/json_?patch>/gi, '')
            .replace(/<!--[\s\S]*?-->/g, '')
            .trim()
            .replace(/^```(?:json)?\s*|\s*```$/gi, '');
        if (!hasPatchTag && cleaned.startsWith('[')) {
            const ops = JSON.parse(cleaned);
            if (!Array.isArray(ops)) throw Error('JSONPatch');
            return {legacy: [], patches: ops};
        }
        return {legacy: legacyCommands(cleaned), patches};
    }

    let schema;
    const manualData = new WeakMap();
    function validate(stat, floor) {
        if (!schema) return stat;
        try {
            const result = schema.safeParse(stat);
            if (result.success) return result.data;
            for (const issue of result.error.issues) {
                console.warn('MVU Zod', floor, ['stat_data', ...issue.path].join('.'), issue.code);
            }
        } catch (error) {
            console.warn('MVU Zod', floor, 'stat_data', error.name);
        }
        throw new Error('MVU 变量校验未通过');
    }

    function registerMvuSchema(value) {
        const validator = typeof value === 'function' ? value() : value;
        if (!validator || typeof validator.safeParse !== 'function') throw TypeError('需要 Zod Schema');
        schema = validator;
        frames = prepareMessages(rt.state);
    }

    // display_data 和 delta_data 从相邻楼层派生，不随网页写入重复保存整棵变量树。
    function withChanges(data, before) {
        if (!data.stat_data || !window._) return data;
        const delta = {};
        const formatVal = v => typeof v === 'string' ? v : JSON.stringify(v);
        function compare(prev, next, path) {
            if (window._.isEqual(prev, next)) return;
            if (window._.isPlainObject(prev) && window._.isPlainObject(next)) {
                for (const key of new Set([...Object.keys(prev), ...Object.keys(next)])) compare(prev[key], next[key], [...path, key]);
            } else if (path.length) {
                const oldVal = isVwd(prev) ? prev[0] : prev;
                const newVal = isVwd(next) ? next[0] : next;
                if (window._.isEqual(oldVal, newVal)) return;
                window._.set(delta, path, formatVal(oldVal) + '->' + formatVal(newVal));
            }
        }
        compare(before || data.stat_data, data.stat_data, []);
        if (!data.delta_data) Object.defineProperty(data, 'delta_data', {value: delta, writable: true, configurable: true});
        if (!data.display_data) Object.defineProperty(data, 'display_data', {
            value: window._.merge(clone(data.stat_data), delta), writable: true, configurable: true
        });
        return data;
    }

    async function emitSingleUpdates(beforeStat, nextStat, statRef) {
        const walk = async (prev, next, path) => {
            if (window._.isEqual(prev, next)) return;
            if (isVwd(prev) || isVwd(next)) {
                const oldVal = isVwd(prev) ? prev[0] : prev;
                const newVal = isVwd(next) ? next[0] : next;
                if (!window._.isEqual(oldVal, newVal)) {
                    await eventEmit(mvuEvents.SINGLE_VARIABLE_UPDATED, statRef, path, oldVal, newVal);
                }
            } else if (window._.isPlainObject(prev) && window._.isPlainObject(next)) {
                for (const key of new Set([...Object.keys(prev), ...Object.keys(next)])) {
                    await walk(prev[key], next[key], path ? path + '.' + key : key);
                }
            } else if (path) {
                await eventEmit(mvuEvents.SINGLE_VARIABLE_UPDATED, statRef, path, prev, next);
            }
        };
        await walk(beforeStat || {}, nextStat || {}, '');
    }

    // 一个更新块对应一次提交。解析或执行失败时保留先前的完整状态。
    function patchVariables(stat, text, floor, snapshot, applied) {
        const blocks = /<UpdateVariable\b[^>]*>([\s\S]*?)<\/UpdateVariable>/gi;
        let block;
        while ((block = blocks.exec(text))) {
            try {
                const {legacy, patches} = parseBlock(expandMacros(block[1], snapshot));
                if (!legacy.length && !patches.length) continue;
                let next = clone(stat || {});
                for (const cmd of legacy) next = applyCommand(next, cmd);
                for (const op of patches) next = applyPatch(next, op);
                if (!next || typeof next !== 'object' || Array.isArray(next)) throw Error('stat_data');
                stat = validate(next, floor);
                if (applied) (applied[floor] || (applied[floor] = [])).push(block[0]);
            } catch (error) {
                console.warn('MVU 更新失败，保留原值', floor, error.name);
            }
        }
        return stat;
    }

    async function applyMessageUpdate(data, before, text, floor, snapshot, applied) {
        const source = text || '';
        const expanded = expandMacros(source, snapshot);
        if (!data.stat_data) data.stat_data = {};
        if (hasListener(mvuEvents.VARIABLE_UPDATE_STARTED)) {
            await eventEmit(mvuEvents.VARIABLE_UPDATE_STARTED, data, false);
        }
        const blocks = /<UpdateVariable\b[^>]*>([\s\S]*?)<\/UpdateVariable>/gi;
        let block;
        while ((block = blocks.exec(source))) {
            try {
                const {legacy, patches} = parseBlock(expandMacros(block[1], snapshot));
                if (hasListener(mvuEvents.COMMAND_PARSED)) {
                    await eventEmit(mvuEvents.COMMAND_PARSED, data, legacy, expanded);
                }
                if (!legacy.length && !patches.length) continue;
                let next = clone(data.stat_data || {});
                for (const cmd of legacy) next = applyCommand(next, cmd);
                for (const op of patches) next = applyPatch(next, op);
                if (!next || typeof next !== 'object' || Array.isArray(next)) throw Error('stat_data');
                data.stat_data = validate(next, floor);
                if (applied) (applied[floor] || (applied[floor] = [])).push(block[0]);
            } catch (error) {
                console.warn('MVU 更新失败，保留原值', floor, error.name);
            }
        }
        delete data.delta_data;
        delete data.display_data;
        withChanges(data, before.stat_data);
        if (hasListener(mvuEvents.SINGLE_VARIABLE_UPDATED) && window._) {
            await emitSingleUpdates(before.stat_data, data.stat_data, data.stat_data);
        }
        if (hasListener(mvuEvents.VARIABLE_UPDATE_ENDED)) {
            await eventEmit(mvuEvents.VARIABLE_UPDATE_ENDED, data, before);
            if (data.stat_data !== undefined) {
                try { data.stat_data = validate(data.stat_data, floor); }
                catch (_) { data.stat_data = before.stat_data; }
            }
        }
        if (hasListener(mvuEvents.BEFORE_MESSAGE_UPDATE)) {
            await eventEmit(mvuEvents.BEFORE_MESSAGE_UPDATE, {
                variables: data,
                message_id: floor,
                swipe_id: (snapshot && snapshot.swipe) || 0,
                message_content: expanded
            });
        }
        return data;
    }

    function prepareMessages(snapshot, provider, withHooks = false) {
        if (snapshot.prepared) return;
        let stat = initialVariables(snapshot);
        const messages = snapshot.messages || [];
        const first = messages[0];
        if (first && !first.user && !first.stopped && /<initvar\b/i.test(first.text || '')) {
            let override;
            const blocks = /<initvar\b[^>]*>[\s\S]*?<\/initvar>/gi;
            let match;
            while ((match = blocks.exec(first.text))) {
                try {
                    const parsed = parseInitVar(match[0], snapshot);
                    if (parsed) override = window._.merge(override || {}, parsed);
                } catch (error) {
                    console.warn('[initvar] 解析失败', error.mark ? error.mark.line + 1 : error.name);
                }
            }
            if (override) stat = override;
        }
        const changes = {}, applied = {};
        if (schema) {
            try { stat = validate(stat || {}, '[initvar]'); }
            catch (_) { stat = undefined; }
        }
        if (stat !== undefined) changes.initial = stat;
        function accept(i, m, before, updated, extras) {
            if (m.data.stat_data !== undefined) {
                try { stat = validate(m.data.stat_data, i); }
                catch (_) { m.data = {...m.data}; delete m.data.stat_data; }
            }
            if (stat !== before && (!window._ || !window._.isEqual(before, stat))) changes[i] = stat;
            if (stat !== undefined) {
                const merged = {...(extras || {}), ...m.data, stat_data: stat};
                if (updated && updated.delta_data) {
                    Object.defineProperty(merged, 'delta_data', {value: updated.delta_data, writable: true, configurable: true});
                }
                if (updated && updated.display_data) {
                    Object.defineProperty(merged, 'display_data', {value: updated.display_data, writable: true, configurable: true});
                }
                m.data = merged;
            }
        }
        function finish() {
            if (Object.keys(applied).length) changes.applied = applied;
            return changes;
        }
        const hasUpdates = messages.some(m => !m.user && !m.stopped && /<UpdateVariable\b/i.test(m.text || ''));
        const asyncHooks = withHooks && (hasUpdates || (stat !== undefined && hasListener(mvuEvents.VARIABLE_INITIALIZED)));
        if (provider || asyncHooks) return (async () => {
            let initExtras;
            if (withHooks && !provider && stat !== undefined && hasListener(mvuEvents.VARIABLE_INITIALIZED)) {
                const initData = {stat_data: clone(stat)};
                await eventEmit(mvuEvents.VARIABLE_INITIALIZED, initData, snapshot.swipe || 0);
                initializedEmitted = true;
                if (initData.stat_data !== undefined) {
                    try { stat = validate(initData.stat_data, '[initvar]'); }
                    catch (_) {}
                    changes.initial = stat;
                }
                const {stat_data: _ignored, ...rest} = initData;
                if (Object.keys(rest).length) initExtras = rest;
            }
            for (const [i, m] of messages.entries()) {
                const before = stat;
                if (!manualData.has(m)) manualData.set(m, m.data);
                m.data = manualData.get(m);
                let updated;
                if (!m.user && !m.stopped && /<UpdateVariable\b/i.test(m.text || '')) {
                    if (provider) {
                        // 角色卡显式发布的解析器独占这个更新块。失败时不能再用内置解析器处理一次。
                        try {
                            const data = await provider.parseMessage(m.text, {stat_data: clone(stat || {})});
                            if (data && data.stat_data) {
                                stat = validate(data.stat_data, i);
                                applied[i] = m.text.match(/<UpdateVariable\b[^>]*>[\s\S]*?<\/UpdateVariable>/gi) || [];
                            }
                        } catch (error) {
                            console.warn('角色卡 MVU 解析失败', i, error.name);
                        }
                    } else {
                        const base = {...(i === 0 ? initExtras : null), ...m.data, stat_data: clone(stat || {})};
                        const beforeData = clone(base);
                        updated = await applyMessageUpdate(base, beforeData, m.text, i, snapshot, applied);
                        if (!window._ || !window._.isEqual(before, updated.stat_data)) stat = updated.stat_data;
                        notifiedUpdate.add(m);
                    }
                }
                if (i === 0 && initExtras) notifiedInit.add(m);
                accept(i, m, before, updated, i === 0 ? initExtras : null);
            }
            return finish();
        })();
        for (const [i, m] of messages.entries()) {
            const before = stat;
            if (!manualData.has(m)) manualData.set(m, m.data);
            m.data = manualData.get(m);
            if (!m.user && !m.stopped && /<UpdateVariable\b/i.test(m.text || '')) {
                stat = patchVariables(stat, m.text, i, snapshot, applied);
            }
            accept(i, m, before);
        }
        return finish();
    }

    function mvuData(option = {}) {
        const state = rt.state;
        const data = getVariables(option);
        if (option.type !== 'message' || !data.stat_data) return data;
        const i = messageIndex(option);
        const raw = state.messages[i].data;
        const previous = i > 0 ? state.messages[i - 1].data.stat_data : state.initial || frames && frames.initial;
        const result = withChanges(data, previous);
        if (raw && raw.delta_data) Object.defineProperty(result, 'delta_data', {value: clone(raw.delta_data), writable: true, configurable: true});
        if (raw && raw.display_data) Object.defineProperty(result, 'display_data', {value: clone(raw.display_data), writable: true, configurable: true});
        return result;
    }

    const record = (data, category = 'stat') => data[category + '_data'];
    function getMvuVariable(data, path, option = {}) {
        const value = window._.get(record(data, option.category), path, option.default_value);
        return isVwd(value) ? value[0] : value;
    }

    async function setMvuVariable(data, path, value) {
        const old = getMvuVariable(data, path);
        const next = clone(data.stat_data);
        const field = window._.get(next, path);
        if (isVwd(field)) field[0] = value;
        else window._.set(next, path, value);
        data.stat_data = validate(next, getCurrentMessageId());
        await eventEmit(mvuEvents.SINGLE_VARIABLE_UPDATED, data.stat_data, path, old, getMvuVariable(data, path));
        return true;
    }

    async function reloadInitVar(data = {}) {
        const state = rt.state;
        const defaults = state.initial || initialVariables(state);
        if (!defaults) return false;
        const sources = data.initialized_lorebooks || (data.initialized_lorebooks = {});
        const names = state.initvarBooks || ['[initvar]'];
        if (names.every(name => name in sources)) return false;
        data.stat_data = validate(window._.merge(clone(defaults), data.stat_data || {}), '[initvar]');
        for (const name of names) sources[name] = [];
        await eventEmit(mvuEvents.VARIABLE_INITIALIZED, data, state.swipe || 0);
        return true;
    }

    function parsedCommands(text) {
        const ops = [], blocks = /<UpdateVariable\b[^>]*>([\s\S]*?)<\/UpdateVariable>/gi;
        let match;
        while ((match = blocks.exec(text))) {
            try { ops.push(...parseBlock(expandMacros(match[1], rt.state)).legacy); } catch (_) { /* 无效块不会生成命令。 */ }
        }
        return ops;
    }

    async function notifyVariables(data, before, text, floor) {
        withChanges(data, before.stat_data);
        if (hasListener(mvuEvents.VARIABLE_UPDATE_STARTED)) await eventEmit(mvuEvents.VARIABLE_UPDATE_STARTED, data, false);
        if (hasListener(mvuEvents.COMMAND_PARSED)) await eventEmit(mvuEvents.COMMAND_PARSED, data, parsedCommands(text || ''), expandMacros(text || '', rt.state));
        if (hasListener(mvuEvents.SINGLE_VARIABLE_UPDATED) && window._) {
            await emitSingleUpdates(before.stat_data, data.stat_data, data.stat_data);
        }
        await eventEmit(mvuEvents.VARIABLE_UPDATE_ENDED, data, before);
        if (hasListener(mvuEvents.BEFORE_MESSAGE_UPDATE)) {
            await eventEmit(mvuEvents.BEFORE_MESSAGE_UPDATE, {
                variables: data, message_id: floor, swipe_id: rt.state.swipe || 0, message_content: expandMacros(text || '', rt.state)
            });
        }
    }

    async function parseMessage(text, original) {
        const data = clone(original || getVariables(currentMessage()));
        const before = clone(data);
        return applyMessageUpdate(data, before, text, getCurrentMessageId(), rt.state);
    }

    // 面板直接使用该楼层的消息变量，已由卡片发布的 Mvu 保持原样。
    const builtinMvu = {
        events: mvuEvents, getMvuData: mvuData, setMvuData: replaceVariables, replaceMvuData: replaceVariables,
        getCurrentMvuData: () => mvuData(currentMessage()),
        replaceCurrentMvuData: async value => replaceVariables(value, currentMessage()),
        parseMessage, reloadInitVar, getMvuVariable, setMvuVariable, getRecordFromMvuData: record,
        isDuringExtraAnalysis: () => false
    };
    const cardProvider = () => window.Mvu && typeof window.Mvu.parseMessage === 'function' &&
        window.Mvu.parseMessage !== parseMessage ? window.Mvu : null;

    rt.validateStat = validate;
    rt.messageVariables = mvuData;
    helper.extend({registerMvuSchema});
    let frames = prepareMessages(rt.state);
    if (!window.Mvu) initializeGlobal('Mvu', builtinMvu);

    return {
        prepare(next) {
            const provider = cardProvider();
            if (!provider && !hasMvuListeners()) {
                frames = prepareMessages(next);
                return;
            }
            const result = prepareMessages(next, provider, !provider);
            if (result && typeof result.then === 'function') {
                return result.then(value => { frames = value; });
            }
            frames = result;
        },
        async activate() {
            const provider = cardProvider();
            if (provider || hasMvuListeners()) {
                frames = await prepareMessages(rt.state, provider, !provider);
            }
        },
        frames: () => frames,
        validateMessages(messages) {
            try {
                for (const [id, data] of Object.entries(messages)) {
                    if (data.stat_data !== undefined) validate(data.stat_data, id);
                }
                return true;
            } catch (_) { return false; }
        },
        onDomReady() {
            const state = rt.state;
            if (!initializedEmitted && state.messages && state.messages.length) {
                const i = getCurrentMessageId();
                if (i >= 0 && state.messages[i].data && state.messages[i].data.stat_data !== undefined) {
                    initializedEmitted = true;
                    eventEmit(mvuEvents.VARIABLE_INITIALIZED, state.messages[i].data, state.swipe || 0);
                }
            }
        },
        async onMessageDataChange(m, before, i) {
            if (!Object.keys(before.data).length && !notifiedInit.has(m)) {
                await eventEmit(mvuEvents.VARIABLE_INITIALIZED, m.data, rt.state.swipe || 0);
            }
            if (!notifiedUpdate.has(m)) {
                await notifyVariables(m.data, clone(before.data), m.text, i);
            }
        }
    };
}
