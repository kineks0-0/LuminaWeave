import type { createDisplay } from './display'
import type { Change } from './messages'
import type { createSlash } from './slash'
import type { Fields, Helper, Tavern } from './contract'
import type { createGeneration } from './generation'
import type { createProfiles } from './profiles'
import type { createPrompts } from './prompts'

export function createContext(rt: Tavern, helper: Helper, generation: ReturnType<typeof createGeneration>,
    profiles: ReturnType<typeof createProfiles>, prompts: ReturnType<typeof createPrompts>, slash: ReturnType<typeof createSlash>,
    display: ReturnType<typeof createDisplay>['api']) {
    const {api, variable, variants} = helper
    const {clone} = rt
    const builtin = {
        duringGenerating: rt.duringGenerating,
        uuidv4: () => typeof crypto !== 'undefined' && crypto.randomUUID
            ? crypto.randomUUID()
            : 'xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx'.replace(/[xy]/g, c => {
                const r = Math.random() * 16 | 0
                return (c === 'x' ? r : (r & 3 | 8)).toString(16)
            }),
        copyText: (text: string) => typeof navigator !== 'undefined' && navigator.clipboard
            ? navigator.clipboard.writeText(String(text)) : Promise.resolve()
    }
    function variableApi(global: boolean) {
        return {
            get: (key: string, args?: Fields) => variable('get', key, undefined, global, args),
            set: (key: string, value: unknown, args?: Fields) => variable('set', key, value, global, args),
            add: (key: string, value: unknown) => variable('add', key, value, global),
            inc: (key: string) => variable('inc', key, 1, global),
            dec: (key: string) => variable('dec', key, -1, global),
            has: (key: string) => variable('has', key, undefined, global),
            del: (key: string) => variable('delete', key, undefined, global)
        }
    }

    let metadata: Fields = {}
    let settings: Fields = {}
    let storedSettings: unknown
    let snapshot: typeof rt.state | undefined
    let variables: Fields | undefined
    function sync() {
        const stored = rt.state.scopes?.character?.extensionSettings
        if (stored !== storedSettings) {
            storedSettings = stored
            settings = clone((stored ?? {}) as Fields)
        }
        if (snapshot === rt.state) return
        snapshot = rt.state
        metadata = clone(snapshot.metadata ?? {})
        variables = undefined
    }
    function chatMetadata() {
        sync()
        if (variables !== rt.state.variables) {
            variables = rt.state.variables
            metadata.variables = api.getVariables()
        }
        return metadata
    }
    function saveMetadata() {
        const {variables: local, ...rest} = chatMetadata()
        if (JSON.stringify(rest) !== JSON.stringify(rt.state.metadata ?? {})) {
            rt.action().metadata = rt.state.metadata = clone(rest)
        }
        if (JSON.stringify(local) !== JSON.stringify(rt.state.variables)) api.replaceVariables((local ?? {}) as Fields)
    }
    function updateChatMetadata(values: Fields, reset = false) {
        const old = chatMetadata()
        metadata = {...(reset ? {variables: {}} : old), ...values}
        saveMetadata()
    }

    function rows() {
        return rt.state.messages.map((m, i) => {
            const {swipe_id, swipes, swipes_data, swipes_info} = variants(m, i)
            return {
                name: m.name, mes: m.text, is_user: !!m.user, is_system: !!m.is_hidden || m.role === 'system', send_date: m.sentAt,
                swipe_id, swipes, variables: swipes_data, swipe_info: swipes_info, extra: swipes_info[swipe_id]
            }
        })
    }
    let messages: typeof rt.state.messages | undefined
    let revision: number
    let editable: ReturnType<typeof rows>
    let original: ReturnType<typeof rows>
    function chat() {
        if (messages !== rt.state.messages || revision !== rt.messageRevision) {
            revision = rt.messageRevision
            messages = rt.state.messages
            original = rows()
            editable = clone(original)
        }
        return editable
    }
    async function saveChat() {
        saveMetadata()
        const list = chat()
        if (list.length !== original.length) throw Error('请使用消息接口增删楼层')
        const changes: Change[] = []
        list.forEach((row, i) => {
            const before = original[i]
            if (JSON.stringify(row) === JSON.stringify(before)) return
            const change: Change = {message_id: i}
            if (row.name !== before.name) change.name = row.name
            if (row.is_system !== before.is_system) change.is_hidden = row.is_system
            if (row.is_user !== before.is_user) change.role = row.is_user ? 'user' : 'assistant'
            if (row.mes !== before.mes) change.message = row.mes
            if (JSON.stringify(row.extra) !== JSON.stringify(before.extra)) change.extra = row.extra
            const swiped = row.swipe_id !== before.swipe_id
            if (swiped || JSON.stringify(row.swipes) !== JSON.stringify(before.swipes)) {
                change.swipe_id = row.swipe_id
                if (JSON.stringify(row.swipes) !== JSON.stringify(before.swipes)) change.swipes = row.swipes
            }
            if (JSON.stringify(row.variables) !== JSON.stringify(before.variables)) change.swipes_data = row.variables
            if (JSON.stringify(row.swipe_info) !== JSON.stringify(before.swipe_info)) change.swipes_info = row.swipe_info
            if (Object.keys(change).length > 1) changes.push(change)
        })
        if (changes.length) await api.setChatMessages(changes)
        messages = undefined
    }

    function getCharacterCardFields() {
        const p = profiles.getCharData()!
        return {description: p.description, personality: p.personality, scenario: p.scenario,
            persona: profiles.getPersona().description, system: p.system_prompt, mesExamples: p.mes_example,
            jailbreak: p.post_history_instructions, version: p.character_version, creatorNotes: p.creator_notes,
            firstMessage: p.first_mes, alternateGreetings: p.alternate_greetings}
    }
    async function saveReply({type = 'normal', getMessage, reasoning}: {type?: string, getMessage: string, reasoning?: string}) {
        const extra = reasoning ? {reasoning} : {}
        if (type === 'normal') return api.createChatMessages([{role:'assistant', message:getMessage, extra}])
        const last = api.getLastMessageId()
        if (last < 0 || rt.state.messages[last].user) throw Error('没有可修改的角色回复')
        if (!['append', 'continue', 'appendFinal'].includes(type)) throw Error('不支持此回复类型')
        return api.setChatMessages([{message_id:last, message:rt.state.messages[last].text + getMessage,
            extra:{...chat()[last].extra, ...extra}}])
    }
    // 与宿主未加载分词资源时的文本估算规则一致。
    async function getTokenCountAsync(text: string, padding = 0) {
        const ascii = text.replace(/[^\x00-\x7f]/g, '').length
        return text.length - ascii + Math.ceil(ascii / 4) + padding
    }
    function bind(events: Pick<Helper['api'], 'eventOn' | 'eventOnce' | 'eventRemoveListener' | 'eventMakeFirst' | 'eventMakeLast' | 'eventEmit'>, id?: string) {
        const model = generation.api(id)
        const context = {
            eventSource: {
                on: events.eventOn, once: events.eventOnce, removeListener: events.eventRemoveListener, off: events.eventRemoveListener,
                emit: events.eventEmit, emitAndWait: events.eventEmit, makeFirst: events.eventMakeFirst, makeLast: events.eventMakeLast
            },
            eventTypes: rt.events, event_types: rt.events, getCurrentChatId: api.getCurrentChatId,
            get chatId() { return rt.state.chatId }, get chat_id() { return rt.state.chatId },
            get name1() { return rt.state.user }, get name2() { return rt.state.character },
            get chat() { return chat() }, get chatMetadata() { return chatMetadata() },
            get characters() { return [profiles.getCharData()] }, characterId: '0', groups: [], groupId: null,
            getCharacterCardFields, getTokenCountAsync,
            getCharacters: async () => [profiles.getCharData()],
            get tags() { return profiles.getCharData()?.tags ?? [] },
            messageFormatting: (text:string, _name:string, _system:boolean, _user:boolean, index:number) =>
                display.formatAsDisplayedMessage(text, {message_id:index}),
            updateMessageBlock: (index:number) => display.refreshOneMessage(index),
            addOneMessage: (row: {is_user?:boolean, is_system?:boolean, name:string, mes:string, extra?:Fields}) =>
                api.createChatMessages([{role:row.is_user ? 'user' : row.is_system ? 'system' : 'assistant',
                    name:row.name, message:row.mes, extra:row.extra}]),
            getTextTokens: (_tokenizer: number, text: string) => getTokenCountAsync(text),
            saveWorldInfo: helper.saveWorldInfo,
            loadWorldInfo: async (name: string) => profiles.worldInfo(name),
            get maxContext() { return rt.state.capacity ?? 0 },
            get onlineStatus() { return rt.state.model ?? 'no_connection' },
            getChatCompletionModel: () => rt.state.model, getTokenizerModel: () => rt.state.model,
            get chatCompletionSettings() { return {openai_model: rt.state.model, openai_max_context: rt.state.capacity,
                openai_max_tokens: rt.state.maxOutput, preset_settings_openai: rt.state.preset} },
            get powerUserSettings() { return {persona_description: profiles.getPersona().description} },
            variables: {local: variableApi(false), global: variableApi(true)},
            registerMacro(key: string, value: string | ((uid: string) => string)) {
                helper.macros.registerMacro(key, typeof value === 'string' ? value : () => value(builtin.uuidv4()))
            },
            unregisterMacro: helper.macros.unregisterMacro,
            substituteParams: api.substitudeMacros, substituteParamsExtended: api.substitudeMacros,
            sendMessageAsUser: (text: string) => api.createChatMessages([{role:'user', message:text}]),
            sendSystemMessage: (type: string, text: string, extra = {}) => api.createChatMessages([{role:'system', message:text, extra:{type,...extra}}]),
            deleteLastMessage: () => api.deleteChatMessages([api.getLastMessageId()]),
            executeSlashCommandsWithOptions: slash(id).execute,
            saveReply,
            generate: async (type = 'normal', options: {quiet_prompt?: string} = {}) => {
                if (type === 'normal') return slash(id).api.triggerSlash('/trigger')
                if (type === 'quiet') return model.generate({user_input: options.quiet_prompt ?? ''})
                throw Error('不支持此生成类型')
            },
            generateQuietPrompt: (prompt: string | {quietPrompt: string} = '') =>
                model.generate({user_input: typeof prompt === 'string' ? prompt : prompt.quietPrompt}),
            stopGeneration: model.stopAllGeneration,
            get extensionPrompts() { return prompts.extensionPrompts() }, setExtensionPrompt: prompts.setExtensionPrompt,
            get extensionSettings() { sync(); return settings },
            set extensionSettings(value: Fields) { sync(); settings = value || {} },
            async saveSettingsDebounced() {
                sync()
                const option = {type:'character'}
                api.replaceVariables({...api.getVariables(option), extensionSettings:settings}, option)
                await rt.eventEmit(rt.events.SETTINGS_UPDATED)
            },
            saveChat, updateChatMetadata, saveMetadata: async () => saveMetadata(),
            uuidv4: builtin.uuidv4, isMobile: () => typeof navigator !== 'undefined' && /Android|Mobile/.test(navigator.userAgent),
            getCurrentLocale: () => typeof navigator === 'undefined' ? 'zh-CN' : navigator.language
        }
        return Object.defineProperties({getContext: () => context}, Object.getOwnPropertyDescriptors(context))
    }
    const version = () => '4.13.1'
    const extensionType = (id: string) => ['JS-Slash-Runner', 'regex'].includes(id.replace(/^third-party\//,'')) ? 'system' : null
    helper.extend({
        getMessageId(name: string) {
            const match = /^TH-message--(\d+)--\d+(?:_\d+)?$/.exec(name)
            if (!match) throw Error('请传入消息 iframe 名称')
            return Number(match[1])
        },
        builtin, getTavernHelperVersion: version, getFrontendVersion: version,
        getTavernVersion: () => '1.21.1', getTavernHelperExtensionId: () => 'JS-Slash-Runner',
        isAdmin: () => false, getExtensionType: extensionType, isInstalledExtension: (id: string) => extensionType(id) !== null,
        injectPrompts: prompts.injectPrompts, uninjectPrompts: prompts.uninjectPrompts
    })
    Object.assign(window, {SillyTavern: bind(api)})
    return bind
}
