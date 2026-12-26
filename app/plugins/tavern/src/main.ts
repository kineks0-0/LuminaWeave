import { createTavernHelper } from './helper'
import { extractTavernPages } from './pages'
import { createMvuReplay } from './replay'
import { createTavernRuntime, type Mvu, type Post } from './runtime'
import { createMessages } from './messages'
import { createVariables } from './variables'
import { createWorldbooks } from './worldbooks'
import { createEvents } from './events'
import { createMacros } from './macros'
import { createSlash } from './slash'
import { createLorebook } from './lorebook'
import { createGeneration } from './generation'
import { createBridge } from './bridge'
import { createContext } from './context'
import { createProfiles } from './profiles'
import { createPrompts } from './prompts'
import type { Snapshot, Tavern, Helper } from './contract'

// MVU 独立加载，页面和后台共用同一份实现。
declare function createTavernMvu(runtime: Tavern, helper: Helper, replay: typeof createMvuReplay): Mvu | null
declare const host: {
    onTavernPages(fn: (text: string) => unknown[]): void
    onTavernRuntime?(fn: typeof installTavern): void
}

function installTavern(state: Snapshot, messageId: number | null, post: Post) {
    const rt = createTavernRuntime(state, messageId, post, createEvents)
    const variables = createVariables(rt)
    const macros = createMacros(rt, variables.variable, type =>
        type === 'message' && rt.messageVariables ? rt.messageVariables({type}) : variables.getVariables({type}))
    const messages = createMessages(rt, variables, macros.expandMacros)
    const helper = createTavernHelper(rt, variables, macros, messages, createWorldbooks(rt))
    const prompts = createPrompts(rt)
    const generation = createGeneration(rt, createBridge(rt), prompts, messageId != null)
    const profiles = createProfiles(rt, helper)
    const slash = createSlash(rt, helper, generation)
    helper.extend({...slash().api, ...generation.api(), ...profiles.api, ...createLorebook(helper)})
    const bind = createContext(rt, helper, generation, profiles, prompts, slash)
    const update = rt.boot(helper, createTavernMvu(rt, helper, createMvuReplay), generation)
    update.scriptApi = (id, name) => {
        const scoped = helper.scriptApi(id, name)
        return {...scoped, ...slash(id).api, ...generation.api(id), SillyTavern: bind(scoped, id), getScriptInfo: () => profiles.scriptInfo(id)}
    }
    update.reply = generation.reply
    return update
}

// WebView 与 QuickJS 共用相同的工厂函数，网页无需模块加载器。
const bundle = [
    '(state, messageId, post) => {',
    createMessages, createVariables, createWorldbooks, createEvents, createMacros, createSlash,
    createMvuReplay, createTavernRuntime, createTavernHelper, createTavernMvu, createBridge, createGeneration,
    createLorebook, createProfiles, createPrompts, createContext, installTavern,
    'return installTavern(state, messageId, post);',
    '}'
].join('\n')

host.onTavernPages(text => extractTavernPages(text, bundle))
host.onTavernRuntime?.(installTavern)
