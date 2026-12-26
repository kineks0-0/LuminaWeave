import type { Helper } from './contract'
import type { Entry, Input } from './worldbooks'

export function createLorebook({api}: Helper) {
    function legacy(row: Entry, display_index: number) {
        const {strategy, position, recursion} = row
        return {
            uid: row.uid, display_index, comment: row.name, enabled: row.enabled, content: row.content,
            type: strategy.type, constant: strategy.type === 'constant', keys: strategy.keys.map(String),
            filters: strategy.keys_secondary.keys.map(String), logic: strategy.keys_secondary.logic,
            scan_depth: strategy.scan_depth, probability: row.probability,
            position: position.type === 'at_depth' ? 'at_depth_as_' + position.role : position.type,
            depth: position.depth, order: position.order,
            case_sensitive: row.caseSensitive ?? 'same_as_global', match_whole_words: row.matchWholeWords ?? 'same_as_global',
            group: row.group ?? '', group_prioritized: row.groupOverride ?? false, group_weight: row.groupWeight ?? 100,
            outlet_name: row.outletName, extra: row.extra,
            exclude_recursion: recursion.prevent_incoming, prevent_recursion: recursion.prevent_outgoing,
            delay_until_recursion: recursion.delay_until ?? false, ...row.effect
        }
    }
    type Row = Partial<ReturnType<typeof legacy>>
    function modern(row: Row): Input {
        const role = row.position?.split('at_depth_as_')[1]
        const delay = row.delay_until_recursion
        return {
            uid: row.uid, name: row.comment, content: row.content, enabled: row.enabled, probability: row.probability,
            strategy: {type: row.type ?? (row.constant ? 'constant' : 'selective'), keys: row.keys,
                keys_secondary: {keys: row.filters, logic: row.logic}, scan_depth: row.scan_depth},
            position: {type: role ? 'at_depth' : row.position ?? 'before_character_definition',
                role: role === 'user' || role === 'assistant' ? role : 'system', depth: row.depth ?? 4, order: row.order ?? 100},
            caseSensitive: typeof row.case_sensitive === 'boolean' ? row.case_sensitive : undefined,
            matchWholeWords: typeof row.match_whole_words === 'boolean' ? row.match_whole_words : undefined,
            group: row.group, groupOverride: row.group_prioritized, groupWeight: row.group_weight,
            outletName: row.outlet_name, extra: row.extra,
            recursion: {prevent_incoming: row.exclude_recursion ?? false, prevent_outgoing: row.prevent_recursion ?? false,
                delay_until: delay ? Number(delay) : null},
            effect: {sticky: row.sticky ?? null, cooldown: row.cooldown ?? null, delay: row.delay ?? null}
        }
    }
    async function getLorebookEntries(name: string, {filter}: {filter?: 'none' | Row} = {}) {
        const entries = (await api.getWorldbook(name)).map(legacy)
        if (!filter || filter === 'none') return entries
        return entries.filter(row => Object.entries(filter).every(([key, value]) =>
            JSON.stringify(row[key as keyof Row]) === JSON.stringify(value)))
    }
    const replaceLorebookEntries = (name: string, entries: Row[]) => api.replaceWorldbook(name, entries.map(modern))
    async function updateLorebookEntriesWith(name: string, updater: (entries: ReturnType<typeof legacy>[]) => Row[] | Promise<Row[]>) {
        await replaceLorebookEntries(name, await updater(await getLorebookEntries(name)))
        return getLorebookEntries(name)
    }
    function setLorebookEntries(name: string, patches: Row[]) {
        return updateLorebookEntriesWith(name, rows => rows.map(row => ({...row, ...patches.find(p => p.uid === row.uid)})))
    }
    async function createLorebookEntries(name: string, additions: Row[]) {
        const {worldbook, new_entries} = await api.createWorldbookEntries(name, additions.map(modern))
        return {entries: worldbook.map(legacy), new_uids: new_entries.map(row => row.uid)}
    }
    async function deleteLorebookEntries(name: string, ids: number[]) {
        const {worldbook, deleted_entries} = await api.deleteWorldbookEntries(name, row => ids.includes(row.uid))
        return {entries: worldbook.map(legacy), delete_occurred: deleted_entries.length > 0}
    }
    return {getLorebookEntries, replaceLorebookEntries, updateLorebookEntriesWith, setLorebookEntries,
        createLorebookEntries, deleteLorebookEntries}
}
