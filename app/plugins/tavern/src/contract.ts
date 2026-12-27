import type { Edit } from './messages'
import type { createTavernHelper } from './helper'
import type { Entry } from './worldbooks'
import type { Runtime } from './bridge'

export type Fields = Record<string, unknown>
declare global {
    interface Window {
        _: _.LoDashStatic
        getScriptId?: () => string
        getScriptName?: () => string
        jsyaml: {load(text: string, options?: Fields): unknown, dump(value: unknown, options: Fields): string}
    }
}

export type Role = 'user' | 'assistant' | 'system'
export type Button = {name: string, visible?: boolean}
export type Rule = {
    id: string, scriptName: string, disabled: boolean, findRegex: string, replaceString: string,
    placement: number[], markdownOnly: boolean, promptOnly: boolean, trimStrings: string[],
    minDepth?: number, maxDepth?: number, runOnEdit: boolean, substituteRegex: number
}
export type ScriptNode = {
    type: 'folder' | 'script', id: string, name: string, enabled: boolean,
    scripts?: ScriptNode[], content?: string, info?: string, data?: Fields,
    button?: {enabled: boolean, buttons: Button[]}
}
type Profile = {
    scriptTrees?: ScriptNode[], presetScriptTrees?: ScriptNode[]
    description?: string, personality?: string, scenario?: string, mes_example?: string,
    first_mes?: string, alternate_greetings?: string[], creator?: string, creator_notes?: string,
    character_version?: string, tags?: string[], system_prompt?: string, post_history_instructions?: string,
    personaDescription?: string, defaultPersona?: boolean,
    regexes?: Record<string, Rule[]>, scripts?: {id: string, name: string, info: string, content: string}[]
}
export type Swipes = {swipe_id: number, swipes: string[], swipes_data: Fields[], swipes_info: Fields[]}
export type Message = Partial<Swipes> & {
    id?: number, key?: string, display?: string, extra?: Fields, announced?: boolean, name: string, text: string, role?: Role,
    user?: boolean, is_hidden?: boolean, sentAt?: string, data: Fields, stopped?: boolean, origin?: string,
    update?: string, strict?: boolean, trialBase?: Fields
}
export type Snapshot = {
    hiddenButtons?: string[], buttons?: Record<string, Button[]>, initial?: Fields, analyzing?: boolean, initvarBooks?: string[], relay?: boolean, prepared?: boolean, changes?: [string, ...unknown[]][], initvars?: string[], initvarIds?: number[],
    hostApi?: number, character: string, avatar?: string, user: string, personaId?: string,
    presetData?: {prompts: Fields[], prompts_unused: Fields[]},
    model?: string, capacity?: number, maxOutput?: number, preset?: string, profile?: Profile,
    swipe?: number, swipes?: string[], scopes?: Record<string, Fields>,
    chatId: string, messages: Message[], variables: Fields, metadata?: Fields,
    books?: {name: string, sources: string[], entries?: Entry[]}[]
}
export interface Tavern extends Runtime {
    readonly state: Snapshot
    listeners: ReadonlyMap<string, ReadonlySet<unknown>>
    initializeGlobal(name: string, value: unknown): void
    currentMessage(): {type: string, message_id: number}
    readonly messageRevision: number
    clone<T>(value: T): T
    action(): ReturnType<Runtime['action']> & {
        renderNode?: string, displayStyle?: string, displayClick?: number, displayFields?: Record<string,string>, chatBook?: {name:string|null, create:boolean}, display?: Record<string, string|(string|null)[]|null>, characterRegexes?: Rule[], scriptTrees?: ScriptNode[], presetScriptTrees?: ScriptNode[], draft?: string, buttons?: Record<string, Button[]>, metadata?: Fields, messages?: Record<number, Fields>, send?: Edit[] | string, trigger?: boolean,
        opening?: number, chat?: Fields, scopes?: Record<string, Fields>, books?: Record<string, Entry[]>
    }
    messageId: number | null
    index(n: number | string): number
    getLastMessageId(): number
    messageIndex(option: Fields, writing?: boolean): number
    messageVariables?: (option: Fields) => Fields
    validateStat(stat: unknown, floor: number): unknown
    created(at: number, rows: {role: Role}[]): Promise<void>
    getCurrentMessageId(): number
    splice(at: number, remove: number, rows: Message[]): void
    duringGenerating(): boolean
    events: Record<string, string>
    onInternal(name: '__lwDisplayClick', fn: (key: string, controlId: number, values?: Record<string,string>) => void): void
    onInternal(name: string, fn: (request: {messages: {role: Role, content: string}[]}) => Promise<void>): void
}
export type Helper = ReturnType<typeof createTavernHelper>
