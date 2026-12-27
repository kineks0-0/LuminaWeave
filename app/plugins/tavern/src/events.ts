type Listener = (...args: unknown[]) => unknown
type Owner = string | symbol | undefined
type Entry = {id: Owner, fn: Listener, once: boolean, script?: () => string}

export function createEvents() {
    const events = {
        APP_READY: 'app_ready', CHAT_CHANGED: 'chat_id_changed',
        MESSAGE_SENT: 'message_sent', MESSAGE_RECEIVED: 'message_received', MESSAGE_EDITED: 'message_edited',
        CHARACTER_MESSAGE_RENDERED: 'character_message_rendered', USER_MESSAGE_RENDERED: 'user_message_rendered',
        MESSAGE_UPDATED: 'message_updated', MESSAGE_DELETED: 'message_deleted', MESSAGE_SWIPED: 'message_swiped',
        MESSAGE_REASONING_EDITED: 'message_reasoning_edited', MESSAGE_REASONING_DELETED: 'message_reasoning_deleted',
        MESSAGE_SWIPE_DELETED: 'message_swipe_deleted', MORE_MESSAGES_LOADED: 'more_messages_loaded',
        GENERATION_AFTER_COMMANDS: 'GENERATION_AFTER_COMMANDS', GENERATE_AFTER_DATA: 'generate_after_data',
        GENERATION_STARTED: 'generation_started', GENERATION_ENDED: 'generation_ended',
        GENERATION_STOPPED: 'generation_stopped', STREAM_TOKEN_RECEIVED: 'stream_token_received',
        CHAT_COMPLETION_SETTINGS_READY: 'chat_completion_settings_ready',
        CHAT_COMPLETION_PROMPT_READY: 'chat_completion_prompt_ready', CHARACTER_EDITED: 'character_edited',
        SETTINGS_LOADED: 'settings_loaded', CHATCOMPLETION_MODEL_CHANGED: 'chatcompletion_model_changed',
        SMOOTH_STREAM_TOKEN_RECEIVED: 'stream_token_received', ONLINE_STATUS_CHANGED: 'online_status_changed',
        PRESET_CHANGED: 'preset_changed', SETTINGS_UPDATED: 'settings_updated',
        EXTENSIONS_FIRST_LOAD: 'extensions_first_load', EXTENSION_SETTINGS_LOADED: 'extension_settings_loaded',
        WORLDINFO_UPDATED: 'worldinfo_updated', WORLDINFO_SETTINGS_UPDATED: 'worldinfo_settings_updated',
        WORLDINFO_ENTRIES_LOADED: 'worldinfo_entries_loaded', WORLDINFO_SCAN_DONE: 'worldinfo_scan_done'
    }
    const iframeEvents = {
        MESSAGE_IFRAME_RENDER_STARTED: 'message_iframe_render_started',
        MESSAGE_IFRAME_RENDER_ENDED: 'message_iframe_render_ended',
        GENERATION_REQUESTED: 'js_generation_requested',
        GENERATION_STARTED: 'js_generation_started',
        STREAM_TOKEN_RECEIVED_FULLY: 'js_stream_token_received_fully',
        STREAM_TOKEN_RECEIVED_INCREMENTALLY: 'js_stream_token_received_incrementally',
        REASONING_TOKEN_RECEIVED_FULLY: 'js_reasoning_token_received_fully',
        REASONING_TOKEN_RECEIVED_INCREMENTALLY: 'js_reasoning_token_received_incrementally',
        GENERATION_ENDED: 'js_generation_ended'
    }
    const context = window as Window & {getScriptId?: () => string, getScriptName?: () => string}
    const listeners = new Map<string, Set<Entry>>()
    const source = Math.random().toString(36).slice(2)
    function eventsFor(owner: () => Owner, scriptName?: string) {
        function remove(name: string, fn?: Listener) {
            const entries = listeners.get(name)
            if (!entries) return
            const id = owner()
            for (const entry of entries) {
                if (entry.id === id && (!fn || entry.fn === fn)) entries.delete(entry)
            }
            if (!entries.size) listeners.delete(name)
        }
        function subscribe(name: string, fn: Listener, once = false, order?: 'first' | 'last') {
            if (order) remove(name, fn)
            const entries = listeners.get(name) ?? new Set<Entry>()
            const id = owner()
            const entry = [...entries].find(e => e.fn === fn && e.id === id) ??
                {fn, once, id, script: scriptName === undefined ? context.getScriptName : () => scriptName}
            if (order === 'first') listeners.set(name, new Set([entry, ...entries]))
            else listeners.set(name, entries.add(entry))
            return {stop() {
                const current = listeners.get(name)
                if (current?.delete(entry) && !current.size) listeners.delete(name)
            }}
        }
        function clear(fn?: Listener) {
            for (const name of listeners.keys()) remove(name, fn)
        }
        return {
            eventOn: (name: string, fn: Listener) => subscribe(name, fn),
            eventOnce: (name: string, fn: Listener) => subscribe(name, fn, true),
            eventMakeFirst: (name: string, fn: Listener) => subscribe(name, fn, false, 'first'),
            eventMakeLast: (name: string, fn: Listener) => subscribe(name, fn, false, 'last'),
            eventRemoveListener: remove, eventClearListener: clear,
            eventClearEvent: (name: string) => remove(name), eventClearAll: () => clear()
        }
    }
    let generating = false, generationType = 'normal'
    async function eventEmit(name: string, ...args: unknown[]) {
        if (name === '__lwRelay') {
            if (args.shift() === source) return
            name = String(args.shift())
        }
        if (name === events.GENERATION_STARTED) {
            generating = true
            generationType = String(args[0] ?? 'normal')
        }
        if (name === events.GENERATION_ENDED || name === events.GENERATION_STOPPED) generating = false
        const entries = listeners.get(name)
        if (entries) for (const entry of [...entries]) {
            const current = listeners.get(name)
            if (!current?.has(entry)) continue
            if (entry.once) {
                current.delete(entry)
                if (!current.size) listeners.delete(name)
            }
            const {getScriptId, getScriptName} = context
            const {fn, script, id} = entry
            if (script && typeof id === 'string') {
                context.getScriptId = () => id
                context.getScriptName = script
            }
            try { await fn(...args) }
            catch (error) { console.error(`lumina:event-error:${script?.() || name} · ${String(error)}`) }
            finally {
                if (script) Object.assign(context, {getScriptId, getScriptName})
            }
        }
    }
    async function receive(name: string, ...args: unknown[]) {
        await eventEmit(name, ...args)
        if (name === 'pagehide') listeners.clear()
    }
    const internal = Symbol()
    return {
        events, iframeEvents, listeners, eventsFor, eventEmit, receive, source,
        eventApi: eventsFor(() => context.getScriptId?.()), onInternal: eventsFor(() => internal).eventOn,
        duringGenerating: () => generating, get generationType() { return generationType }
    }
}
