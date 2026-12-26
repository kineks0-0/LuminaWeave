import type { Helper, Tavern } from './contract'
import type { createGeneration, Result } from './generation'
import type { Scope } from './macros'

type Args = Record<string, string>
type Command = {name: string, args: Args, raw: string}
type Block = Generator<Promise<string | Result>, void, string>

export function createSlash(rt: Tavern, helper: Helper, generation: ReturnType<typeof createGeneration>) {
    const {variable, macros, readRows} = helper
    const unquote = (s: string) => s.startsWith('"') && s.endsWith('"') ? s.slice(1, -1) : s
    const closure = (s: string) => s.startsWith('{:') && s.endsWith(':}')
    const truth = (s: string) => !/^(?:0|false|off|no|null|)$/i.test(s)

    // 只有最外层的 | 和空格划分指令与参数，分支内容留到执行时解析。
    function split(text: string, words = false) {
        const parts: string[] = []
        let quoted = false, depth = 0, braces = 0, start = 0
        for (let i = 0; i < text.length; i++) {
            const ch = text[i]
            if (ch === '\\') { i++; continue }
            if (ch === '"') quoted = !quoted
            if (quoted) continue
            const pair = text.slice(i, i + 2)
            if (pair === '{{') { braces++; i++; continue }
            if (braces) {
                if (pair === '}}') { braces--; i++ }
                continue
            }
            if (pair === '{:') { depth++; i++; continue }
            if (pair === ':}' && depth) { depth--; i++; continue }
            if (!depth && (words ? /\s/.test(ch) : ch === '|')) {
                if (i > start) parts.push(text.slice(start, i))
                start = i + 1
            }
        }
        if (quoted || depth || braces) throw SyntaxError('酒馆命令的引号、宏或闭包未闭合')
        if (start < text.length) parts.push(text.slice(start))
        return parts
    }
    function parse(text: string): Command[] {
        return split(text).map(s => s.trim()).filter(Boolean).map(line => {
            const match = /^\/(\w[\w-]*|\/|:)(?:\s+([\s\S]*))?$/.exec(line)
            if (!match) throw SyntaxError('无效的酒馆命令 ' + line)
            const name = match[1].toLowerCase().replace(/chatvar$/, 'var')
            let raw = match[2] ?? ''
            const args: Args = {}
            for (const word of split(raw, true)) {
                const key = /^(\w+)=/.exec(word)
                if (!key) break
                args[key[1]] = word.slice(key[0].length)
                raw = raw.slice(word.length).trimStart()
            }
            return {name, args, raw}
        })
    }
    function compare(left: string, right?: string, rule?: string) {
        if (right === undefined) {
            if (!rule || rule === 'not') return rule ? !truth(left) : truth(left)
            throw Error('缺少右操作数')
        }
        const a = Number(left), b = Number(right)
        const equal = isNaN(a) || isNaN(b) ? left.toLowerCase() === right.toLowerCase() : a === b
        switch (rule ?? 'eq') {
            case 'eq': return equal
            case 'neq': return !equal
            case 'lt': return a < b
            case 'lte': return a <= b
            case 'gt': return a > b
            case 'gte': return a >= b
            case 'in': return left.toLowerCase().includes(right.toLowerCase())
            case 'nin': return !left.toLowerCase().includes(right.toLowerCase())
            default: throw Error('未知的比较规则 ' + rule)
        }
    }
    const math: Record<string, (values: number[]) => number> = {
        add: xs => xs.reduce((a,b) => a+b), sub: xs => xs.reduce((a,b) => a-b),
        mul: xs => xs.reduce((a,b) => a*b), div: xs => xs.reduce((a,b) => a/b),
        mod: ([a,b]) => a%b, pow: ([a,b]) => a**b, min: xs => Math.min(...xs), max: xs => Math.max(...xs),
        round: ([a]) => Math.round(a), floor: ([a]) => Math.floor(a), ceil: ([a]) => Math.ceil(a),
        abs: ([a]) => Math.abs(a), sqrt: ([a]) => Math.sqrt(a)
    }
    return function bind(id?: string) {
        const model = generation.api(id)
        async function execute(text: string, options: {handleParserErrors?: boolean, handleExecutionErrors?: boolean} = {}) {
            const scope: Scope = {pipe:'', locals:new Map()}
            const result = {interrupt:false, pipe:'', isBreak:false, isAborted:false, isQuietlyAborted:false,
                abortReason:'', isError:false, errorMessage:''}
            let remaining = 10000
            const expand = (s: string) => macros.expandMacros(unquote(s), undefined, scope)
            function operand(s: string) {
                const local = scope.locals.get(s)
                if (local) return local.value
                for (const global of [false, true]) {
                    if (variable('has', s, '', global)) return String(variable('get', s, '', global))
                }
                return s
            }
            function condition(args: Args) {
                const left = args.left ?? args.a ?? args.x ?? args.first
                const right = args.right ?? args.b ?? args.y ?? args.second
                return compare(left === undefined ? scope.pipe : operand(expand(left)),
                    right === undefined ? undefined : operand(expand(right)), args.rule && expand(args.rule))
            }
            function body(raw: string) {
                if (closure(raw)) return parse(raw.slice(2,-2))
                const saved = scope.locals.get(raw)?.closure
                if (saved !== undefined) return parse(saved)
                return parse(unquote(raw).replace(/\\(["|])/g, '$1'))
            }
            function tick() {
                if (--remaining < 0) throw Error('STscript 超出执行步数上限')
            }
            function* run(commands: Command[], depth = 0): Block {
                if (depth > 64) throw Error('STscript 闭包嵌套过深')
                // /let 声明只在当前块生效，/var 可以修改外层已有的变量。
                const outer = scope.locals
                if (depth) scope.locals = new Map(outer)
                yield* commandsInScope(commands, depth)
                scope.locals = outer
            }
            function* commandsInScope(commands: Command[], depth: number): Block {
                for (const {name, args: params, raw} of commands) {
                    if (result.isAborted || result.isBreak) return
                    tick()
                    if (name === '/' || name === 'comment') continue
                    if (name === 'if' || name === 'test') {
                        const ok = condition(params)
                        if (name === 'test') scope.pipe = String(ok)
                        else {
                            const branch = ok ? raw : params.else
                            if (branch) yield* run(body(branch), depth+1)
                            else scope.pipe = ''
                        }
                        continue
                    }
                    if (name === 'times' || name === 'while') {
                        const count = name === 'times' ? split(raw, true)[0] : ''
                        const limit = count ? Number(operand(expand(count))) : 0
                        const block = body(raw.slice(count.length).trimStart())
                        const outer = scope.index
                        for (let i = 0; name === 'times' ? i < limit : condition(params); i++) {
                            tick()
                            if (name === 'times') scope.index = i
                            yield* run(block, depth+1)
                            if (result.isAborted || result.isBreak) { result.isBreak = false; break }
                        }
                        scope.index = outer
                        continue
                    }
                    if (name === 'run' || name === ':') {
                        yield* run(body(raw), depth+1)
                        continue
                    }
                    const args: Args = {}
                    for (const [k,v] of Object.entries(params)) args[k] = expand(v)
                    if (name === 'let' || name === 'var') {
                        const first = args.key ? '' : split(raw, true)[0] ?? ''
                        const key = args.key || expand(first)
                        if (!key) throw Error('缺少局部变量名')
                        const rest = raw.slice(first.length).trimStart()
                        if (name === 'let' || rest || args.key) {
                            const local = name === 'var' ? scope.locals.get(key) ?? {value:''} : {value:''}
                            local.closure = closure(rest) ? rest.slice(2,-2) : undefined
                            local.value = local.closure !== undefined ? rest : rest ? expand(rest) : args.key ? scope.pipe : ''
                            scope.locals.set(key, local)
                        }
                        scope.pipe = scope.locals.get(key)?.value ?? ''
                        continue
                    }
                    const value = raw ? expand(raw) : scope.pipe
                    const cmd = /^(set|add|get|inc|dec|flush|delete|has|exists)(global)?var$/.exec(name)
                    if (cmd) {
                        const key = args.key || args.name || (['set','add'].includes(cmd[1]) ? '' : value)
                        scope.pipe = String(variable(cmd[1], key, value, !!cmd[2], args))
                    } else if (Object.prototype.hasOwnProperty.call(math, name)) {
                        const numbers = value.trim().split(/\s+/).map(s => Number(operand(s)))
                        scope.pipe = String(math[name](numbers))
                    } else switch (name) {
                        case 'pass': scope.pipe = value; break
                        case 'echo': console.info(value); scope.pipe = value; break
                        case 'upper': scope.pipe = value.toUpperCase(); break
                        case 'lower': scope.pipe = value.toLowerCase(); break
                        case 'trim': scope.pipe = value.trim(); break
                        case 'len': {
                            let item
                            try { item = JSON.parse(value) } catch {}
                            scope.pipe = String(Array.isArray(item) ? item.length : value.length)
                            break
                        }
                        case 'messages': case 'message':
                            scope.pipe = readRows(value, {role:args.role, hide_state:truth(args.hidden ?? 'on') ? 'all' : 'visible'})
                                .map(row => (truth(args.names ?? '') ? row.name + ': ' : '') + row.swipes[row.swipe_id]).join('\n')
                            break
                        case 'input': case 'setinput': helper.fill(value); scope.pipe = value; break
                        case 'trigger': rt.action().trigger = true; scope.pipe = ''; break
                        case 'send': case 'sendas': case 'sys': {
                            const role = name === 'send' ? 'user' : name === 'sys' ? 'system' : 'assistant'
                            const at = helper.createRows([{role, message:value, name:args.name}], {insert_at:args.at})
                            scope.pipe = args.return === 'string' ? value : args.return === 'id' ? String(at) : ''
                            break
                        }
                        case 'gen': case 'genraw': {
                            const generate = name === 'gen' ? model.generate : model.generateRaw
                            scope.pipe = yield generate({user_input:value, ...(name === 'genraw' ? {ordered_prompts:['user_input']} : {})})
                            break
                        }
                        case 'return': scope.pipe = value; return
                        case 'break': scope.pipe = value; result.isBreak = true; return
                        case 'abort':
                            result.abortReason = raw ? value : ''
                            result.isAborted = true
                            result.isQuietlyAborted = truth(args.quiet ?? 'true')
                            return
                        default: throw Error('不支持此酒馆命令 /' + name)
                    }
                }
            }
            try {
                // 同步命令共用一次动作提交，只在等待模型时交还控制权。
                const script = run(parse(String(text)))
                let step = script.next()
                while (!step.done) {
                    const reply = await step.value
                    step = script.next(typeof reply === 'string' ? reply : reply.content)
                }
                result.pipe = scope.pipe
            } catch (error) {
                if (error instanceof SyntaxError ? options.handleParserErrors === false : !options.handleExecutionErrors) throw error
                result.isError = true
                result.errorMessage = error instanceof Error ? error.message : String(error)
            }
            result.interrupt = result.isError || result.isAborted || result.isBreak
            return result
        }
        async function triggerSlash(text: string) {
            const result = await execute(text, {handleParserErrors:false})
            return result.isAborted ? undefined : result.pipe
        }
        return {execute, api: {triggerSlash, triggerSlashWithResult:triggerSlash}}
    }
}
