import type { createVariables } from './variables'
import type { Fields, Snapshot, Tavern, Role } from './contract'

type Macro = string | (() => string)
type Replacement = (context: {message_id?: number, role?: Role}, match: string, ...args: unknown[]) => string
export type Scope = {pipe: string, locals: Map<string, {value: string, closure?: string}>, index?: number}

export function createMacros(rt: Tavern, variable: ReturnType<typeof createVariables>['variable'], read: (type: string) => Fields) {
    const custom = new Map<string, Macro>()
    const patterns = new Map<string, {regex: RegExp, replace: Replacement}>()
    function unregisterMacroLike(regex: RegExp) { patterns.delete(String(regex)) }
    function registerMacroLike(regex: RegExp, replace: Replacement) {
        const key = String(regex)
        patterns.set(key, {regex, replace})
        return {unregister() {
            if (patterns.get(key)?.replace === replace) patterns.delete(key)
        }}
    }
    function expandMacros(text: string, snapshot?: Snapshot, scope?: Scope) {
        // MVU 重放中，同一段文本能读到之前的赋值，写入只在本次展开内有效。
        const replay = snapshot && snapshot !== rt.state
        if (snapshot) snapshot = {...snapshot}
        const state = snapshot ?? rt.state
        const list = state.messages ?? []
        const last = list.length - 1
        const id = snapshot ? last : rt.getCurrentMessageId()
        const message = list[id]
        const isUser = (row: typeof message) => row.role ? row.role === 'user' : !!row.user
        function lastByRole(user: boolean) {
            for (let i = last; i >= 0; i--) {
                if (list[i].role !== 'system' && isUser(list[i]) === user) return list[i].text ?? ''
            }
            return ''
        }
        function token(body: string, prefix: string): string {
            const [key, ...args] = body.trim().split('::')
            const name = key.trim().toLowerCase()
            const fallback = '{{' + body + '}}'
            const arg = args[0]?.trim()
            if (scope) {
                if (name === 'pipe') return scope.pipe
                if (name === 'var') return scope.locals.get(arg)?.value ?? ''
                if (name === 'timesindex' && scope.index !== undefined) return String(scope.index)
            }
            const typed = /^(get|format)_(message|chat|character|preset|global)_variable(_quoted)?$/.exec(name)
            if (typed && arg) {
                const type = typed[2]
                const data = !replay ? read(type) : type === 'message' ? message?.data ?? {}
                    : type === 'chat' ? state.variables : state.scopes?.[type] ?? {}
                const path = window._.unescape(args.join('::').trim())
                const value = window._.get(data, path, null)
                const json = JSON.stringify(value, (k, v) => k.startsWith('$') ? undefined : v)
                const format = typed[1] === 'format'
                const output = typeof value === 'string' ? value : !format ? json :
                    window.jsyaml.dump(JSON.parse(json), {forceQuotes: !!typed[3], quotingType:'"', lineWidth:-1, noRefs:true}).trimEnd()
                const indent = prefix.length - prefix.lastIndexOf('\n') - 1
                return format ? output.replace(/\n/g, '\n' + ' '.repeat(indent)) : output
            }
            const op = /^(set|add|get|inc|dec|has|exists|flush|delete)(global|chat)?var$/.exec(name)
            if (op && arg) {
                const write = op[1] === 'set' || op[1] === 'add'
                if (write && args.length < 2) return fallback
                const result = variable(op[1], arg, args.slice(1).join('::'), op[2] === 'global', {}, snapshot)
                return write ? '' : String(result)
            }
            if (name === 'random' && args.length) {
                const choices = args.length === 1 ? args[0].split(',') : args
                return choices[Math.floor(Math.random() * choices.length)].trim()
            }
            if (name === 'reverse') return [...args.join('::')].reverse().join('')
            if (name.startsWith('//') || name === 'noop') return ''
            if (name === 'newline') return '\n'
            if (name === 'space') return ' '
            if (name === 'user') return state.user ?? fallback
            if (name === 'char') return state.character ?? fallback
            if (name === 'chatid') return state.chatId ?? ''
            if (name === 'model') return state.model ?? ''
            if (name === 'persona') return state.profile?.personaDescription ?? ''
            if (name === 'description' || name === 'personality' || name === 'scenario') return state.profile?.[name] ?? ''
            if (name === 'messageid') return String(id)
            if (name === 'lastmessageid') return String(last)
            if (name === 'lastmessage') return list[last]?.text ?? ''
            if (name === 'lastusermessage') return lastByRole(true)
            if (name === 'lastcharmessage') return lastByRole(false)
            if (name === 'date') return new Date().toLocaleDateString()
            if (name === 'time') return new Date().toLocaleTimeString()
            const handler = custom.get(name)
            return typeof handler === 'function' ? String(handler()) : handler ?? fallback
        }
        let input = String(text)
        if (patterns.size) {
            const role: Role | undefined = message && (message.role ?? (isUser(message) ? 'user' : 'assistant'))
            const context = message ? {message_id:id, role} : {}
            for (const {regex, replace} of patterns.values()) {
                input = input.replace(regex, (match, ...args) => replace(context, match, ...args))
            }
        }
        // 只扫描原文。变量、管道和自定义宏的返回值按普通文本插入。
        const stack = ['']
        let start = 0
        for (const match of input.matchAll(/\\[{}|"\\]|\{\{|\}\}|<(?:user|char)>/gi)) {
            const part = match[0]
            stack[stack.length - 1] += input.slice(start, match.index)
            start = match.index! + part.length
            if (part === '{{') stack.push('')
            else if (part === '}}' && stack.length > 1) {
                const body = stack.pop()!
                const value = token(body, stack[stack.length - 1])
                stack[stack.length - 1] += value
            } else if (part.startsWith('<')) stack[stack.length - 1] += token(part.slice(1, -1), '')
            else stack[stack.length - 1] += part.startsWith('\\') && scope ? part.slice(1) : part
        }
        return stack.join('{{') + input.slice(start)
    }
    return {
        expandMacros, registerMacroLike, unregisterMacroLike,
        registerMacro(key: string, value: Macro) { custom.set(key.toLowerCase(), value) },
        unregisterMacro(key: string) { custom.delete(key.toLowerCase()) }
    }
}
