import type { Role, Tavern } from './contract'

export type Injection = {
    id: string, content: string, position: 'none' | 'in_chat', role: Role, depth: number,
    filter?: () => boolean | Promise<boolean>, should_scan?: boolean
}

export function createPrompts(rt: Tavern) {
    const roles: Role[] = ['system', 'user', 'assistant']
    const prompts = new Map<string, Injection & {once: boolean}>()
    function uninjectPrompts(ids: string[]) {
        for (const id of ids) prompts.delete(id)
    }
    function validate(rows: Omit<Injection, "id">[]) {
        for (const row of rows) {
            if (row.should_scan) throw Error('暂不支持使用注入提示词扫描世界书')
            if (!roles.includes(row.role) || !Number.isInteger(row.depth) || row.depth < 0) throw Error('无效的注入位置或角色')
        }
    }
    function injectPrompts(rows: Injection[], {once = false} = {}) {
        validate(rows)
        const inserted = rows.map(row => ({...row, once}))
        for (const row of inserted) prompts.set(row.id, row)
        return {uninject() {
            for (const row of inserted) if (prompts.get(row.id) === row) prompts.delete(row.id)
        }}
    }
    async function setExtensionPrompt(id: string, content: string, position: number, depth: number,
        scan = false, role = 0, filter?: Injection['filter']) {
        if (!content) return uninjectPrompts([id])
        injectPrompts([{id, content, position: position === 1 ? 'in_chat' : 'none', depth, role: roles[role], should_scan: scan, filter}])
    }
    async function collect(extra: Omit<Injection, 'id'>[] = [], includeRegistered = true) {
        validate(extra)
        const selected = []
        for (const row of includeRegistered ? [...prompts.values(), ...extra] : extra) {
            if (row.position !== 'in_chat' || (row.filter && !await row.filter())) continue
            if ('id' in row && 'once' in row && row.once) {
                if (prompts.get(row.id as string) !== row) continue
                prompts.delete(row.id as string)
            }
            selected.push({role: row.role, content: row.content, depth: row.depth, position: row.position})
        }
        return selected.sort((a,b) => b.depth - a.depth)
    }
    rt.onInternal(rt.events.CHAT_COMPLETION_SETTINGS_READY, async ({messages}) => {
        for (const row of await collect()) {
            messages.splice(Math.max(0, messages.length - row.depth), 0, {role: row.role, content: row.content})
        }
    })
    function extensionPrompts() {
        return Object.fromEntries([...prompts.values()].map(p => [p.id, {
            value: p.content, position: p.position === 'in_chat' ? 1 : -1, depth: p.depth,
            role: roles.indexOf(p.role), scan: false, filter: p.filter
        }]))
    }
    return {injectPrompts, uninjectPrompts, setExtensionPrompt, extensionPrompts, collect, get active() { return prompts.size > 0 }}
}
