/** LuminaWeave SDK 1。用于编辑器提示，运行时由 QuickJS 提供 host。 */
declare namespace Lumina {
  type Permission = "message.edited" | "message.read" | "extension.write" | "role.list"
    | "summary.generate" | "memory.read"
    | "draft.fill" | "prompt.compose" | "model.request" | "model.decide" | "reply.completed" | "image.generate"
  type Slot = "home" | "reply" | "chat"
  type Reason = "activate" | "open" | "manual"
  type Awaitable<T> = T | Promise<T>

  interface Manifest {
    id: string
    name: string
    version: string
    sdk: 1
    modules?: string[]
    entry: string
    scope?: "application" | "session" | "both"
    declarations?: { name: Permission; purpose: string }[]
    renderNodes?: {
      id: string
      stage: "afterRegex" | "afterParse"
      priority?: number
      version?: string
      cache?: "memory" | "persistent" | "none"
      update?: "once" | "incremental"
    }[]
    sessionEvents?: Reason[]
    views?: Partial<Record<Slot, string>>
    prompt?: {
      /** 会话启用且声明 prompt.compose 后，世界书按提示词正则处理后的消息匹配，无需选择界面。 */
      scanAfterRegex?: boolean
      scene?: string
      format?: string
      extension?: boolean
    }
    compact?: { mode: "keep" | "omit" } | { mode: "replace"; text: string }
    requests?: Record<string, string>
  }

  type MessageStage = "raw" | "expanded" | "display" | "prompt" | "compact"
  interface ContextMessage {
    id: number
    revision: number
    fromUser: boolean
    text: string
    summarized?: boolean
  }
  interface MemoryTable {
    id: string
    label: string
    columns: { id: string; label: string; type: string; unit: string }[]
    rows: {
      id: string
      path: string
      recordedAt: number
      source?: [number, number]
      fields: Record<string, string | number>
    }[]
  }

  interface Edit {
    messageId: number
    contentRevision: number
    extensionInvalidated: boolean
  }
  interface Session {
    chatId: number
    isAssistant: boolean
    reason: Reason
    pendingEdits(): Edit[]
    requestUpdate(messageId: number): void
  }
  interface EditedMessage extends Edit {
    chatId: number
    isAssistant: boolean
    reason: "edit" | "refresh"
    readText(): Promise<string>
    saveExtension(entry: { title: string }): Promise<void>
  }

  type RenderInput =
    | { slot: "home"; roles: { id: string; name: string }[] }
    | { slot: "reply" | "chat"; role: "current"; text: string; revision: number; extension?: string }
  type Action = { type: "openRole"; role: string } | { type: "fillDraft"; text: string }
  type View = { action?: number } & (
    | { type: "row" | "column" | "stack" | "grid"; children: View[] }
    | { type: "title" | "text"; text: string }
    | { type: "portrait"; role: string }
    | { type: "button"; text: string; action: number }
  )
  interface Layout {
    body: View
    actions?: Action[]
    /** 仅用于 home 和 chat，Android 离线显示。 */
    html?: string
  }

  type Component =
    | { type: "text"; title: string; text: string }
    | { type: "worldBook"; title: string; depth?: number;
        entries: { title: string; keys: string[]; text: string; use_regex?: boolean; matchWholeWords?: boolean }[] }
  interface RegexScript {
    scriptName: string
    findRegex: string
    replaceString: string
    placement: (1 | 2 | 5 | 6)[]
    disabled?: boolean
    promptOnly?: boolean
    markdownOnly?: boolean
    minDepth?: number
    maxDepth?: number
    trimStrings?: string[]
    substituteRegex?: 0 | 1 | 2
  }
  type Plan =
    | { base: "empty"; regex_scripts?: RegexScript[]; components: Component[] }
    | { base: "chat"; recent?: number; stage?: "prompt" | "compact"; regex_scripts?: RegexScript[]; components: (Component | { type: "base" })[] }

  interface CompletedReply {
    messageId: number
    floor: number
    /** 仅向声明 message.read 的插件提供。 */
    text?: string
    referenceIds: string[]
  }
  interface ImageResult {
    messageId: number
    taskId: string
    imageId?: string
    error?: string
  }
  type DecisionQuestion = { instructions: string } & (
    | { type: "noul" }
    | { type: "choice"; criteria: Record<string, string> }
    | { type: "score"; criteria: string[] }
  )
  interface DecisionTask {
    mode?: "auto" | "decision" | "llm"
    state: unknown
    questions: Record<string, DecisionQuestion>
  }
  type DecisionResult = { taskId: string; messageId: number } & (
    | { source: "decision" | "llm"; answers: Record<string, boolean | string | number>; probabilities: Record<string, number> }
    | { error: string }
  )
  interface RenderContext {
    chatId: number
    branchId: number
    messageId: number
    revision: number
    fromUser: boolean
    pageIndex: number | null
  }
  interface Host {
    registerRenderNode(node: {
      id: string
      render(input: string, context: RenderContext): Awaitable<string | null>
    }): void
    /** 在 onReplyCompleted 中提交，立即返回任务 ID。 */
    decide(task: DecisionTask): string
    onDecisionResult(fn: (result: DecisionResult) => Awaitable<void | { title: string }>): void
    onReplyCompleted(fn: (reply: CompletedReply) => Awaitable<void>): void
    /** 在回复完成回调内提交任务。仅可使用本次事件提供的图片引用。 */
    generateImage(request: { prompt: string; referenceIds?: string[]; sourceImageId?: string }): string
    onImageResult(fn: (result: ImageResult) => Awaitable<void>): void
    hasPermission(name: Permission): boolean
    /** 本地读取默认精简正文。模型回调仅可用 prompt 或 compact。 */
    readMessages(options?: { recent?: number; stage?: MessageStage; summaries?: boolean }): ContextMessage[]
    /** 在 onReplyCompleted 中显式请求补齐缺少的摘要，结果在后续读取时可用。 */
    requestSummaries(options: { recent: number }): void
    readMemoryTable(options: { table: string; at?: number; where?: Record<string, string | number> }): MemoryTable | null
    onActivate(fn: () => Awaitable<void>): void
    onSession(fn: (session: Session) => Awaitable<void>): void
    onMessageEdited(fn: (event: EditedMessage) => Awaitable<void | boolean>): void
    onTavernPages(fn: (text: string) => Awaitable<{start: number; end: number; html: string; helper?: string}[]>): void
    onRender(fn: (input: RenderInput) => Awaitable<Layout | null>): void
    onCompose(fn: (input: { id: string; query: string }) => Awaitable<Plan>): void
    onResult(fn: (input: { id: string; text: string }) => Awaitable<string>): void
  }
}

declare const host: Lumina.Host
