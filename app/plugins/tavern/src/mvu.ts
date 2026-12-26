import type { Fields, Helper, Message, Snapshot, Tavern } from './contract'
import type { createMvuReplay as replay, Data, Provider } from './replay'
import type { Mvu } from './runtime'
import type { Command } from '../../mvu/typescript/syntax'

type Validation = {success: true, data: Fields} | {success: false, error: {issues: {path: PropertyKey[], code: string}[]}}
type Validator = {safeParse(value: unknown): Validation}
type ActiveData = Data & {stat_data: Fields}
type Applied = Record<number, string[]>
type Floor = number | string

declare global {
    interface Window {
        Mvu?: Provider
        z?: {
            ZodObject: new (...args: never[]) => Validator & {shape: Fields}
            looseObject(shape: Fields): Validator
            object(shape: Fields): Validator
        }
    }
}

// MVU 变量引擎：依赖酒馆运行时与酒馆助手，负责 [initvar]、更新指令/JSONPatch、Zod 校验与楼层重放。
function createTavernMvu(rt: Tavern, helper: Helper, createMvuReplay: typeof replay): Mvu {
    const {
        clone, getCurrentMessageId, currentMessage, messageIndex,
        listeners, eventEmit, initializeGlobal
    } = rt
    const {getVariables, replaceVariables, expandMacros} = helper

    const mvuEvents = {
        VARIABLE_INITIALIZED: 'mag_variable_initialized',
        VARIABLE_UPDATE_STARTED: 'mag_variable_update_started',
        COMMAND_PARSED: 'mag_command_parsed',
        VARIABLE_UPDATE_ENDED: 'mag_variable_update_ended',
        BEFORE_MESSAGE_UPDATE: 'mag_before_message_update',
        SINGLE_VARIABLE_UPDATED: 'mag_variable_updated'
    }
    const mvuHookEvents = [
        mvuEvents.VARIABLE_INITIALIZED,
        mvuEvents.VARIABLE_UPDATE_STARTED,
        mvuEvents.COMMAND_PARSED,
        mvuEvents.SINGLE_VARIABLE_UPDATED,
        mvuEvents.VARIABLE_UPDATE_ENDED,
        mvuEvents.BEFORE_MESSAGE_UPDATE
    ]
    const hasListener = (name: string) => {
        const list = listeners.get(name)
        return Boolean(list && list.size > 0)
    }
    const hasMvuListeners = () => mvuHookEvents.some(hasListener)
    const isVwd = (value: unknown): value is [unknown, string] => !schema && Array.isArray(value) && value.length === 2 && typeof value[1] === 'string' && !Array.isArray(value[0])
    const notifiedInit = new WeakSet<Message>()
    const notifiedUpdate = new WeakSet<Message>()
    let initializedEmitted = false

    const literal = (raw: unknown) => MvuOperations.literal(raw, true)
    function pathOf(raw: string) {
        const path = MvuOperations.unquote(raw).replace(/^(?:stat_data|status_current_variables)\./, '')
        const keys = window._.toPath(path)
        for (const key of keys) {
            MvuOperations.safeKey(key)
            if (key.startsWith('_')) throw Error('路径无效')
        }
        return keys
    }

    // Zod 以完整快照校验每条命令。根对象合并回原值，只有显式删除才移除原有字段。
    function applyZod(stat: Fields, cmd: Command, floor: Floor): Fields {
        const _ = window._
        const {type, args} = cmd
        const path = pathOf(args[0])
        let candidate = clone(stat)
        const current = path.length ? _.get(candidate, path) : candidate
        let parsed: Fields | undefined
        if (type === 'set' || type === 'add') {
            let value = literal(args[type === 'set' && args.length === 3 ? 2 : 1])
            if (type === 'add') {
                if (typeof current !== 'number') throw Error('无法相加')
                value = current + Number(value)
            }
            if (path.length) _.set(candidate, path, value)
            else candidate = value as Fields
        } else if (type === 'insert') {
            const key = args.length === 2 ? undefined : literal(args[1])
            MvuOperations.safeKey(key)
            const value = literal(args.at(-1))
            function insert(target: unknown) {
                if (Array.isArray(target)) target.splice(args.length === 2 || key === '-' ? target.length : Number(key), 0, value)
                else if (!_.isPlainObject(target)) throw Error('无法插入')
                else if (args.length === 2) _.assign(target, value)
                else (target as Fields)[String(key)] = value
                return target
            }
            if (current == null) {
                _.set(candidate, path, insert({}))
                const object = schema!.safeParse(candidate)
                if (object.success) parsed = object.data
                else _.set(candidate, path, insert([]))
            } else insert(current)
        } else if (type === 'delete' || type === 'move') {
            const from = type === 'delete' && args.length > 1
                ? pathOf(args.map(MvuOperations.unquote).join('.')) : path
            if (type === 'move' && !_.has(candidate, from)) throw Error('移动路径无效')
            const parent = _.get(candidate, from.slice(0, -1))
            if (Array.isArray(parent)) _.pullAt(parent, Number(from.at(-1)))
            else _.unset(candidate, from)
            parsed = validate(candidate, floor)
            if (type === 'move') {
                _.set(parsed, pathOf(args[1]), literal(current))
                parsed = validate(parsed, floor)
            }
            if (!_.has(parsed, from)) _.unset(stat, from)
        } else throw Error('未知命令')
        return {...stat, ...(parsed ?? validate(candidate, floor))}
    }

    let schema: Validator | undefined, schemaFactory: (() => Validator) | undefined
    function validate(stat: unknown, floor: Floor): Fields {
        if (!schema) return stat as Fields
        try {
            const result = schema.safeParse(stat)
            if (result.success) return result.data
            for (const issue of result.error.issues) {
                console.warn('MVU Zod', floor, ['stat_data', ...issue.path].join('.'), issue.code)
            }
        } catch (error) {
            console.warn('MVU Zod', floor, 'stat_data', error instanceof Error ? error.name : error)
        }
        throw new Error('MVU 变量校验未通过')
    }

    function refreshSchema() {
        const validator = schemaFactory!()
        if (!validator || typeof validator.safeParse !== 'function') throw TypeError('需要 Zod Schema')
        schema = window.z && validator instanceof window.z.ZodObject
            ? window.z.looseObject(validator.shape) : validator
        if (window.z) helper.api.registerVariableSchema(window.z.object({stat_data: schema}), {type: 'message'})
    }

    function registerMvuSchema(value: Validator | (() => Validator)) {
        schemaFactory = typeof value === 'function' ? value : () => value
        refreshSchema()
        frames = prepareMessages(rt.state)
    }

    const isObject = (value: unknown): value is Fields => window._.isPlainObject(value)

    const formatVal = (v: unknown) => typeof v === 'string' ? v : JSON.stringify(v)
    // display_data 和 delta_data 从相邻楼层派生，不随网页写入重复保存整棵变量树。
    function withChanges(data: Data, before: unknown, internal?: Data) {
        if (!data.stat_data || !window._) return data
        const delta = internal?.delta_data || {}
        function compare(prev: unknown, next: unknown, path: string[]) {
            if (window._.isEqual(prev, next)) return
            if (isObject(prev) && isObject(next)) {
                for (const key of new Set([...Object.keys(prev), ...Object.keys(next)])) compare(prev[key], next[key], [...path, key])
            } else if (path.length) {
                const oldVal = isVwd(prev) ? prev[0] : prev
                const newVal = isVwd(next) ? next[0] : next
                if (window._.isEqual(oldVal, newVal) || window._.has(delta, path)) return
                window._.set(delta, path, formatVal(oldVal) + '->' + formatVal(newVal))
            }
        }
        compare(before || data.stat_data, data.stat_data, [])
        if (!data.delta_data) Object.defineProperty(data, 'delta_data', {value: delta, writable: true, configurable: true})
        if (!data.display_data) Object.defineProperty(data, 'display_data', {
            value: window._.merge(internal?.display_data || clone(data.stat_data), delta), writable: true, configurable: true
        })
        return data
    }

    async function emitSingleUpdates(beforeStat?: Fields, nextStat?: Fields, statRef?: Fields) {
        const walk = async (prev: unknown, next: unknown, path: string): Promise<void> => {
            if (window._.isEqual(prev, next)) return
            if (isVwd(prev) || isVwd(next)) {
                const oldVal = isVwd(prev) ? prev[0] : prev
                const newVal = isVwd(next) ? next[0] : next
                if (!window._.isEqual(oldVal, newVal)) {
                    await eventEmit(mvuEvents.SINGLE_VARIABLE_UPDATED, statRef, path, oldVal, newVal)
                }
            } else if (isObject(prev) && isObject(next)) {
                for (const key of new Set([...Object.keys(prev), ...Object.keys(next)])) {
                    await walk(prev[key], next[key], path ? path + '.' + key : key)
                }
            } else if (path) {
                await eventEmit(mvuEvents.SINGLE_VARIABLE_UPDATED, statRef, path, prev, next)
            }
        }
        await walk(beforeStat || {}, nextStat || {}, '')
    }

    const blocksOf = (text: string) => window.MvuSyntax?.blocks(text) || []

    function parseUpdates(text: string, snapshot: Snapshot, blocks = blocksOf(text)) {
        const commands: Command[] = [], owners = new Map<Command, number>(), empty = new Set<number>()
        let invalid = false
        for (const [index, block] of blocks.entries()) {
            const parsed = window.MvuSyntax.parse(expandMacros(block, snapshot))
            if (parsed.invalid) invalid = true
            if (parsed.empty) empty.add(index)
            for (const cmd of parsed.commands) {
                owners.set(cmd, index)
                commands.push(cmd)
            }
        }
        return {blocks, commands, owners, empty, invalid}
    }

    // 同层只触发一次 COMMAND_PARSED。普通 MVU 在每条命令后等待监听器，Zod 接管整组命令。
    function* applyCommands(data: ActiveData, update: ReturnType<typeof parseUpdates>, floor: number, snapshot: Snapshot, applied?: Applied) {
        const {blocks, commands, owners, empty, invalid} = update
        const strict = snapshot.messages?.[floor]?.strict
        if (!blocks.length || (strict && invalid)) return
        if (schemaFactory) refreshSchema()
        const accepted = new Set(empty)
        for (const cmd of commands) {
            let event: ReturnType<typeof MvuOperations.apply> = null
            try {
                if (schema) data.stat_data = applyZod(data.stat_data, cmd, floor)
                else {
                    event = MvuOperations.apply(data, cmd)
                    if (!event) continue
                }
                accepted.add(owners.get(cmd) ?? 0)
            } catch (error) {
                const path = cmd?.type === 'insert' && cmd.args.length === 3
                    ? cmd.args[0] + '[' + cmd.args[1] + ']' : cmd?.args?.[0]
                console.warn('MVU 跳过无效指令', floor, path, error instanceof Error ? error.name : error)
                if (strict) return
            }
            if (event?.length && hasListener(mvuEvents.SINGLE_VARIABLE_UPDATED)) yield event
        }
        if (accepted.size && applied) applied[floor] = blocks.filter((_, i) => accepted.has(i))
    }

    async function applyMessageUpdate(data: ActiveData, before: Data, text: string, floor: number, snapshot: Snapshot, applied?: Applied, blocks?: string[]) {
        const expanded = expandMacros(text, snapshot)
        const update = parseUpdates(text, snapshot, blocks)
        if (!schema && !data.schema) data.schema = MvuOperations.reconcile(data.stat_data)
        // 旧脚本在更新回调里通过 $internal 读写显示值，这些临时数据不能写进存档。
        const internal = {display_data: clone(data.stat_data), delta_data: {}}
        data.stat_data.$internal = internal
        if (hasListener(mvuEvents.VARIABLE_UPDATE_STARTED)) {
            await eventEmit(mvuEvents.VARIABLE_UPDATE_STARTED, data, false)
        }
        if (hasListener(mvuEvents.COMMAND_PARSED)) {
            await eventEmit(mvuEvents.COMMAND_PARSED, data, update.commands, expanded)
        }
        for (const event of applyCommands(data, update, floor, snapshot, applied)) {
            await eventEmit(mvuEvents.SINGLE_VARIABLE_UPDATED, data.stat_data, ...event)
        }
        delete data.stat_data.$internal
        delete data.delta_data
        delete data.display_data
        withChanges(data, before.stat_data, internal)
        if (hasListener(mvuEvents.VARIABLE_UPDATE_ENDED)) {
            data.stat_data.$internal = internal
            await eventEmit(mvuEvents.VARIABLE_UPDATE_ENDED, data, before)
            if (data.stat_data) delete data.stat_data.$internal
        }
        if (!schema) data.schema = MvuOperations.reconcile(data.stat_data, data.schema)
        if (hasListener(mvuEvents.BEFORE_MESSAGE_UPDATE)) {
            await eventEmit(mvuEvents.BEFORE_MESSAGE_UPDATE, {
                variables: data,
                message_id: floor,
                swipe_id: (snapshot && snapshot.swipe) || 0,
                message_content: expanded
            })
        }
        return data
    }

    const prepareMessages = createMvuReplay(rt, {
        validate, applyMessageUpdate, notifiedInit, notifiedUpdate,
        schemaFactory: () => schemaFactory,
        initial(stat) {
            if (!schema) return stat
            refreshSchema()
            try { return {...stat, ...validate(stat || {}, '[initvar]')}; }
            catch (_) { return stat; }
        },
        hasInit: () => hasListener(mvuEvents.VARIABLE_INITIALIZED),
        async initialize(data, swipe) {
            await eventEmit(mvuEvents.VARIABLE_INITIALIZED, data, swipe)
            initializedEmitted = true
        },
        applyPlain(data, text, i, snapshot, applied, blocks) {
            const update = parseUpdates(text, snapshot, blocks)
            for (const _ of applyCommands(data, update, i, snapshot, applied)) { /* 同步重放不派发事件。 */ }
            if (applied[i] && !schema) data.schema = MvuOperations.reconcile(data.stat_data, data.schema)
        }
    })

    function mvuData(option: Parameters<Helper['getVariables']>[0] = {}) {
        const state = rt.state
        const data: Data = getVariables(option)
        if (option.type !== 'message' || !data.stat_data) return data
        const i = messageIndex(option)
        const raw = state.messages[i].data
        const previous = i > 0 ? state.messages[i - 1].data.stat_data : state.initial || frames && frames.initial
        const result = withChanges(data, previous)
        if (raw && raw.delta_data) Object.defineProperty(result, 'delta_data', {value: clone(raw.delta_data), enumerable: false, writable: true, configurable: true})
        if (raw && raw.display_data) Object.defineProperty(result, 'display_data', {value: clone(raw.display_data), enumerable: false, writable: true, configurable: true})
        return result
    }

    const record = (data: Data, category = 'stat') => data[category + '_data'] as Fields
    function getMvuVariable(data: Data, path: string, option: {category?: string, default_value?: unknown} = {}) {
        const value = window._.get(record(data, option.category), path, option.default_value)
        return isVwd(value) ? value[0] : value
    }

    async function setMvuVariable(data: ActiveData, path: string, value: unknown,
        {reason = '', is_recursive = false} = {}) {
        const stat = data.stat_data
        if (!window._.has(stat, path)) return false
        const old = getMvuVariable(data, path)
        // 保留脚本传入的 $internal 引用。Zod 先校验副本，拒绝时不改原值。
        const internal = stat.$internal as Data | undefined
        const next = schema ? clone(stat) : stat
        const field = window._.get(next, path)
        if (isVwd(field)) field[0] = value
        else window._.set(next, path, value)
        if (schema) data.stat_data = validate(next, getCurrentMessageId())
        const current = getMvuVariable(data, path)
        const change = formatVal(old) + '->' + formatVal(current) + (reason ? ' (' + reason + ')' : '')
        const display = internal?.display_data ?? data.display_data
        const delta = internal?.delta_data ?? data.delta_data
        if (display) window._.set(display, path, change)
        if (delta) window._.set(delta, path, change)
        if (is_recursive) await eventEmit(mvuEvents.SINGLE_VARIABLE_UPDATED, data.stat_data, path, old, current)
        return true
    }

    async function reloadInitVar(data: Data = {}) {
        const state = rt.state
        const defaults = state.initial || window.MvuSyntax?.initial(state).stat
        if (!defaults) return false
        const sources = data.initialized_lorebooks || (data.initialized_lorebooks = {})
        const names = state.initvarBooks || ['[initvar]']
        if (names.every(name => name in sources)) return false
        data.stat_data = validate({...clone(defaults), ...data.stat_data}, '[initvar]')
        for (const name of names) sources[name] = []
        await eventEmit(mvuEvents.VARIABLE_INITIALIZED, data, state.swipe || 0)
        return true
    }

    async function notifyVariables(data: Data, before: Data, text: string, floor: number) {
        withChanges(data, before.stat_data)
        if (hasListener(mvuEvents.VARIABLE_UPDATE_STARTED)) await eventEmit(mvuEvents.VARIABLE_UPDATE_STARTED, data, false)
        if (hasListener(mvuEvents.COMMAND_PARSED)) await eventEmit(mvuEvents.COMMAND_PARSED, data, parseUpdates(text || '', rt.state).commands, expandMacros(text || '', rt.state))
        if (typeof window._ !== 'undefined' && hasListener(mvuEvents.SINGLE_VARIABLE_UPDATED)) {
            await emitSingleUpdates(before.stat_data, data.stat_data, data.stat_data)
        }
        await eventEmit(mvuEvents.VARIABLE_UPDATE_ENDED, data, before)
        if (hasListener(mvuEvents.BEFORE_MESSAGE_UPDATE)) {
            await eventEmit(mvuEvents.BEFORE_MESSAGE_UPDATE, {
                variables: data, message_id: floor, swipe_id: rt.state.swipe || 0, message_content: expandMacros(text || '', rt.state)
            })
        }
    }

    async function parseMessage(text: string, original?: Data) {
        const data: Data = clone(original || getVariables(currentMessage()))
        const before = clone(data)
        return applyMessageUpdate({...data, stat_data:data.stat_data ?? {}}, before, text, getCurrentMessageId(), rt.state)
    }

    // 面板直接使用该楼层的消息变量，已由卡片发布的 Mvu 保持原样。
    const builtinMvu = {
        events: mvuEvents, getMvuData: mvuData, setMvuData: replaceVariables, replaceMvuData: replaceVariables,
        getCurrentMvuData: () => mvuData(currentMessage()),
        replaceCurrentMvuData: async (value: Data) => replaceVariables(value, currentMessage()),
        parseMessage, reloadInitVar, getMvuVariable, setMvuVariable, getRecordFromMvuData: record,
        isDuringExtraAnalysis: () => !!rt.state.analyzing
    }
    const cardProvider = () => window.Mvu && typeof window.Mvu.parseMessage === 'function' &&
        window.Mvu.parseMessage !== parseMessage ? window.Mvu : null

    rt.validateStat = validate
    rt.messageVariables = mvuData
    helper.extend({registerMvuSchema})
    let frames = prepareMessages(rt.state)
    if (!window.Mvu) initializeGlobal('Mvu', builtinMvu)

    return {
        prepare(next) {
            const provider = cardProvider()
            if (!provider && !hasMvuListeners()) {
                frames = prepareMessages(next)
                return
            }
            const result = prepareMessages(next, provider, !provider)
            if (result instanceof Promise) {
                return result.then(value => { frames = value; })
            }
            frames = result
        },
        async activate() {
            const provider = cardProvider()
            if (provider || hasMvuListeners()) {
                frames = await prepareMessages(rt.state, provider, !provider)
            }
        },
        frames: () => frames,
        validateMessages(messages) {
            try {
                for (const [id, data] of Object.entries(messages as Record<string, Data>)) {
                    if (data.stat_data !== undefined) validate(data.stat_data, id)
                }
                return true
            } catch (_) { return false; }
        },
        onDomReady() {
            const state = rt.state
            if (!initializedEmitted && state.messages && state.messages.length) {
                const i = getCurrentMessageId()
                if (i >= 0 && state.messages[i].data && state.messages[i].data.stat_data !== undefined) {
                    initializedEmitted = true
                    return eventEmit(mvuEvents.VARIABLE_INITIALIZED, state.messages[i].data, state.swipe || 0)
                }
            }
        },
        async onMessageDataChange(m, before, i) {
            if (!Object.keys(before.data).length && !notifiedInit.has(m)) {
                await eventEmit(mvuEvents.VARIABLE_INITIALIZED, m.data, rt.state.swipe || 0)
            }
            if (!notifiedUpdate.has(m)) {
                await notifyVariables(m.data, clone(before.data), m.text, i)
            }
        }
    }
}
