import type { Fields, Role, Tavern } from './contract'

export type Entry = {
    uid: number, name: string, enabled: boolean, content: string, probability: number,
    strategy: {type: string, keys: (RegExp | string)[], keys_secondary: {keys: (RegExp | string)[], logic: string}, scan_depth: string | number},
    position: {type: string, role: Role, depth: number, order: number},
    recursion: {prevent_incoming: boolean, prevent_outgoing: boolean, delay_until: number | null},
    effect: {sticky: number | null, cooldown: number | null, delay: number | null},
    group?: string, groupOverride?: boolean, groupWeight?: number, caseSensitive?: boolean, matchWholeWords?: boolean,
    outletName?: string, extra?: Fields
}
type Strategy = Entry['strategy']
export type Input = Partial<Omit<Entry, 'strategy' | 'position' | 'recursion' | 'effect'>> & {
    strategy?: Partial<Omit<Strategy,'keys_secondary'>> & {keys_secondary?: Partial<Strategy['keys_secondary']>}
    position?: Partial<Entry['position']>
    recursion?: Partial<Entry['recursion']>
    effect?: Partial<Entry['effect']>
}

export function createWorldbooks(rt: Tavern) {
    const booksOf = (source: string) => (rt.state.books ?? []).filter(b => b.sources.includes(source)).map(b => b.name)
    function getCharWorldbookNames(character = 'current') {
        if (!['current', rt.state.character, rt.state.avatar].includes(character)) throw Error('仅可读取当前角色的世界书')
        const [primary = null, ...additional] = booksOf('Character')
        return {primary, additional}
    }
    const getGlobalWorldbookNames = () => booksOf('Global')
    function getChatWorldbookName(chat = 'current') {
        if (chat !== 'current') throw Error('仅支持当前会话')
        return booksOf('Chat')[0] ?? null
    }
    async function rebindChatWorldbook(chat:string, name:string|null) {
        if (rt.messageId != null) throw Error('仅角色脚本可关联会话世界书')
        const previous = getChatWorldbookName(chat)
        if (previous === name) return
        const next = name === null ? null : linkedBook(name)
        if (previous) {
            const old = linkedBook(previous)
            old.sources = old.sources.filter(s => s !== 'Chat')
        }
        next?.sources.push('Chat')
        rt.action().chatBook = {name, create:false}
    }
    async function getOrCreateChatWorldbook(chat:string, name?:string) {
        const previous = getChatWorldbookName(chat)
        if (previous) return previous
        if (rt.messageId != null) throw Error('仅角色脚本可创建会话世界书')
        name = name?.trim() || rt.state.character + ' · ' + rt.state.chatId
        if (getWorldbookNames().includes(name)) await rebindChatWorldbook(chat, name)
        else {
            const books = rt.state.books ??= []
            books.push({name, sources:['Chat'], entries:[]})
            rt.action().chatBook = {name, create:true}
        }
        return name
    }
    const getWorldbookNames = () => (rt.state.books ?? []).map(b => b.name)
    function linkedBook(name: string) {
        const book = rt.state.books?.find(b => b.name === name)
        if (!book?.entries) throw Error('未关联此世界书')
        return book
    }
    const positions = ['before_character_definition','after_character_definition','before_author_note',
        'after_author_note','at_depth','before_example_messages','after_example_messages','outlet']
    function worldInfo(name: string) {
        const book = rt.state.books?.find(b => b.name === name)
        if (!book?.entries) return null
        return {entries:Object.fromEntries(book.entries.map((row, displayIndex) => {
            const {strategy, position, recursion} = row
            return [row.uid, {
                uid:row.uid, displayIndex, comment:row.name, content:row.content, disable:!row.enabled,
                key:strategy.keys.map(String), keysecondary:strategy.keys_secondary.keys.map(String),
                selectiveLogic:['and_any','not_all','not_any','and_all'].indexOf(strategy.keys_secondary.logic),
                constant:strategy.type === 'constant', selective:strategy.type === 'selective',
                vectorized:strategy.type === 'vectorized', scanDepth:strategy.scan_depth === 'same_as_global' ? null : strategy.scan_depth,
                position:positions.indexOf(position.type), role:['system','user','assistant'].indexOf(position.role),
                order:position.order, depth:position.depth, probability:row.probability, useProbability:true,
                excludeRecursion:recursion.prevent_incoming, preventRecursion:recursion.prevent_outgoing,
                delayUntilRecursion:recursion.delay_until ?? false, ...row.effect,
                group:row.group ?? '', groupOverride:row.groupOverride ?? false, groupWeight:row.groupWeight ?? 100,
                caseSensitive:row.caseSensitive ?? null, matchWholeWords:row.matchWholeWords ?? null,
                outletName:row.outletName ?? '', extra:row.extra && rt.clone(row.extra)
            }]
        }))}
    }
    async function saveWorldInfo(name:string, info: NonNullable<ReturnType<typeof worldInfo>>) {
        await replaceWorldbook(name, Object.values(info.entries).map(row => ({
            uid:row.uid, name:row.comment, content:row.content, enabled:!row.disable,
            strategy: {type:row.constant ? 'constant' : row.vectorized ? 'vectorized' : 'selective', keys:row.key,
                keys_secondary:{keys:row.keysecondary, logic:['and_any','not_all','not_any','and_all'][row.selectiveLogic]},
                scan_depth:row.scanDepth ?? 'same_as_global'},
            position:{type:positions[row.position], role:(['system','user','assistant'] as Role[])[row.role],
                order:row.order, depth:row.depth},
            probability:row.useProbability ? row.probability : 100,
            recursion:{prevent_incoming:row.excludeRecursion, prevent_outgoing:row.preventRecursion,
                delay_until:Number(row.delayUntilRecursion) || null},
            effect:{sticky:row.sticky, cooldown:row.cooldown, delay:row.delay},
            group:row.group, groupOverride:row.groupOverride, groupWeight:row.groupWeight,
            caseSensitive:row.caseSensitive ?? undefined, matchWholeWords:row.matchWholeWords ?? undefined,
            outletName:row.outletName, extra:row.extra
        })))
    }
    function asKey(key: string | RegExp) {
        const pattern = /^\/(.+)\/([a-z]*)$/i.exec(String(key))
        if (pattern) try { return new RegExp(pattern[1], pattern[2]) } catch {}
        return key
    }
    async function getWorldbook(name: string) {
        const rows = rt.clone(linkedBook(name).entries!)
        for (const row of rows) {
            if (row.strategy?.keys) row.strategy.keys = row.strategy.keys.map(asKey)
            const secondary = row.strategy?.keys_secondary
            if (secondary?.keys) secondary.keys = secondary.keys.map(asKey)
        }
        return rows
    }
    async function replaceWorldbook(name: string, entries: Input[]) {
        const book = linkedBook(name)
        const reserved = new Set(entries.map(row => row.uid))
        const ids = new Set<number>()
        const rows = entries.map((row): Entry => {
            let uid = row.uid
            if (uid == null || ids.has(uid)) {
                uid = Math.floor(Math.random() * 2147483647)
                while (reserved.has(uid) || ids.has(uid)) uid = (uid + 1) % 2147483647
            }
            ids.add(uid)
            const s = row.strategy ?? {}, secondary = s.keys_secondary ?? {}
            return {
                ...row, uid, name:row.name ?? '', enabled:row.enabled ?? true, content:row.content ?? '',
                strategy: {type:s.type ?? 'constant', keys:(s.keys ?? []).map(String),
                    keys_secondary:{logic:secondary.logic ?? 'and_any', keys:(secondary.keys ?? []).map(String)},
                    scan_depth:s.scan_depth ?? 'same_as_global'},
                position:{type:'at_depth', role:'system', depth:4, order:100, ...row.position},
                probability:row.probability ?? 100,
                recursion:{prevent_incoming:false, prevent_outgoing:false, delay_until:null, ...row.recursion},
                effect:{sticky:null, cooldown:null, delay:null, ...row.effect}
            }
        })
        const encoded = rt.clone(rows)
        if (JSON.stringify(book.entries) === JSON.stringify(encoded)) return
        book.entries = encoded
        const books = rt.action().books ??= Object.create(null)
        books[name] = encoded
        await rt.eventEmit(rt.events.WORLDINFO_UPDATED, name, worldInfo(name))
    }
    async function updateWorldbookWith(name: string, updater: (rows: Entry[]) => Input[] | Promise<Input[]>) {
        const chat = rt.state.chatId
        const updated = await updater(await getWorldbook(name))
        if (rt.state.chatId !== chat) throw Error('会话已切换，世界书未保存')
        await replaceWorldbook(name, updated)
        return getWorldbook(name)
    }
    async function createWorldbookEntries(name: string, rows: Input[]) {
        const worldbook = await updateWorldbookWith(name, old => [...old, ...rows])
        return {worldbook, new_entries:worldbook.slice(worldbook.length - rows.length)}
    }
    async function deleteWorldbookEntries(name: string, predicate: (row: Entry, i: number, old: Entry[]) => boolean) {
        const deleted_entries: Entry[] = []
        const worldbook = await updateWorldbookWith(name, old => old.filter((row, i) => {
            if (!predicate(row, i, old)) return true
            deleted_entries.push(row)
            return false
        }))
        return {worldbook, deleted_entries}
    }
    return {
        worldInfo, saveWorldInfo,
        api: {
            rebindChatWorldbook, getOrCreateChatWorldbook,
            getOrCreateChatLorebook: (name?:string) => getOrCreateChatWorldbook('current', name),
            setChatLorebook: (name:string|null) => rebindChatWorldbook('current', name),
            getCharWorldbookNames, getChatWorldbookName, getGlobalWorldbookNames, getWorldbookNames, getWorldbook,
            replaceWorldbook, updateWorldbookWith, createWorldbookEntries, deleteWorldbookEntries,
            getCharLorebooks: ({name}: {name?: string} = {}) => getCharWorldbookNames(name),
            getLorebooks:getWorldbookNames, getChatLorebook:getChatWorldbookName,
            getLorebookSettings: () => ({selected_global_lorebooks:getGlobalWorldbookNames()})
        }
    }
}
