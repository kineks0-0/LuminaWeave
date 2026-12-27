import type { Fields, Message, Role, Snapshot, Tavern, Helper } from './contract'
import type { createEvents } from './events'
import type { createGeneration } from './generation'

export type Post = (action: unknown) => void
export type Mvu = {
    activate(): Promise<void>
    prepare(state: Snapshot): void | Promise<void>
    frames(): Fields | undefined
    validateMessages(messages: Fields): boolean
    onDomReady(): void | Promise<void>
    onMessageDataChange(message: Message, before: Message, index: number): Promise<void>
}
type Update = ((next: Snapshot) => Promise<void>) & {
    mountInput(): void
    syncDisplay?(): void
    patchDisplay?(html: string, original?: string | null): void
    styleDisplay?(css: string): void
    activate(): Promise<void>
    enableRelay(): void
    emit(name: string, ...args: unknown[]): Promise<void>
    frames(): Fields | undefined
    validate(messages: Fields): boolean
    scriptApi(id: string, name: string): object
    reply?: ReturnType<typeof createGeneration>['reply']
}

export function createTavernRuntime(initialState: Snapshot, messageId: number | null, post: Post, eventsFactory: typeof createEvents) {
    let disposed = false
    let observer: MutationObserver | undefined
    const globals = window as unknown as Fields
    let state = initialState
    const clone = <T>(value: T): T => JSON.parse(JSON.stringify(value))
    const getLastMessageId = () => state.messages.length - 1
    const getCurrentMessageId = () => messageId == null ? getLastMessageId() : state.messages.findIndex(m => m.id === messageId)
    const currentMessage = () => ({type: 'message', message_id: getCurrentMessageId()})
    const index = (n: number | string) => Number(n) < 0 ? state.messages.length + Number(n) : Number(n)
    const bus = eventsFactory()
    const {events, iframeEvents, listeners, eventsFor, eventApi, eventEmit, duringGenerating} = bus
    const {eventOnce} = eventApi
    const getIframeName = () => window.getScriptId
        ? 'TH-script--' + (window.getScriptName ? window.getScriptName() : '') + '--' + window.getScriptId()
        : 'TH-message--' + getCurrentMessageId() + '--0'
    if (!globals.YAML && window.jsyaml) {
        globals.YAML = {
            parse: (text: string, options?: Fields) => window.jsyaml.load(text, options),
            stringify: (value: unknown, a?: Fields, b?: Fields) => {
                const options = b && typeof b === 'object' ? b : (a && typeof a === 'object' ? a : null)
                const opts: Fields = {lineWidth: -1, noRefs: true}
                if (options && (options.defaultStringType === 'QUOTE_DOUBLE' || options.forceQuotes)) {
                    opts.forceQuotes = true
                    opts.quotingType = '"'
                }
                return window.jsyaml.dump(value, opts)
            }
        }
    }
    if (!globals.toastr) {
        const notify = (level: 'info' | 'warn' | 'error', message: unknown, title?: string) => {
            const text = title ? '[' + title + '] ' + message : String(message == null ? '' : message)
            console[level](text)
        }
        globals.toastr = {
            options: {},
            info: (msg: unknown, title?: string) => notify('info', msg, title),
            success: (msg: unknown, title?: string) => notify('info', msg, title),
            warning: (msg: unknown, title?: string) => notify('warn', msg, title),
            error: (msg: unknown, title?: string) => notify('error', msg, title),
            clear() {},
            remove() {}
        }
    }

    function errorCatched(fn: Function) {
        function report(error: unknown) {
            console.error(error instanceof Error ? error.stack : error)
            throw error
        }
        return function (this: unknown, ...args: unknown[]) {
            try {
                const result = fn.apply(this, args)
                return result && typeof result.then === 'function' ? result.then(undefined, report) : result
            } catch (error) {
                report(error)
            }
        }
    }

    let workerRelay = false
    function emitToChat(name: string, ...args: unknown[]) {
        if (disposed) return Promise.resolve()
        if (workerRelay || state.relay) post({signal: ['__lwRelay', bus.source, name, ...args]})
        return eventEmit(name, ...args)
    }

    // Android WebView 绘制悬浮工具的 SVG 按钮时可能重复绘制背景。只分离图标的合成层。
    if (messageId == null && window.document && typeof window.CSSStyleSheet?.prototype.replaceSync === 'function') {
        const icons = new CSSStyleSheet()
        icons.replaceSync(':where(button svg) { will-change: transform }')
        document.adoptedStyleSheets = [...document.adoptedStyleSheets, icons]
        observer = new MutationObserver(records => {
            for (const record of records) for (const node of record.addedNodes) {
                const root = (node as Element).shadowRoot
                if (root && !root.adoptedStyleSheets.includes(icons)) root.adoptedStyleSheets = [...root.adoptedStyleSheets, icons]
            }
        })
        observer.observe(document.documentElement, {childList: true, subtree: true})
    }

    // 每个 WebView 有独立的 window。等待者可早于发布者启动。
    function initializeGlobal(name: string, value: unknown) {
        globals[name] = value
        eventEmit('global_' + name + '_initialized')
    }
    async function waitGlobalInitialized(name: string) {
        if (globals[name] === undefined) await new Promise<void>(resolve => eventOnce('global_' + name + '_initialized', () => resolve()))
        return globals[name]
    }

    // 同一按键可能同时选择路线、扣除体力并填写输入框，只提交一次。
    type Batch = ReturnType<Tavern['action']>
    let pending: Batch | undefined, creating = 0
    function flush() {
        if (!pending || creating) return
        const batch = pending
        pending = undefined
        post(batch)
    }
    async function created(at: number, rows: {role: Role}[]) {
        creating++
        try {
            for (const [offset, row] of rows.entries()) {
                const user = row.role === 'user'
                const i = at + offset
                await eventEmit(user ? events.MESSAGE_SENT : events.MESSAGE_RECEIVED, i, 'extension')
                await eventEmit(user ? events.USER_MESSAGE_RENDERED : events.CHARACTER_MESSAGE_RENDERED, i)
            }
        } finally {
            creating--
            Promise.resolve().then(() => Promise.resolve().then(flush))
        }
    }
    function action(): Batch {
        if (disposed) return {}
        if (!pending) {
            pending = {}
            // await createChatMessages() 后紧接的 /trigger 仍属于同一次点击。
            Promise.resolve().then(() => {
                if (pending?.send && !pending.trigger) Promise.resolve().then(flush)
                else flush()
            })
        }
        return pending
    }

    function messageIndex(option: {message_id?: number | 'latest'}, writing = false) {
        const id = option.message_id
        const latest = id == null || id === 'latest'
        let i = latest ? getLastMessageId() : index(id)
        if (latest && !writing) while (i >= 0 && state.messages[i].is_hidden) i--
        if (latest && !writing && i < 0) return -1
        if (!state.messages[i]) throw new RangeError('无效的消息楼层')
        return i
    }

    let beforeWrite: Snapshot | undefined, messageRevision = 0
    function splice(at: number, remove: number, rows: Message[]) {
        if (!beforeWrite) {
            beforeWrite = state
            state = {...state, messages: state.messages.slice()}
        }
        state.messages.splice(at, remove, ...rows)
        messageRevision++
    }

    function boot(helper: Helper, mvu: Mvu | null, generation: ReturnType<typeof createGeneration>): Update {
        let ready = false
        async function receive(name: string, ...args: unknown[]) {
            if (disposed) return
            if (name === 'pagehide') {
                disposed = true
                pending = undefined
                observer?.disconnect()
                generation.dispose()
            }
            if (name === events.CHAT_COMPLETION_SETTINGS_READY) {
                const request = args[0] as {messages: unknown[]}
                const ready = {chat: request.messages, dryRun:false}
                await eventEmit(events.CHAT_COMPLETION_PROMPT_READY, ready)
                const data = {prompt:ready.chat}
                await eventEmit(events.GENERATE_AFTER_DATA, data, false)
                request.messages = data.prompt
            }
            await bus.receive(name, ...args)
        }
        if (window.document) window.addEventListener('pagehide', () => receive('pagehide'), {once:true})
        function mountInput() {
            // 部分卡片通过父页面的酒馆输入框提交选项。在 WebView 中父页面就是当前文档。
            if (typeof document !== 'undefined' && !document.querySelector('#send_form, #send_textarea, #send_but')) {
                const form = document.createElement('form')
                form.id = 'send_form'
                form.hidden = true
                form.innerHTML = '<textarea id="send_textarea"></textarea><button id="send_but" type="submit"></button>'
                const input = form.querySelector('textarea')!
                input.addEventListener('input', () => helper.fill(input.value))
                form.onsubmit = e => {
                    e.preventDefault()
                    if (messageId != null || !Array.isArray(globals.__lwCardModules)) return helper.fill(input.value)
                    const text = input.value.trim()
                    if (!text) return
                    const batch = action()
                    delete batch.draft
                    batch.send = text
                    batch.trigger = true
                    input.value = ''
                }
                document.body.appendChild(form)
            }
        }
        window.addEventListener('DOMContentLoaded', async () => {
            if (ready || disposed) return
            ready = true
            mountInput()
            if (Array.isArray(globals.__lwCardModules)) await Promise.all(globals.__lwCardModules)
            if (disposed) return
            if (messageId != null) await eventEmit(iframeEvents.MESSAGE_IFRAME_RENDER_STARTED, getIframeName())
            await eventEmit(events.SETTINGS_LOADED)
            await eventEmit(events.APP_READY)
            await eventEmit(events.CHAT_CHANGED, state.chatId)
            if (messageId == null) for (const event of state.changes || []) await eventEmit(...event)
            await mvu?.onDomReady()
            if (state.swipes && !state.changes) await eventEmit(events.MESSAGE_SWIPED, 0)
            if (messageId != null) {
                await eventEmit(events.CHARACTER_MESSAGE_RENDERED, getCurrentMessageId())
                await eventEmit(iframeEvents.MESSAGE_IFRAME_RENDER_ENDED, getIframeName())
            }
        }, {once: true})

        async function apply(next: Snapshot) {
            if (disposed) return
            const prev = beforeWrite || state
            const local = beforeWrite && state
            beforeWrite = undefined
            const switched = prev.chatId !== next.chatId
            if (switched) {
                pending = undefined
                generation.cancelPending()
            }
            const prepared = mvu && mvu.prepare(next)
            if (prepared) await prepared
            if (disposed) return
            state = next
            update.syncDisplay?.()
            if (prev.preset !== next.preset) await eventEmit(events.PRESET_CHANGED, {apiId:'openai', name:next.preset})
            if (prev.model !== next.model) await eventEmit(events.CHATCOMPLETION_MODEL_CHANGED, next.model)
            if (switched) {
                await eventEmit(events.CHAT_CHANGED, next.chatId)
                return
            }
            if (next.messages.length < prev.messages.length) await eventEmit(events.MESSAGE_DELETED, next.messages.length)
            for (const [i, m] of next.messages.entries()) {
                const old = prev.messages[i]
                const before = old || prev.messages[prev.messages.length - 1]
                if (mvu && !m.stopped && (messageId == null || m.id === messageId || i === getLastMessageId()) &&
                    before && JSON.stringify(before.data) !== JSON.stringify(m.data)) {
                    await mvu.onMessageDataChange(m, before, i)
                }
                if (old && (m.swipe_id ?? (i === 0 ? next.swipe : 0) ?? 0) !== (old.swipe_id ?? (i === 0 ? prev.swipe : 0) ?? 0)) {
                    await eventEmit(events.MESSAGE_SWIPED, i)
                    continue
                }
                if (old && old.id === m.id && old.text === m.text && old.is_hidden === m.is_hidden) continue
                if (m.stopped) continue
                const added = local?.messages[i]
                if (added?.announced && added.text === m.text && added.user === m.user) continue
                if (old && old.id === m.id) {
                    await eventEmit(events.MESSAGE_EDITED, i)
                    await eventEmit(events.MESSAGE_UPDATED, i)
                }
                else if (m.user) await eventEmit(events.MESSAGE_SENT, i)
                else await eventEmit(events.MESSAGE_RECEIVED, i, m.origin || bus.generationType)
                await eventEmit(m.user ? events.USER_MESSAGE_RENDERED : events.CHARACTER_MESSAGE_RENDERED, i)
            }
        }
        // WebView 连续送达快照时，先完成前一轮异步钩子，再处理下一轮。
        let tail: Promise<void> | undefined
        const update: Update = (next: Snapshot) => {
            const job = tail ? tail.then(() => apply(next)) : apply(next)
            const done = () => { if (tail === completed) tail = undefined }
            const completed = tail = job.then(done, done)
            return job
        }
        let activation: Promise<void> | undefined
        update.mountInput = mountInput
        update.activate = () => activation ??= disposed || !mvu ? Promise.resolve() : mvu.activate()
        update.scriptApi = helper.scriptApi
        update.emit = receive
        update.enableRelay = () => { workerRelay = true; }
        update.frames = () => mvu ? mvu.frames() : {}
        update.validate = messages => mvu ? mvu.validateMessages(messages) : true
        return update
    }

    return {
        get state() { return state; },
        get messageRevision() { return messageRevision; },
        messageId, splice, created, clone, index, getCurrentMessageId, getLastMessageId, currentMessage, messageIndex,
        events, iframeEvents, getIframeName, listeners, errorCatched, eventsFor, ...eventApi, eventEmit, emitToChat,
        duringGenerating, onInternal: bus.onInternal as Tavern['onInternal'],
        initializeGlobal, waitGlobalInitialized, action, boot,
        validateStat: (stat: unknown) => stat,
        messageVariables: undefined as Tavern['messageVariables']
    }
}
