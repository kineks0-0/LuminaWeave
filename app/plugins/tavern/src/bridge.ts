import type { Config, Method, Result } from './generation'

type Request = { id: number, method: Method, params: Config } | { id: number, method: 'stop' }
export type Reply = { id: number } & (
    { started: true } | { delta: string, reasoning?: boolean } | { error: string } | { result: Result }
)
export interface Runtime {
    readonly state: {hostApi?: number}
    action(): { requests?: Request[] }
    iframeEvents: Record<string, string>
    eventEmit(event: string, ...args: unknown[]): Promise<void>
}
declare const canRequestModel: (() => boolean) | undefined
export type Bridge = ReturnType<typeof createBridge>

export function createBridge(rt: Runtime) {
    let serial = 0
    return {
        next() {
            if ((rt.state.hostApi ?? 1) < 2) throw Error('请升级应用以使用独立生成')
            if (typeof canRequestModel === 'function' && !canRequestModel()) throw Error('请点击脚本按钮请求生成')
            return ++serial
        },
        send(request: Request) {
            const batch = rt.action()
            batch.requests ??= []
            batch.requests.push(request)
        }
    }
}
