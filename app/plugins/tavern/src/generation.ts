import type { Injection, createPrompts } from './prompts'
import type { Runtime, Bridge, Reply } from './bridge'

export type Method = 'generate' | 'generateRaw'
type RolePrompt = { role: 'system' | 'user' | 'assistant', content: string }
export type Config = {
    overrides?: Partial<Record<'world_info_before' | 'world_info_after' | 'persona_description' |
        'char_description' | 'char_personality' | 'scenario' | 'dialogue_examples', string>> & {
        chat_history?: {prompts?: RolePrompt[], with_depth_entries?: boolean, author_note?: string}
    }
    custom_api?: {apiurl?: string, model?: string, key?: string, source?: string, max_tokens?: number | 'same_as_preset'}
    preset_name?: 'in_use'
    should_silence?: boolean
    generation_id?: string
    user_input?: string
    should_stream?: boolean
    should_return_reasoning?: boolean
    max_chat_history?: number | 'all'
    injects?: Omit<Injection, 'id'>[]
    ordered_prompts?: (string | RolePrompt)[]
}
export type Result = { content: string, reasoning?: string }

export function createGeneration(rt: Runtime, bridge: Bridge, prompts: ReturnType<typeof createPrompts>, inline: boolean) {
    const events = rt.iframeEvents
    const context = window as Window & { getScriptId?: () => string, getScriptName?: () => string }
    const order = ['world_info_before', 'persona_description', 'char_description', 'char_personality',
        'scenario', 'world_info_after', 'dialogue_examples', 'chat_history', 'user_input']
    let disposed = false
    const pending = new Map<number, {
        owner: string, resume: () => void, name: string, text: string, reasoning: string, detailed: boolean,
        resolve: (value: string | Result) => void, reject: (error: Error) => void
    }>()

    function start(owner: string, method: Method, config: Config = {}) {
        return new Promise<string | Result>((resolve, reject) => {
            if (disposed) throw Error('脚本已卸载')
            const id = bridge.next()
            const name = config.generation_id ?? String(id)
            if ([...pending.values()].some(item => item.owner === owner && item.name === name)) throw Error('生成编号已在使用')
            const params = {...config}
            if (params.custom_api?.key) throw Error('请在应用中配置模型密钥')
            if (params.custom_api) params.custom_api = {...params.custom_api}
            if (method === 'generateRaw') params.ordered_prompts ??= order
            // QuickJS 的多个脚本共用全局对象，模型回复可能与按键顺序不同。
            const { getScriptId, getScriptName } = context
            const resume = () => {
                if (getScriptId) Object.assign(context, {getScriptId, getScriptName})
            }
            pending.set(id, {owner, resume, name, text: '', reasoning: '', detailed: !!config.should_return_reasoning, resolve, reject})
            void rt.eventEmit(events.GENERATION_REQUESTED, name, method, params)
            const send = () => { if (pending.has(id)) bridge.send({id, method, params}) }
            // 角色脚本的常驻注入在发送前回调中执行，消息网页只处理自身注入。
            const collectLocal = inline || (rt.state.hostApi ?? 1) < 4
            if (!(collectLocal && prompts.active) && !params.injects) send()
            else prompts.collect(params.injects, collectLocal).then(rows => {
                params.injects = rows
                send()
            }, error => reply({id, error: String(error)}))
        })
    }

    function reply(message: Reply) {
        const item = pending.get(message.id)
        if (!item) return
        const {name} = item
        if ('started' in message) {
            void rt.eventEmit(events.GENERATION_STARTED, name)
        } else if ('delta' in message) {
            const field = message.reasoning ? 'reasoning' : 'text'
            const prefix = message.reasoning ? 'REASONING_TOKEN_RECEIVED_' : 'STREAM_TOKEN_RECEIVED_'
            item[field] += message.delta
            void rt.eventEmit(events[prefix + 'FULLY'], item[field], name)
            void rt.eventEmit(events[prefix + 'INCREMENTALLY'], message.delta, name)
        } else {
            pending.delete(message.id)
            item.resume()
            if ('error' in message) item.reject(Error(message.error))
            else {
                void rt.eventEmit(events.GENERATION_ENDED, message.result.content, name)
                item.resolve(item.detailed ? message.result : message.result.content)
            }
        }
    }

    function stop(owner: string, name?: string) {
        let stopped = false
        for (const [id, item] of pending) {
            if (item.owner !== owner || (name !== undefined && item.name !== name)) continue
            bridge.send({id, method: 'stop'})
            reply({id, error: '生成已停止'})
            stopped = true
        }
        return stopped
    }

    function api(script?: string) {
        const owner = () => script ?? context.getScriptId?.() ?? ''
        return {
            generate: (params: Config) => start(owner(), 'generate', params),
            generateRaw: (params: Config) => start(owner(), 'generateRaw', params),
            stopGenerationById: (id: string) => stop(owner(), id),
            stopAllGeneration: () => stop(owner()),
            placeholder_prompt_default_order: [...order],
            builtin_prompt_default_order: [...order]
        }
    }

    function cancelPending() {
        for (const item of pending.values()) item.reject(Error(disposed ? '脚本已卸载' : '会话已切换'))
        pending.clear()
    }
    return {reply, api, cancelPending, dispose() { disposed = true; cancelPending() }}
}
