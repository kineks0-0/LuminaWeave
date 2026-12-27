import { readFileSync } from 'node:fs'
import { runInNewContext } from 'node:vm'

export function page(hostApi = 3, state = {}, messageId = 1) {
    const read = name => readFileSync(new URL('../../../shared/composeResources/files/plugins/luminaweave.tavern/' + name, import.meta.url), 'utf8')
    const {modules, entry, renderNodes} = JSON.parse(read('manifest.json'))
    let helper
    const nodes = new Map()
    runInNewContext([...modules, entry].map(read).join('\n'), {
        host: {
            registerRenderNode({id, render}) { nodes.set(id, render) },
            onTavernPages(fn) { helper = fn('<div>航线</div>', nodes)[0].helper }
        }
    })
    // Android 将适配包放在内嵌 script 中。
    helper = helper.replaceAll('</', '<\\/')
    const handlers = {}
    const window = {addEventListener(name, fn) { handlers[name] = fn }}
    const actions = []
    const update = runInNewContext('(' + helper + ')', {window})(
        {hostApi, messages: [{id: 1, data: {}}], variables: {}, ...state}, messageId, action => actions.push(action))
    return {window, nodes, renderNodes, ready: handlers.DOMContentLoaded, api: window.TavernHelper, update, actions}
}
