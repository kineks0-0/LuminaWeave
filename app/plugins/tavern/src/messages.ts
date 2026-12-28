import type { Fields, Message, Role, Swipes, Tavern } from './contract'
import type { createVariables } from './variables'

type Row = Partial<Message> & {role: Role}
export type Edit = {at: number, remove: number, rows: Row[], middle?: number, end?: number}
export type Change = Partial<Row> & {message_id: number, message?: string}
type NewMessage = Omit<Row, keyof Swipes> & {message?: string, content?: string}
type Filter = {role?: string, hide_state?: string, include_swipes?: boolean}

export function createMessages(rt: Tavern, variables: ReturnType<typeof createVariables>, expand: (text: string) => string) {
    const {clone, index, action, getLastMessageId} = rt
    const roleOf = (m: Message) => m.role ?? (m.user ? 'user' : 'assistant')
    const same = (a: unknown, b: unknown) => window._?.isEqual?.(a,b) ?? JSON.stringify(a) === JSON.stringify(b)
    const clamp = (i: number, max: number) => Math.max(0, Math.min(i, max))
    function variants(m: Message, i: number): Swipes {
        const opening = i === 0 && !m.swipes ? rt.state.swipes : undefined
        const swipe_id = m.swipe_id ?? (opening ? rt.state.swipe : 0) ?? 0
        const swipes = (m.swipes ?? opening ?? [m.text]).slice()
        swipes[swipe_id] = m.text
        const swipes_data = swipes.map((_, n) => n === swipe_id
            ? rt.messageVariables?.({type:'message', message_id:i}) ?? clone(m.data)
            : clone(m.swipes_data?.[n] ?? {}))
        const swipes_info = swipes.map((_, n) => clone((n === swipe_id ? m.extra : m.swipes_info?.[n]) ?? {}))
        return {swipe_id, swipes, swipes_data, swipes_info}
    }
    function getChatMessages(range: string | number = 'all', options?: Filter) {
        return readRows(expand(String(range)), options)
    }
    function readRows(range: string, options: Filter = {}) {
        const spec = range.trim()
        const match = /^(-?\d+)(?:\s*-\s*(-?\d+))?$/.exec(spec)
        if (!match && spec !== 'all') return []
        const last = getLastMessageId()
        const a = match ? clamp(index(match[1]), last) : 0
        const b = match ? clamp(index(match[2] ?? match[1]), last) : last
        const result = []
        for (let i = Math.min(a,b); i <= Math.max(a,b); i++) {
            const m = rt.state.messages[i]
            if (!m) continue
            const role = roleOf(m), is_hidden = !!m.is_hidden
            if (options.role && options.role !== 'all' && options.role !== role) continue
            if (options.hide_state && options.hide_state !== 'all' && (options.hide_state === 'hidden') !== is_hidden) continue
            const row = {message_id:i, name:m.name, role, is_hidden}
            const {swipe_id, swipes, swipes_data, swipes_info} = variants(m,i)
            const common = {...row, swipe_id, swipes, swipes_data}
            result.push(options.include_swipes ? {...common, swipes_info}
                : {...common, message:m.text ?? '', data:swipes_data[swipe_id], extra:swipes_info[swipe_id]})
        }
        return result
    }

    function edits() {
        const batch = action()
        if (typeof batch.send === 'string') {
            batch.send = [{at:getLastMessageId(), remove:0, rows:[{role:'user', text:batch.send}]}]
        }
        batch.send ??= []
        return batch.send
    }

    // 插入和删除后，待提交的楼层变量仍指向原消息。
    function spliceRows(at: number, remove: number, rows: Row[]) {
        const messages = rt.state.messages
        const old = remove === 1 && rows.length === 1 ? messages[at] : undefined
        const next = rows.map((row, offset) => {
            const m = {...old, ...clone(row)}
            if (!['user','assistant','system'].includes(m.role) || typeof m.text !== 'string') throw Error('无效的消息')
            const user = m.role === 'user'
            const name = m.name ?? (user ? rt.state.user : m.role === 'system' ? 'system' : rt.state.character)
            const data = m.data ?? {}
            if (row.data?.stat_data !== undefined) data.stat_data = rt.validateStat(data.stat_data, at + offset)
            return {...m, text:m.text, user, name, data}
        })
        const batch = action()
        if (batch.messages) {
            const shifted: Record<number, Fields> = {}
            for (const [key, value] of Object.entries(batch.messages)) {
                const i = Number(key)
                if (i < at || i >= at + remove) shifted[i < at ? i : i + rows.length - remove] = value
                else if (next.length && !rows[0].data) shifted[i] = value
            }
            batch.messages = shifted
        }
        if (batch.send == null && at === messages.length && !remove && rows.length === 1 && rows[0].role === 'user'
            && Object.keys(rows[0]).every(k => k === 'role' || k === 'text')) batch.send = rows[0].text
        else edits().push({at, remove, rows})
        rt.splice(at, remove, next)
    }
    function createRows(messages: NewMessage[], options: {insert_at?: string | number, insert_before?: number} = {}) {
        const n = rt.state.messages.length
        const target = options.insert_at ?? options.insert_before ?? 'end'
        const at = target === 'end' ? n : clamp(index(target), n)
        if (!Number.isInteger(at)) throw Error('无效的插入楼层')
        if (messages.length) spliceRows(at, 0, messages.map(({role,message,content,name,is_hidden,data,extra}) =>
            clone({role, text:message ?? content, name, is_hidden, data, extra})))
        return at
    }
    function createChatMessages(messages: NewMessage[], options?: Parameters<typeof createRows>[1]) {
        const at = createRows(messages, options)
        for (let i = at; i < at + messages.length; i++) rt.state.messages[i].announced = true
        return rt.created(at, messages)
    }
    async function deleteChatMessages(ids: number[]) {
        for (const i of [...new Set(ids.map(index))].sort((a,b) => b-a)) {
            if (rt.state.messages[i]) spliceRows(i, 1, [])
        }
    }

    async function setChatMessages(changes: Change[]) {
        const merged = new Map<number, Change>()
        for (const row of changes) {
            const i = index(row.message_id)
            if (rt.state.messages[i]) merged.set(i, {...merged.get(i), ...row})
        }
        for (const [i, row] of merged) {
            const m = rt.state.messages[i]
            const {message, role, name, is_hidden, data, extra, swipe_id} = row
            if (i === 0 && !m.swipes && swipe_id != null && rt.state.swipes?.[swipe_id] != null && Object.keys(row).length === 2) {
                if (swipe_id === rt.state.swipe) continue
                // 开场白由宿主切换分支，当前页面在快照送达前也能读到已选候选。
                const {swipes, swipes_data, swipes_info} = variants(m, i)
                action().opening = swipe_id
                rt.splice(i, 1, [{...m, swipe_id, swipes_data, swipes_info, text:swipes[swipe_id],
                    data:swipes_data[swipe_id], extra:swipes_info[swipe_id]}])
                rt.state.swipe = swipe_id
                continue
            }
            if (data && Object.keys(row).length === 2) {
                variables.replaceVariables(data, {type:'message', message_id:i})
                continue
            }
            const patch: Row = {role:role ?? roleOf(m), name, is_hidden, text:message, data, extra}
            let currentData = m.data
            if (swipe_id != null || row.swipes || row.swipes_data || row.swipes_info) {
                const current = variants(m,i)
                currentData = current.swipes_data[current.swipe_id]
                const size = Math.max(row.swipes?.length ?? 0, row.swipes_data?.length ?? 0, row.swipes_info?.length ?? 0)
                    || current.swipes.length
                const id = patch.swipe_id = clamp(swipe_id ?? current.swipe_id, size - 1)
                patch.swipes = Array.from({length:size}, (_, n) => (row.swipes ?? current.swipes)[n] ?? '')
                patch.swipes_data = Array.from({length:size}, (_, n) => (row.swipes_data ?? current.swipes_data)[n] ?? {})
                patch.swipes_info = Array.from({length:size}, (_, n) => (row.swipes_info ?? current.swipes_info)[n] ?? {})
                patch.text = patch.swipes[id] = message ?? patch.swipes[id]
                patch.data = patch.swipes_data[id] = data ?? patch.swipes_data[id]
                patch.extra = patch.swipes_info[id] = extra ?? patch.swipes_info[id]
                // 读接口补出的候选不属于消息编辑。只改当前候选时按正文、变量和附加信息分别处理。
                if (id === current.swipe_id && size === current.swipes.length && patch.swipes.every((s, n) => n === id ||
                    (s === current.swipes[n] && same(patch.swipes_data![n], current.swipes_data[n]) &&
                        same(patch.swipes_info![n], current.swipes_info[n])))) {
                    delete patch.swipe_id
                    delete patch.swipes
                    delete patch.swipes_data
                    delete patch.swipes_info
                }
            }
            if (patch.name === m.name) delete patch.name
            if (patch.is_hidden === !!m.is_hidden) delete patch.is_hidden
            if (patch.text === m.text) delete patch.text
            if (patch.extra && same(patch.extra, m.extra ?? {})) delete patch.extra
            if (patch.data && same(patch.data, currentData)) delete patch.data
            if (!patch.swipes && patch.role === roleOf(m) && patch.name == null && patch.is_hidden == null &&
                patch.text == null && patch.extra == null) {
                if (patch.data) variables.replaceVariables(patch.data, {type:'message', message_id:i})
                continue
            }
            if (!patch.swipes && patch.text != null && m.swipes) {
                patch.swipes = m.swipes.slice()
                patch.swipes[m.swipe_id ?? 0] = patch.text
            }
            spliceRows(i, 1, [clone(patch)])
        }
    }
    async function rotateChatMessages(at: number, middle: number, end: number) {
        if ((rt.state.hostApi ?? 1) < 3) throw Error('请升级应用以使用楼层旋转')
        const list = rt.state.messages
        if (![at,middle,end].every(Number.isInteger) || at < 0 || at > middle || middle > end || end > list.length) {
            throw RangeError('无效的旋转范围')
        }
        if (at === middle || middle === end) return
        const batch = rt.action()
        edits().push({at, middle, end, remove:0, rows:[]})
        if (batch.messages) {
            const data = batch.messages
            batch.messages = Object.fromEntries(Object.entries(data).map(([key, value]) => {
                const i = Number(key)
                return [i < at || i >= end ? i : i < middle ? i + end - middle : i - middle + at, value]
            }))
        }
        rt.splice(at, end-at, [...list.slice(middle,end), ...list.slice(at,middle)])
    }

    return {
        readRows, createRows, variants,
        api: {getChatMessages, createChatMessages, setChatMessages, deleteChatMessages, rotateChatMessages}
    }
}
