import { readFileSync } from 'node:fs'
import { runInNewContext } from 'node:vm'

export function page(hostApi = 3, state = {}) {
    const read = name => readFileSync(new URL('../../../shared/composeResources/files/plugins/luminaweave.tavern/' + name, import.meta.url), 'utf8')
    const {modules, entry} = JSON.parse(read('manifest.json'))
    let helper
    runInNewContext([...modules, entry].map(read).join('\n'), {
        host: {onTavernPages: fn => { helper = fn('<div>航线</div>')[0].helper }}
    })
    const handlers = {}
    const window = {addEventListener(name, fn) { handlers[name] = fn }}
    const actions = []
    const update = runInNewContext('(' + helper + ')', {window})(
        {hostApi, messages: [{id: 1, data: {}}], variables: {}, ...state}, 1, action => actions.push(action))
    return {window, ready: handlers.DOMContentLoaded, api: window.TavernHelper, update, actions}
}
