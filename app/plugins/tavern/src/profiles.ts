import type { Helper, Rule, Tavern, ScriptNode } from './contract'

export function createProfiles(rt: Tavern, helper: Helper) {
    const {api} = helper
    const profile = () => rt.state.profile ?? {}
    const avatar = () => rt.state.avatar ?? rt.state.character + '.png'
    const personaId = () => rt.state.personaId ?? null
    const matches = (name: string) => ['current', rt.state.character, avatar()].includes(name)
    const rawRules = (scope: string) => profile().regexes?.[scope] ?? []
    const positions = {user_input: 1, ai_output: 2, slash_command: 3, world_info: 5, reasoning: 6}
    function regex(rule: Rule, scope: string) {
        return {
            id: rule.id, script_name: rule.scriptName, enabled: !rule.disabled, scope,
            find_regex: rule.findRegex, replace_string: rule.replaceString, trim_strings: [...rule.trimStrings],
            source: Object.fromEntries(Object.entries(positions).map(([key, n]) => [key, rule.placement.includes(n)])),
            destination: {display: !rule.promptOnly || rule.markdownOnly, prompt: !rule.markdownOnly || rule.promptOnly},
            run_on_edit: rule.runOnEdit, substitute_regex: rule.substituteRegex, min_depth: rule.minDepth ?? null, max_depth: rule.maxDepth ?? null
        }
    }
    type RegexOptions = {type?: string, name?: string, scope?: string, enable_state?: string}
    type RegexEntry = ReturnType<typeof regex>
    function getTavernRegexes({type, name, scope = 'all', enable_state}: RegexOptions = {}): RegexEntry[] {
        if (!type) return (scope === 'all' ? ['global','character'] : [scope])
            .flatMap(type => getTavernRegexes({type}))
            .filter(row => !enable_state || enable_state === 'all' || row.enabled === (enable_state === 'enabled'))
        if (type === 'character' && name && !matches(name)) throw Error('未关联此角色')
        if (type === 'preset' && name && name !== 'in_use' && name !== rt.state.preset) throw Error('未启用此预设')
        return rawRules(type).map(rule => regex(rule, type))
    }
    async function replaceTavernRegexes(rows: RegexEntry[], options: RegexOptions = {}) {
        const target = options.type ?? options.scope
        if (target !== 'character' || rt.messageId != null || !rt.state.profile?.regexes) throw Error('仅允许修改当前角色的正则')
        getTavernRegexes({type:target, name:options.name})
        const rules = rows.map(row => ({
            id:row.id, scriptName:row.script_name, disabled:!row.enabled,
            findRegex:row.find_regex, replaceString:row.replace_string, trimStrings:row.trim_strings ?? [],
            placement:Object.entries(positions).filter(([key]) => row.source[key]).map(([,n]) => n),
            markdownOnly:row.destination.display, promptOnly:row.destination.prompt,
            runOnEdit:row.run_on_edit, minDepth:row.min_depth ?? undefined, maxDepth:row.max_depth ?? undefined, substituteRegex:row.substitute_regex ?? 0
        }))
        rt.action().characterRegexes = rt.state.profile.regexes.character = rules
    }
    async function updateTavernRegexesWith(fn: (rows: RegexEntry[]) => RegexEntry[] | Promise<RegexEntry[]>, options: RegexOptions) {
        const chat = rt.state.chatId
        const rows = await fn(getTavernRegexes(options))
        if (chat !== rt.state.chatId) throw Error('会话已切换')
        await replaceTavernRegexes(rows, options)
        return getTavernRegexes(options)
    }
    function formatAsTavernRegexedString(text: string, source: keyof typeof positions, destination: 'display' | 'prompt',
        {depth, character_name}: {depth?: number, character_name?: string} = {}) {
        const expand = (value: string) => api.substitudeMacros(value.replace(/\{\{char\}\}/gi, () => character_name ?? rt.state.character))
        for (const scope of ['global', 'preset', 'character']) for (const r of rawRules(scope)) {
            const mapped = regex(r, scope)
            if (!mapped.enabled || !mapped.source[source] || !mapped.destination[destination]) continue
            if (depth != null && (depth < (r.minDepth ?? 0) || (r.maxDepth != null && r.maxDepth >= 0 && depth > r.maxDepth))) continue
            const find = r.substituteRegex ? expand(r.findRegex) : r.findRegex
            const literal = /^\/(.*)\/([a-z]*)$/s.exec(find)
            let pattern
            try { pattern = literal ? new RegExp(literal[1], literal[2]) : new RegExp(find, 'g') }
            catch { continue }
            text = text.replace(pattern, (...args) => expand(r.replaceString.replace(/\{\{match\}\}|\$(&|\d+|\$)/gi, (_, key) => {
                if (key === '$') return '$'
                const value = args[!key || key === '&' ? 0 : Number(key)] ?? ''
                return r.trimStrings.reduce((s: string, trim) => s.split(expand(trim)).join(''), value)
            })))
        }
        return text
    }
    type Target = {type: string}
    function visit(nodes: ScriptNode[], fn: (script: ScriptNode) => void) {
        for (const node of nodes) {
            if (node.type === 'folder') visit(node.scripts ?? [], fn)
            else fn(node)
        }
    }
    // 目录修改在下一轮加载时生效。当前按钮和变量仍属于启动时的脚本。
    const presetIds = new Set<string>()
    visit(profile().presetScriptTrees ?? [], script => presetIds.add(script.id))
    const scriptType = (id?: string) => id && presetIds.has(id) ? 'preset' : 'character'

    function getScriptTrees({type}: Target): ScriptNode[] {
        if (type !== 'character' && type !== 'preset') return []
        const trees = rt.clone<ScriptNode[]>(type === 'preset' ? profile().presetScriptTrees ?? [] : profile().scriptTrees ?? (profile().scripts ?? []).map(script => ({
            ...script, type: 'script', enabled: true
        })))
        visit(trees, script => {
            script.button ??= {enabled:true, buttons:[]}
            script.data ??= {}
            if (rt.messageId == null && scriptType(script.id) !== type) return
            if (script.button.enabled && script.id in helper.buttons) script.button.buttons = api.getScriptButtons(script.id)
            const data = rt.state.scopes?.['script:' + script.id]
            if (data) script.data = rt.clone(data)
        })
        return trees
    }
    function replaceScriptTrees(trees: ScriptNode[], {type}: Target) {
        const key = type === 'preset' ? 'presetScriptTrees' : 'scriptTrees'
        if (!['character','preset'].includes(type) || rt.messageId != null || !rt.state.profile?.[key])
            throw Error('仅已授权的角色脚本和预设脚本可修改对应目录')
        const next = rt.clone(trees)
        visit(next, script => {
            if (typeof script.content !== 'string') throw TypeError('缺少脚本内容')
            if (scriptType(script.id) !== type) return
            if (script.button?.enabled && script.id in helper.buttons &&
                JSON.stringify(script.button.buttons) !== JSON.stringify(helper.buttons[script.id])) {
                api.replaceScriptButtons(script.button.buttons, script.id)
            }
            if (script.data && rt.state.scopes?.['script:' + script.id]) {
                api.replaceVariables(script.data, {type:'script', script_id:script.id})
            }
        })
        rt.state.profile[key] = next
        rt.action()[key] = next
    }
    function updateScriptTreesWith(fn: (trees: ScriptNode[]) => ScriptNode[] | Promise<ScriptNode[]>, target: Target) {
        const chat = rt.state.chatId
        const save = (next: ScriptNode[]) => {
            if (rt.state.chatId !== chat) throw Error('会话已切换')
            replaceScriptTrees(next, target)
            return getScriptTrees(target)
        }
        const result = fn(getScriptTrees(target))
        return Array.isArray(result) ? save(result) : result.then(save)
    }
    function scriptInfo(id?: string) {
        let info = ''
        visit(getScriptTrees({type:scriptType(id)}), script => { if (script.id === id) info = script.info ?? '' })
        return info
    }
    function replaceScriptInfo(info: string, id = window.getScriptId?.()) {
        const target = {type:scriptType(id)}
        const trees = getScriptTrees(target)
        visit(trees, script => { if (script.id === id) script.info = info })
        replaceScriptTrees(trees, target)
    }
    function getAllEnabledScriptButtons() {
        return Object.fromEntries(Object.entries(helper.buttons).flatMap(([id, list]) => {
            if (rt.state.hiddenButtons?.includes(id)) return []
            const visible = list.filter(b => b.visible !== false).map(b => ({
                button_id: 'script_button_' + id + ':' + b.name, button_name: b.name
            }))
            return visible.length ? [[id, visible]] : []
        }))
    }
    function getPersona(id = 'current') {
        if (!['current', personaId(), rt.state.user].includes(id)) throw Error('未关联此身份')
        return {
            avatar_id: personaId(), avatar: personaId(), name: rt.state.user, title: '',
            description: profile().personaDescription ?? '', is_default: !!profile().defaultPersona,
            lorebook: rt.state.books?.find(b => b.sources.includes('Persona'))?.name ?? '',
            connections: [], position: 0, depth: 0, role: 0
        }
    }
    function getCharData(name = 'current') {
        if (!matches(name)) return null
        const p = profile()
        const data = {
            name: rt.state.character, description: p.description ?? '', personality: p.personality ?? '',
            scenario: p.scenario ?? '', mes_example: p.mes_example ?? '', first_mes: p.first_mes ?? '',
            alternate_greetings: [...(p.alternate_greetings ?? [])], creator: p.creator ?? '',
            character_version: p.character_version ?? '', creator_notes: p.creator_notes ?? '', tags: [...(p.tags ?? [])],
            system_prompt: p.system_prompt ?? '', post_history_instructions: p.post_history_instructions ?? '',
            extensions: {
                world: api.getCharWorldbookNames().primary ?? '', regex_scripts: rt.clone(rawRules('character')),
                tavern_helper: {scripts: getScriptTrees({type:'character'}), variables: api.getVariables({type:'character'})}
            }
        }
        return {...data, avatar: avatar(), chat: rt.state.chatId, data}
    }
    async function getCharacter(name = 'current') {
        const raw = getCharData(name)
        if (!raw) throw Error('未关联此角色')
        return {
            avatar: raw.avatar, version: raw.character_version, creator: raw.creator, creator_notes: raw.creator_notes,
            worldbook: raw.extensions.world || null, description: raw.description,
            first_messages: [raw.first_mes, ...raw.alternate_greetings],
            extensions: {...raw.extensions, regex_scripts: getTavernRegexes({type:'character'})}
        }
    }
    function getPreset(name = 'in_use') {
        if (name !== 'in_use' && name !== rt.state.preset) throw Error('未启用此预设')
        return {
            ...rt.clone(rt.state.presetData ?? {prompts: [], prompts_unused: []}),
            settings: {max_context: rt.state.capacity, max_completion_tokens: rt.state.maxOutput, should_stream: true, reply_count: 1},
            extensions: {regex_scripts: getTavernRegexes({type:'preset'}), tavern_helper: {scripts: getScriptTrees({type:'preset'}), variables: api.getVariables({type:'preset'})}}
        }
    }
    const system = ({id}: {id: string}) => ['main', 'nsfw', 'jailbreak', 'enhanceDefinitions'].includes(id)
    const placeholder = ({id}: {id: string}) => ['worldInfoBefore','worldInfoAfter','charDescription','charPersonality',
        'personaDescription','scenario','dialogueExamples','chatHistory'].includes(id)
    const {worldInfo} = helper
    class RawCharacter {
        constructor(private readonly card: NonNullable<ReturnType<typeof getCharData>>) {}
        static find({name = 'current'} = {}) { return getCharData(name) }
        static findIndex(name: string) { return matches(name) ? 0 : -1 }
        getCardData() { return this.card }
        getAvatarId() { return this.card.avatar }
        getWorldName() { return this.card.extensions.world }
        getRegexScripts() { return this.card.extensions.regex_scripts }
        getCharacterBook() {
            const name = this.getWorldName()
            const book = worldInfo(name)
            if (!book) return null
            return {name, entries: Object.values(book.entries).map(row => ({
                id: row.uid, keys: row.key, secondary_keys: row.keysecondary, content: row.content,
                comment: row.comment, enabled: !row.disable, constant: row.constant, insertion_order: row.order,
                position: row.position === 1 ? 'after_char' : 'before_char', extensions: row
            }))}
        }
    }
    return {
        scriptInfo, replaceScriptInfo, getCharData, getPersona, worldInfo,
        api: {
            getCurrentCharacterName: () => rt.state.character, getCurrentCharacterId: avatar,
            getCharacterIds: () => [avatar()], getCharacterNames: () => [rt.state.character], getCharacter, getCharData,
            getCurrentPersonaName: () => rt.state.user, getCurrentPersonaId: personaId, getPersona,
            getPersonaNames: () => personaId() ? [rt.state.user] : [], getPersonaIds: () => personaId() ? [personaId()] : [],
            getCurrentCharPrimaryLorebook: () => api.getCharWorldbookNames().primary,
            RawCharacter, getPreset, isPresetSystemPrompt: system, isPresetPlaceholderPrompt: placeholder,
            isPresetNormalPrompt: (row: {id: string}) => !system(row) && !placeholder(row),
            getLoadedPresetName: () => rt.state.preset, getPresetNames: () => rt.state.preset ? [rt.state.preset] : [],
            getTavernRegexes, replaceTavernRegexes, updateTavernRegexesWith, formatAsTavernRegexedString, isCharacterTavernRegexesEnabled: () => rawRules('character').some(r => !r.disabled),
            getScriptTrees, replaceScriptTrees, updateScriptTreesWith, replaceScriptInfo, getAllEnabledScriptButtons, getScriptWorldbookName: () => null,
            getScriptInfo: () => scriptInfo((window as Window & {getScriptId?: () => string}).getScriptId?.())
        }
    }
}
