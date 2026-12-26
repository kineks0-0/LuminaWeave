import { readFileSync, readdirSync } from 'node:fs'
import { join } from 'node:path'
import { page } from './page.mjs'

const root = process.argv[2]
if (!root) throw Error('请指定 JS-Slash-Runner 的 @types 目录')
const {api, window} = page()
function compare(label, names, target) {
    const missing = [...names].filter(name => !(name in target))
    console.log(label, names.size - missing.length, '/', names.size)
    console.log('缺少', missing.join(', '))
}

const helpers = new Set()
for (const file of readdirSync(join(root, 'function')).filter(file => file.endsWith('.d.ts'))) {
    const text = readFileSync(join(root, 'function', file), 'utf8')
    for (const match of text.matchAll(/^declare (?:function|class|const) (\w+)/gm)) helpers.add(match[1])
}
const context = readFileSync(join(root, 'iframe/exported.sillytavern.d.ts'), 'utf8')
const fields = new Set([...context.matchAll(/^  readonly (\w+):/gm)].map(match => match[1]))
compare('TavernHelper', helpers, api)
compare('SillyTavern Context', fields, window.SillyTavern.getContext())
