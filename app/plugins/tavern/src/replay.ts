import type { Fields, Message, Snapshot, Tavern } from './contract'
import type { Schema } from '../../mvu/typescript/operations'

export type Data = Fields & {stat_data?: Fields, schema?: Schema, initialized_lorebooks?: Fields, delta_data?: Fields, display_data?: Fields}
export type Frames = {
    initial?: Fields, applied?: Record<number,string[]>, details?: Record<number,Fields>, [floor: number]: Fields
}
export type Provider = {parseMessage(text: string, data: Data): Promise<Data>}
type Operations = {
    schemaFactory(): unknown
    initial(stat?: Fields): Fields | undefined
    validate(stat: unknown, floor: number): Fields
    initialize(data: Data, swipe: number): Promise<void>
    hasInit(): boolean
    applyPlain(data: Data & {stat_data: Fields}, text: string, i: number, state: Snapshot, applied: Record<number,string[]>, blocks: string[]): void
    applyMessageUpdate(data: Data & {stat_data: Fields}, before: Data, text: string, i: number, state: Snapshot,
        applied: Record<number,string[]>, blocks: string[]): Promise<Data>
    notifiedInit: WeakSet<Message>
    notifiedUpdate: WeakSet<Message>
}
type History = {
    inputs: string, provider?: Provider | null, hooks: boolean, schema: unknown,
    raw: Message[], rows: Message[], frames: Frames, stat?: Fields, rules?: Schema
}
export function createMvuReplay(rt: Tavern, ops: Operations) {
    const {clone} = rt
    const manual = new WeakMap<Message, Fields>()
    let history: History | undefined
    function prepare(snapshot: Snapshot): Frames | undefined
    function prepare(snapshot: Snapshot, provider: Provider | null, hooks: boolean): Frames | undefined | Promise<Frames>
    function prepare(snapshot: Snapshot, provider?: Provider | null, hooks = false) {
        if (snapshot.prepared) {
            history = undefined
            return
        }
        const messages = snapshot.messages ?? []
        const raw = messages.map(m => {
            if (!manual.has(m)) manual.set(m, m.data)
            return {...m, data:manual.get(m)!}
        })
        const {description, personality, scenario, personaDescription} = snapshot.profile ?? {}
        const inputs = JSON.stringify([snapshot.chatId, snapshot.user, snapshot.character, snapshot.swipe,
            snapshot.model, description, personality, scenario, personaDescription,
            snapshot.initvars, snapshot.initvarIds, snapshot.variables, snapshot.scopes])
        const schema = ops.schemaFactory()
        // 只复用完整且未改动的前缀。编辑、回退、切换分支或更换解析器都从初值开始。
        const previous = history && history.inputs === inputs && history.provider === provider &&
            history.hooks === hooks && history.schema === schema && history.raw.length > 0 &&
            history.raw.length <= raw.length && history.raw.every((m, i) =>
                window._ ? window._.isEqual(m, raw[i]) : JSON.stringify(m) === JSON.stringify(raw[i])) ? history : undefined
        const start = previous?.raw.length ?? 0
        const changes: Frames = {...previous?.frames}
        const applied = {...changes.applied}
        const details = {...changes.details}
        let stat = previous?.stat, rules = previous?.rules
        function* replay(): Generator<Promise<Data | void>, Frames, Data | void> {
            let extras: Fields | undefined
            let initialBlocks: string[] | undefined
            if (previous) {
                for (let i = 0; i < start; i++) messages[i].data = previous.rows[i].data
            } else {
                const first = messages[0]
                const opening = first && !first.user && !first.stopped ? first.text || '' : ''
                const seed = window.MvuSyntax?.initial({...snapshot, opening})
                stat = ops.initial(seed?.stat)
                rules = seed?.schema
                initialBlocks = seed?.applied
                if (hooks && stat !== undefined && ops.hasInit()) {
                    const init: Data = {stat_data:clone(stat)}
                    yield ops.initialize(init, snapshot.swipe ?? 0)
                    const {stat_data, ...rest} = init
                    if (stat_data !== undefined) stat = stat_data
                    if (Object.keys(rest).length) extras = rest
                }
                if (stat !== undefined) changes.initial = stat
            }
            for (let i = start; i < messages.length; i++) {
                const m = messages[i]
                m.data = raw[i].data
                const before = m.trialBase ?? stat
                const text = m.update || m.text || ''
                const blocks = m.user || m.stopped ? [] : window.MvuSyntax?.blocks(text) ?? []
                let updated: Data | undefined
                if (blocks.length) {
                    const base: Data & {stat_data: Fields} = {stat_data:clone(before ?? {})}
                    if (provider) {
                        // 自定义解析器独占更新块，解析失败保留原值。
                        try {
                            const result = yield provider.parseMessage(text, base)
                            if (result?.stat_data) {
                                stat = ops.validate(result.stat_data, i)
                                updated = result
                                applied[i] = blocks
                            }
                        } catch (error) {
                            console.warn('角色卡 MVU 解析失败', i, error instanceof Error ? error.name : error)
                        }
                    } else {
                        base.schema = m.strict && rules ? clone(rules) : rules
                        // 重开会话时，历史宏只能看到截至本层的正文和本层更新前的变量。
                        let context = snapshot
                        if (text.includes('{{')) {
                            const rows = messages.slice(0, i)
                            rows.push({...m, data:{...m.data, stat_data:before}})
                            context = {...snapshot, messages:rows}
                        }
                        if (hooks) {
                            const data = {...(i === 0 ? extras : undefined), ...m.data, ...base}
                            updated = (yield ops.applyMessageUpdate(data, clone(data), text, i, context, applied, blocks)) || undefined
                            ops.notifiedUpdate.add(m)
                            if (m.strict && !applied[i]) updated = undefined
                        } else {
                            ops.applyPlain(base, text, i, context, applied, blocks)
                            if (applied[i]) updated = base
                        }
                        if (updated) {
                            stat = updated.stat_data
                            rules = updated.schema
                        }
                    }
                }
                if (m.data.stat_data !== undefined) {
                    try { stat = ops.validate(m.data.stat_data, i) }
                    catch { m.data = {...m.data}; delete m.data.stat_data }
                }
                if (stat === undefined) continue
                if (stat !== before && !window._?.isEqual(before, stat)) changes[i] = stat
                if (i === 0 && extras) ops.notifiedInit.add(m)
                m.data = {...(i === 0 ? extras : undefined), ...m.data, stat_data:stat}
                if (updated?.delta_data || updated?.display_data) {
                    const derived = {delta_data:updated.delta_data, display_data:updated.display_data}
                    details[i] = derived
                    for (const [key, value] of Object.entries(derived)) {
                        if (value) Object.defineProperty(m.data, key, {value, writable:true, configurable:true})
                    }
                }
            }
            if (initialBlocks?.length) applied[0] = [...(applied[0] ?? []), ...initialBlocks]
            if (Object.keys(details).length) changes.details = details
            if (Object.keys(applied).length) changes.applied = applied
            history = {inputs, provider, hooks, schema, raw, rows:messages.slice(), frames:changes, stat, rules}
            return changes
        }
        // 普通网页安装时同步读到初值，只有脚本钩子和自定义解析器需要等待。
        const steps = replay()
        const first = steps.next()
        if (first.done) return first.value
        return (async () => {
            let step: IteratorResult<Promise<Data | void>, Frames> = first
            while (!step.done) {
                let result
                try { result = await step.value }
                catch (error) { step = steps.throw(error); continue }
                step = steps.next(result)
            }
            return step.value
        })()
    }
    return prepare
}
