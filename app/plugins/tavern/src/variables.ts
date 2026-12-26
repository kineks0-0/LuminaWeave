import type { Fields, Snapshot, Tavern } from './contract'

type Options = {type?: string, message_id?: number | 'latest', extension_id?: string, script_id?: string}
type Updater = (data: Fields) => Fields | Promise<Fields>

export function createVariables(rt: Tavern) {
    const {clone, action, messageIndex} = rt
    const schemas = new Map<string, unknown>()
    function registerVariableSchema(schema: {safeParse: Function}, {type}: Options = {}) {
        if (typeof schema?.safeParse !== 'function') throw TypeError('需要 Zod Schema')
        if (type && ['global', 'preset', 'character', 'chat', 'message'].includes(type)) schemas.set(type, schema)
    }
    function scopeKey({type, script_id}: Options) {
        if (type === 'script') return 'script:' + (script_id || window.getScriptId?.() || '')
        if (type === 'global' || type === 'character' || type === 'preset') return type
        throw Error('未知的变量范围')
    }
    function extensionKey(option: Options) {
        if (!option.extension_id) throw Error('缺少扩展 ID')
        return option.extension_id
    }
    function getVariables(option: Options = {}): Fields {
        const {state} = rt
        if (option.type === 'message') return clone(state.messages[messageIndex(option)]?.data ?? {})
        if (option.type === 'extension') {
            const settings = state.scopes?.character?.extensionSettings as Record<string, Fields> | undefined
            const key = extensionKey(option)
            return clone(settings?.[key] ?? {})
        }
        if (option.type && option.type !== 'chat') {
            const key = scopeKey(option)
            return clone(state.scopes?.[key] ?? {})
        }
        return clone(state.variables)
    }
    function replaceVariables(value: Fields, option: Options = {}) {
        const {state} = rt
        if (!value || typeof value !== 'object' || Array.isArray(value)) throw new TypeError('变量应为对象')
        if (option.type === 'extension') {
            const character = state.scopes?.character
            const extensionSettings = {...(character?.extensionSettings as Fields), [extensionKey(option)]:value}
            replaceVariables({...character, extensionSettings}, {type:'character'})
            return
        }
        const next = clone(value)
        if (option.type === 'message') {
            const i = messageIndex(option, true)
            const current = state.messages[i]
            if (JSON.stringify(current.data) === JSON.stringify(next)) return
            const data = next.stat_data === undefined ? next : {...next, stat_data:rt.validateStat(next.stat_data, i)}
            state.messages = state.messages.slice()
            state.messages[i] = {...current, data}
            const messages = action().messages ??= {}
            messages[i] = next
        } else if (option.type && option.type !== 'chat') {
            const key = scopeKey(option)
            if (JSON.stringify(state.scopes?.[key] ?? {}) === JSON.stringify(next)) return
            const scopes = state.scopes ??= {}
            const pending = action().scopes ??= {}
            scopes[key] = pending[key] = next
        } else {
            for (const key of new Set([...Object.keys(state.variables), ...Object.keys(next)])) {
                if (JSON.stringify(state.variables[key]) !== JSON.stringify(next[key])) {
                    const changes = action().chat ??= Object.create(null)
                    changes[key] = Object.prototype.hasOwnProperty.call(next, key) ? next[key] : null
                }
            }
            state.variables = next
        }
    }
    function allVariables(id?: string) {
        const result = {...getVariables({type:'global'}), ...getVariables({type:'character'})}
        if (id) Object.assign(result, getVariables({type:'script', script_id:id}))
        Object.assign(result, rt.state.variables)
        if (!id && rt.messageId != null) {
            const end = rt.getCurrentMessageId()
            for (let i = 0; i <= end; i++) Object.assign(result, rt.state.messages[i].data)
        }
        return clone(result)
    }
    function merge(target: Fields, source: Fields) {
        return window._ ? window._.mergeWith(target, source, (_, rhs) => Array.isArray(rhs) ? rhs : undefined)
            : Object.assign(target, source)
    }
    function api(id?: string) {
        const owner = () => id ?? window.getScriptId?.()
        const local = (option?: Options) => option?.type === 'script' && !option.script_id
            ? {...option, script_id:owner()} : option
        function updateVariablesWith(fn: Updater, option?: Options) {
            const target = local(option)
            const chat = rt.state.chatId
            const result = fn(getVariables(target))
            function save(value: Fields) {
                if (rt.state.chatId !== chat) throw Error('会话已切换，变量未保存')
                replaceVariables(value, target)
                return value
            }
            return typeof result?.then === 'function' ? (result as Promise<Fields>).then(save) : save(result as Fields)
        }
        function deleteVariable(key: string, option?: Options) {
            const target = local(option)
            const variables = getVariables(target)
            const delete_occurred = window._
                ? window._.has(variables, key) && window._.unset(variables, key)
                : Object.prototype.hasOwnProperty.call(variables, key) && delete variables[key]
            if (delete_occurred) replaceVariables(variables, target)
            return {variables, delete_occurred}
        }
        return {
            registerVariableSchema, updateVariablesWith, deleteVariable,
            getAllVariables: () => allVariables(owner()),
            getVariables: (option?: Options) => getVariables(local(option)),
            replaceVariables: (value: Fields, option?: Options) => replaceVariables(value, local(option)),
            insertOrAssignVariables: (value: Fields, option?: Options) => updateVariablesWith(old => merge(old, clone(value)), option),
            insertVariables: (value: Fields, option?: Options) => updateVariablesWith(old => merge(clone(value), old), option)
        }
    }

    // Slash、Context 和宏共用相同的取值及数值转换规则。
    function variable(op: string, key: string, value: unknown, global: boolean, args: Fields = {}, snapshot?: Snapshot) {
        if (!key) throw Error('缺少变量名')
        const state = snapshot ?? rt.state
        const vars = global ? state.scopes?.global ?? {} : state.variables ?? {}
        const own = Object.prototype.hasOwnProperty.call(vars, key)
        if (op === 'has' || op === 'exists') return own
        let old = own ? vars[key] : undefined
        let result = value
        if (args.index !== undefined && (op === 'get' || op === 'set')) {
            const index = isNaN(Number(args.index)) ? String(args.index) : Number(args.index)
            const typed = old !== null && typeof old === 'object'
            try {
                const obj = typed ? clone(old) : JSON.parse(String(old ?? 'null')) ?? (typeof index === 'number' ? [] : {})
                if (op === 'get') {
                    old = obj[index]
                    if (typeof old === 'object') old = JSON.stringify(old)
                } else {
                    obj[index] = args.as === 'number' ? Number(value)
                        : args.as === 'boolean' ? /^(true|1|yes|on)$/i.test(String(value)) : value
                    value = typed ? obj : JSON.stringify(obj)
                }
            } catch { return op === 'get' ? old ?? '' : value }
        }
        const current = typeof old === 'string' && !old.trim() || isNaN(Number(old)) ? old ?? '' : Number(old)
        if (op === 'get') return current
        if (['add', 'inc', 'dec'].includes(op)) {
            const delta = op === 'add' ? value : op === 'inc' ? 1 : -1
            let array: unknown = old
            if (typeof current === 'string' && current.trimStart().startsWith('[')) {
                try { array = JSON.parse(current) } catch {}
            }
            if (Array.isArray(array)) {
                result = [...array, delta]
                value = Array.isArray(old) ? result : JSON.stringify(result)
            } else result = value = isNaN(Number(current)) || isNaN(Number(delta))
                ? String(current || '') + String(delta) : Number(current) + Number(delta)
        }
        const next = {...vars, [key]: value}
        if (op === 'flush' || op === 'delete') { delete next[key]; result = '' }
        if (!snapshot) replaceVariables(next, {type:global ? 'global' : 'chat'})
        else if (global) snapshot.scopes = {...snapshot.scopes, global:next}
        else snapshot.variables = next
        return result
    }
    return {api, variable, getVariables, replaceVariables}
}
