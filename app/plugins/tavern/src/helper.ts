import type { Button } from './contract'
import type { createTavernRuntime } from './runtime'
import type { createVariables } from './variables'
import type { createMacros } from './macros'
import type { createMessages } from './messages'
import type { createWorldbooks } from './worldbooks'

type ButtonsUpdater = (buttons: Button[]) => Button[] | Promise<Button[]>
type ButtonListener = () => unknown

// 网页与角色脚本的全局接口和按钮。
export function createTavernHelper(rt: ReturnType<typeof createTavernRuntime>, variables: ReturnType<typeof createVariables>,
    macros: ReturnType<typeof createMacros>, messages: ReturnType<typeof createMessages>, books: ReturnType<typeof createWorldbooks>) {
    const {
        clone, getCurrentMessageId, getLastMessageId,
        events, iframeEvents, getIframeName, errorCatched, eventOn, eventOnce, eventMakeFirst, eventMakeLast,
        eventRemoveListener, eventClearListener, eventClearEvent, eventClearAll, emitToChat,
        initializeGlobal, waitGlobalInitialized, action
    } = rt

    const {getVariables, replaceVariables, variable} = variables
    const {variants, createRows, readRows} = messages
    const {expandMacros, registerMacroLike, unregisterMacroLike} = macros
    const substitudeMacros = (text: string) => expandMacros(text)
    const getCurrentChatId = () => rt.state.chatId
    const buttons: Record<string, Button[]> = clone(rt.state.buttons || {})
    const scriptId = () => window.getScriptId ? window.getScriptId() : ''
    const buttonEvent = (id: string, name: string) => 'script_button_' + id + ':' + name
    const getButtonEvent = (name: string) => buttonEvent(scriptId(), name)
    const getScriptButtons = (id = scriptId()) => clone(buttons[id] || [])
    function replaceScriptButtons(list: Button[], id = scriptId()) {
        buttons[id] = list.map(({name, visible}) => ({name, visible: visible !== false}))
        if (rt.state.hiddenButtons?.includes(id)) return
        if (typeof document !== 'undefined') {
            let bar = document.getElementById('script-buttons-' + id)
            if (!bar) {
                bar = document.createElement('div')
                bar.id = 'script-buttons-' + id
                document.body.appendChild(bar)
            }
            bar.textContent = ''
            for (const {name, visible} of buttons[id]) if (visible) {
                const button = document.createElement('button')
                button.textContent = name
                button.onclick = () => rt.eventEmit(buttonEvent(id, name))
                bar.appendChild(button)
            }
        }
        if (rt.messageId == null || typeof document === 'undefined') {
            const batch = action()
            if (!batch.buttons) batch.buttons = {}
            batch.buttons[id] = buttons[id]
        }
    }
    function updateScriptButtonsWith(fn: ButtonsUpdater, id = scriptId()) {
        const chat = rt.state.chatId
        const value = fn(getScriptButtons(id))
        const save = (next: Button[]) => {
            if (chat !== rt.state.chatId) throw Error('会话已切换')
            replaceScriptButtons(next, id)
            return next
        }
        return Array.isArray(value) ? save(value) : value.then(save)
    }
    function appendInexistentScriptButtons(list: Button[], id = scriptId()) {
        const all = getScriptButtons(id)
        for (const item of list) if (!all.some(b => b.name === item.name)) all.push(item)
        replaceScriptButtons(all, id)
    }
    const fill = (text: string) => { action().draft = String(text); }

    const eventOnButton = (name: string, fn: ButtonListener) => eventOn(getButtonEvent(name), fn)

    const api = {
        ...variables.api(), ...messages.api, ...books.api,
        getScriptButtons, replaceScriptButtons, updateScriptButtonsWith, appendInexistentScriptButtons,
        getCurrentChatId, getButtonEvent, getIframeName,
        getCurrentMessageId, getMessageId: getCurrentMessageId, getLastMessageId,
        substitudeMacros, substituteMacros: substitudeMacros, registerMacroLike, unregisterMacroLike,
        errorCatched, initializeGlobal, waitGlobalInitialized,
        tavern_events: events, iframe_events: iframeEvents,
        eventOn, eventOnButton, eventOnce, eventRemoveListener, eventEmit: emitToChat, eventEmitAndWait: emitToChat,
        eventMakeFirst, eventMakeLast, eventClearEvent, eventClearListener, eventClearAll
    }

    Object.assign(window, api, {TavernHelper: api})

    function extend(extra: object) {
        Object.assign(api, extra)
        Object.assign(window, extra)
    }

    function scriptApi(id: string, name: string) {
        const scoped = rt.eventsFor(() => id, name)
        return {
            ...api, ...scoped, ...variables.api(id),
            getButtonEvent: (name: string) => buttonEvent(id, name),
            eventOnButton: (name: string, fn: ButtonListener) => scoped.eventOn(buttonEvent(id, name), fn),
            getScriptButtons: () => getScriptButtons(id),
            replaceScriptButtons: (list: Button[]) => replaceScriptButtons(list, id),
            updateScriptButtonsWith: (fn: ButtonsUpdater) => updateScriptButtonsWith(fn, id),
            appendInexistentScriptButtons: (list: Button[]) => appendInexistentScriptButtons(list, id),
            getScriptId: () => id,
            getScriptName: () => name,
            getIframeName: () => 'TH-script--' + name + '--' + id
        }
    }

    return {api, extend, worldInfo: books.worldInfo, saveWorldInfo: books.saveWorldInfo, variable, variants, buttons, fill, macros, createRows, readRows, getVariables, replaceVariables, substitudeMacros, expandMacros, scriptApi}
}
