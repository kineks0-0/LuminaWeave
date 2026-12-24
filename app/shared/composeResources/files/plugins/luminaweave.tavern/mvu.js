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
    const isVwd = value => !schema && Array.isArray(value) && value.length === 2 && typeof value[1] === 'string' && !Array.isArray(value[0]);
    const notifiedInit = new WeakSet();
    const notifiedUpdate = new WeakSet();
    let initializedEmitted = false;

    const literal = raw => MvuOperations.literal(raw, true);
    function pathOf(raw) {
        const path = MvuOperations.unquote(raw).replace(/^(?:stat_data|status_current_variables)\./, '');
        const keys = window._.toPath(path);
        for (const key of keys) {
            MvuOperations.safeKey(key);
            if (key.startsWith('_')) throw Error('路径无效');
        }
        return keys;
    }

    // Zod 以完整快照校验每条命令。根对象合并回原值，只有显式删除才移除原有字段。
    function applyZod(stat, cmd, floor) {
        const _ = window._;
        const {type, args} = cmd;
        const path = pathOf(args[0]);
        let candidate = clone(stat);
        const current = path.length ? _.get(candidate, path) : candidate;
        let parsed;
        if (type === 'set' || type === 'add') {
            let value = literal(args[type === 'set' && args.length === 3 ? 2 : 1]);
            if (type === 'add') {
                if (typeof current !== 'number') throw Error('无法相加');
                value = current + Number(value);
            }
            if (path.length) _.set(candidate, path, value);
            else candidate = value;
        } else if (type === 'insert') {
            const key = args.length === 2 ? undefined : literal(args[1]);
            MvuOperations.safeKey(key);
            const value = literal(args.at(-1));
            function insert(target) {
                if (Array.isArray(target)) target.splice(args.length === 2 || key === '-' ? target.length : key, 0, value);
                else if (!_.isPlainObject(target)) throw Error('无法插入');
                else if (args.length === 2) _.assign(target, value);
                else target[String(key)] = value;
                return target;
            }
            if (current == null) {
                _.set(candidate, path, insert({}));
                const object = schema.safeParse(candidate);
                if (object.success) parsed = object.data;
                else _.set(candidate, path, insert([]));
            } else insert(current);
        } else if (type === 'delete' || type === 'move') {
            const from = type === 'delete' && args.length > 1
                ? pathOf(args.map(MvuOperations.unquote).join('.')) : path;
            if (type === 'move' && !_.has(candidate, from)) throw Error('移动路径无效');
            const parent = _.get(candidate, from.slice(0, -1));
            if (Array.isArray(parent)) _.pullAt(parent, Number(from.at(-1)));
            else _.unset(candidate, from);
            parsed = validate(candidate, floor);
            if (type === 'move') {
                _.set(parsed, pathOf(args[1]), literal(current));
                parsed = validate(parsed, floor);
            }
            if (!_.has(parsed, from)) _.unset(stat, from);
        } else throw Error('未知命令');
        return {...stat, ...(parsed ?? validate(candidate, floor))};
    }

    let schema, schemaFactory;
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

    function refreshSchema() {
        const validator = schemaFactory();
        if (!validator || typeof validator.safeParse !== 'function') throw TypeError('需要 Zod Schema');
        schema = window.z && validator instanceof window.z.ZodObject
            ? window.z.looseObject(validator.shape) : validator;
        if (window.z) helper.api.registerVariableSchema(window.z.object({stat_data: schema}), {type: 'message'});
    }

    function registerMvuSchema(value) {
        schemaFactory = typeof value === 'function' ? value : () => value;
        refreshSchema();
        frames = prepareMessages(rt.state);
    }

    // display_data 和 delta_data 从相邻楼层派生，不随网页写入重复保存整棵变量树。
    function withChanges(data, before, internal) {
        if (!data.stat_data || !window._) return data;
        const delta = internal?.delta_data || {};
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
            value: window._.merge(internal?.display_data || clone(data.stat_data), delta), writable: true, configurable: true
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

    const blocksOf = text => window.MvuSyntax?.blocks(text) || [];

    function parseUpdates(text, snapshot, blocks = blocksOf(text)) {
        const commands = [], owners = new Map(), empty = new Set();
        let invalid = false;
        for (const [index, block] of blocks.entries()) {
            const parsed = window.MvuSyntax.parse(expandMacros(block, snapshot));
            if (parsed.invalid) invalid = true;
            if (parsed.empty) empty.add(index);
            for (const cmd of parsed.commands) {
                owners.set(cmd, index);
                commands.push(cmd);
            }
        }
        return {blocks, commands, owners, empty, invalid};
    }

    // 同层只触发一次 COMMAND_PARSED。普通 MVU 在每条命令后等待监听器，Zod 接管整组命令。
    function* applyCommands(data, update, floor, snapshot, applied) {
        const {blocks, commands, owners, empty, invalid} = update;
        const strict = snapshot.messages?.[floor]?.strict;
        if (!blocks.length || (strict && invalid)) return;
        if (schemaFactory) refreshSchema();
        const accepted = new Set(empty);
        for (const cmd of commands) {
            let event;
            try {
                if (schema) data.stat_data = applyZod(data.stat_data, cmd, floor);
                else {
                    event = MvuOperations.apply(data, cmd);
                    if (!event) continue;
                }
                accepted.add(owners.get(cmd) ?? 0);
            } catch (error) {
                const path = cmd?.type === 'insert' && cmd.args.length === 3
                    ? cmd.args[0] + '[' + cmd.args[1] + ']' : cmd?.args?.[0];
                console.warn('MVU 跳过无效指令', floor, path, error.name);
                if (strict) return;
            }
            if (event?.length && hasListener(mvuEvents.SINGLE_VARIABLE_UPDATED)) yield event;
        }
        if (accepted.size && applied) applied[floor] = blocks.filter((_, i) => accepted.has(i));
    }

    async function applyMessageUpdate(data, before, text, floor, snapshot, applied, blocks) {
        const expanded = expandMacros(text, snapshot);
        const update = parseUpdates(text, snapshot, blocks);
        if (!data.stat_data) data.stat_data = {};
        if (!schema && !data.schema) data.schema = MvuOperations.reconcile(data.stat_data);
        // 旧脚本在更新回调里通过 $internal 读写显示值，这些临时数据不能写进存档。
        const internal = {display_data: clone(data.stat_data), delta_data: {}};
        data.stat_data.$internal = internal;
        if (hasListener(mvuEvents.VARIABLE_UPDATE_STARTED)) {
            await eventEmit(mvuEvents.VARIABLE_UPDATE_STARTED, data, false);
        }
        if (hasListener(mvuEvents.COMMAND_PARSED)) {
            await eventEmit(mvuEvents.COMMAND_PARSED, data, update.commands, expanded);
        }
        for (const event of applyCommands(data, update, floor, snapshot, applied)) {
            await eventEmit(mvuEvents.SINGLE_VARIABLE_UPDATED, data.stat_data, ...event);
        }
        delete data.stat_data.$internal;
        delete data.delta_data;
        delete data.display_data;
        withChanges(data, before.stat_data, internal);
        if (hasListener(mvuEvents.VARIABLE_UPDATE_ENDED)) {
            data.stat_data.$internal = internal;
            await eventEmit(mvuEvents.VARIABLE_UPDATE_ENDED, data, before);
            if (data.stat_data) delete data.stat_data.$internal;
        }
        if (!schema) data.schema = MvuOperations.reconcile(data.stat_data, data.schema);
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
        const messages = snapshot.messages || [];
        const first = messages[0];
        const opening = first && !first.user && !first.stopped ? first.text || '' : '';
        const seed = window.MvuSyntax?.initial({...snapshot, opening});
        let stat = seed?.stat, rules = seed?.schema;
        const changes = {}, applied = {}, details = {};
        if (schema) {
            refreshSchema();
            try { stat = {...stat, ...validate(stat || {}, '[initvar]')}; }
            catch (_) { /* 保留原始初值，后续命令可修正无效字段。 */ }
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
                // 脚本可以自定义差量和显示文本，宿主不能只凭 stat_data 还原它们。
                if (updated && (updated.delta_data || updated.display_data)) {
                    details[i] = {delta_data: updated.delta_data, display_data: updated.display_data};
                }
                m.data = merged;
            }
        }
        function finish() {
            if (seed?.applied.length) applied[0] = [...(applied[0] || []), ...seed.applied];
            if (Object.keys(details).length) changes.details = details;
            if (Object.keys(applied).length) changes.applied = applied;
            return changes;
        }
        const blocks = messages.map(m => m.user || m.stopped ? [] : blocksOf(m.update || m.text));
        const hasUpdates = blocks.some(list => list.length);
        const asyncHooks = withHooks && (hasUpdates || (stat !== undefined && hasListener(mvuEvents.VARIABLE_INITIALIZED)));
        if (provider || asyncHooks) return (async () => {
            let initExtras;
            if (withHooks && !provider && stat !== undefined && hasListener(mvuEvents.VARIABLE_INITIALIZED)) {
                const initData = {stat_data: clone(stat)};
                await eventEmit(mvuEvents.VARIABLE_INITIALIZED, initData, snapshot.swipe || 0);
                initializedEmitted = true;
                if (initData.stat_data !== undefined) {
                    stat = initData.stat_data;
                    changes.initial = stat;
                }
                const {stat_data: _ignored, ...rest} = initData;
                if (Object.keys(rest).length) initExtras = rest;
            }
            for (const [i, m] of messages.entries()) {
                const before = m.trialBase ?? stat;
                if (!manualData.has(m)) manualData.set(m, m.data);
                m.data = manualData.get(m);
                let updated;
                if (blocks[i].length) {
                    if (provider) {
                        // 角色卡显式发布的解析器独占这个更新块。失败时不能再用内置解析器处理一次。
                        try {
                            const data = await provider.parseMessage(m.update || m.text, {stat_data: clone(before || {})});
                            if (data && data.stat_data) {
                                stat = validate(data.stat_data, i);
                                updated = data;
                                applied[i] = blocks[i];
                            }
                        } catch (error) {
                            console.warn('角色卡 MVU 解析失败', i, error.name);
                        }
                    } else {
                        const base = {...(i === 0 ? initExtras : null), ...m.data, schema: rules, stat_data: clone(before || {})};
                        const beforeData = clone(base);
                        updated = await applyMessageUpdate(base, beforeData, m.update || m.text, i, snapshot, applied, blocks[i]);
                        if (applied[i] || !m.strict) {
                            stat = updated.stat_data;
                            rules = updated.schema;
                        }
                        notifiedUpdate.add(m);
                    }
                }
                if (i === 0 && initExtras) notifiedInit.add(m);
                accept(i, m, before, updated, i === 0 ? initExtras : null);
            }
            return finish();
        })();
        for (const [i, m] of messages.entries()) {
            const before = m.trialBase ?? stat;
            if (!manualData.has(m)) manualData.set(m, m.data);
            m.data = manualData.get(m);
            if (blocks[i].length) {
                const data = {stat_data: clone(before || {}), schema: rules};
                const update = parseUpdates(m.update || m.text, snapshot, blocks[i]);
                applyCommands(data, update, i, snapshot, applied).next();
                if (applied[i]) {
                    stat = data.stat_data;
                    if (!schema) rules = MvuOperations.reconcile(stat, rules);
                }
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
        const defaults = state.initial || window.MvuSyntax?.initial(state).stat;
        if (!defaults) return false;
        const sources = data.initialized_lorebooks || (data.initialized_lorebooks = {});
        const names = state.initvarBooks || ['[initvar]'];
        if (names.every(name => name in sources)) return false;
        data.stat_data = validate({...clone(defaults), ...data.stat_data}, '[initvar]');
        for (const name of names) sources[name] = [];
        await eventEmit(mvuEvents.VARIABLE_INITIALIZED, data, state.swipe || 0);
        return true;
    }

    async function notifyVariables(data, before, text, floor) {
        withChanges(data, before.stat_data);
        if (hasListener(mvuEvents.VARIABLE_UPDATE_STARTED)) await eventEmit(mvuEvents.VARIABLE_UPDATE_STARTED, data, false);
        if (hasListener(mvuEvents.COMMAND_PARSED)) await eventEmit(mvuEvents.COMMAND_PARSED, data, parseUpdates(text || '', rt.state).commands, expandMacros(text || '', rt.state));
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
        isDuringExtraAnalysis: () => !!rt.state.analyzing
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
