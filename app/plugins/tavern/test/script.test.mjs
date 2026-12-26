import { test } from 'node:test'
import assert from 'node:assert/strict'
import { page } from './page.mjs'

const plain = value => JSON.parse(JSON.stringify(value))

test('管道保留引号、转义与消息原文，不执行插入的命令或宏', async () => {
    const messages = [{id:1, name:'甲', text:'/send | {{incvar::n}}', data:{}}]
    const {api, actions} = page(3, {messages})
    assert.equal(await api.triggerSlash('/pass "a | b" | /pass {{pipe}}\\|c'), 'a | b|c')
    assert.equal(await api.triggerSlash('/messages names=on 0 | /pass {{pipe}}'), '甲: /send | {{incvar::n}}')
    assert.equal(await api.triggerSlash('/pass \\{{char}}'), '{{char}}')
    assert.equal(actions.length, 0)
    await assert.rejects(api.triggerSlash('/send 甲 | /if left=true {: /send 乙'), /未闭合/)
    assert.equal(actions.length, 0)
})

test('嵌套闭包延迟展开，局部变量与循环索引只在本次脚本可用', async () => {
    const {api, actions} = page()
    const result = await api.triggerSlash(`
        /let acc 0 | /let double {: /mul acc 2 :} |
        /times 4 {:
            /if left={{timesIndex}} rule=gte right=3 {: /break :} |
            /add acc {{timesIndex}} | /var key=acc
        :} |
        /run double |
        /if left={{pipe}} right=6 else={: /pass {{incvar::wrong}} :} {: /pass "值={{pipe}}" :}
    `)
    assert.equal(result, '值=6')
    assert.equal(await api.triggerSlash('/var acc'), '')
    assert.equal(actions.length, 0)
})

test('循环重新读取变量，消息和触发请求合并提交', async () => {
    const {api, actions} = page()
    await api.triggerSlash('/setvar key=n 0 | /while left=n rule=lt right=3 {: /incvar n :} | /send 票号{{pipe}} | /trigger')
    assert.deepEqual(plain(actions), [{chat:{n:3}, send:'票号3', trigger:true}])
    assert.equal(await api.triggerSlash('/times 2 "/pass {{timesIndex}}"'), '1')
    assert.equal(await api.triggerSlash('/test left=Sea rule=in right=EA'), 'true')
    await assert.rejects(api.triggerSlash('/while left=true {: /pass :}'), /步数/)
})

test('Context 区分中止、错误和有效的空管道', async () => {
    const {api, window, actions} = page()
    const run = window.SillyTavern.getContext().executeSlashCommandsWithOptions
    const aborted = await run('/times 3 {: /abort quiet=true 取消 :} | /send 继续')
    assert.ok(aborted.isAborted && aborted.isQuietlyAborted)
    assert.equal(aborted.abortReason, '取消')
    assert.equal(await api.triggerSlash('/abort'), undefined)
    const failed = await run('/missing', {handleExecutionErrors:true})
    assert.ok(failed.isError && failed.errorMessage.includes('/missing'))
    await assert.rejects(api.triggerSlash('/missing'), /missing/)
    assert.equal((await run('/pass ""')).pipe, '')
    assert.equal(actions.length, 0)
})

test('脚本独立生成可暂停管道、分别停止和恢复', async () => {
    const {update, actions} = page()
    const a = update.scriptApi('a','甲'), b = update.scriptApi('b','乙')
    const first = a.triggerSlash('/gen 推荐航线')
    const second = b.SillyTavern.executeSlashCommandsWithOptions('/pass 白礁 | /genraw | /upper')
    await Promise.resolve()
    const [one,two] = actions[0].requests
    assert.equal(one.method, 'generate')
    assert.equal(two.params.user_input, '白礁')
    assert.deepEqual(plain(two.params.ordered_prompts), ['user_input'])
    a.stopAllGeneration()
    await assert.rejects(first, /停止/)
    update.reply({id:two.id,result:{content:'ok'}})
    assert.equal((await second).pipe, 'OK')
})

test('自定义宏、嵌套赋值和消息上下文可组合且能注销', () => {
    const {api, window} = page(3, {user:'甲', character:'乙', profile:{scenario:'港口'}})
    const ctx = window.SillyTavern.getContext()
    ctx.registerMacro('destination', () => '白礁')
    const handle = api.registerMacroLike(/<floor:(\d+)>/g, (context, _, n) => context.message_id + Number(n))
    assert.equal(ctx.substituteParams('{{setvar::to::{{destination}}}}{{user}}从{{scenario}}去{{getvar::to}}-<floor:3>'), '甲从港口去白礁-3')
    ctx.unregisterMacro('destination')
    handle.unregister()
    assert.equal(api.substitudeMacros('{{destination}}-<floor:3>'), '{{destination}}-<floor:3>')
})

test('事件按顺序等待，派发时移除、重排和递归一次监听均生效', async () => {
    const {api, update} = page()
    const a = update.scriptApi('a','甲'), b = update.scriptApi('b','乙')
    const log = []
    const last = () => log.push('末')
    a.eventOn('x',last)
    const canceled = a.eventOn('x', () => log.push('移除'))
    b.eventOn('x', async () => { await Promise.resolve(); log.push('中') })
    a.eventMakeFirst('x', () => { canceled.stop(); log.push('首') })
    a.eventMakeLast('x',last)
    await api.eventEmitAndWait('x')
    a.eventClearAll()
    b.eventOnce('x', async () => { log.push('单次'); await api.eventEmit('x') })
    await api.eventEmit('x')
    await update.emit('pagehide')
    await api.eventEmit('x')
    assert.deepEqual(log, ['首','中','末','中','单次','中'])
})

test('页面等待本地事件，宿主回送只触发其他页面', async () => {
    const a = page(3,{relay:true}), b = page(3,{relay:true})
    const log = []
    a.api.eventOn('航线', async value => { await Promise.resolve(); log.push('甲'+value) })
    b.api.eventOn('航线', value => log.push('乙'+value))
    await a.api.eventEmit('航线','东')
    assert.deepEqual(log, ['甲东'])
    await a.update.emit(...a.actions[0].signal)
    await b.update.emit(...a.actions[0].signal)
    assert.deepEqual(log, ['甲东','乙东'])
    assert.equal(b.actions.length, 0)
})

test('切换聊天不将旧楼层误报为编辑，清理脚本监听仍保留提示注入', async () => {
    const {api, update} = page(3,{chatId:'甲'})
    const log = []
    api.eventClearAll()
    for (const event of ['PRESET_CHANGED','CHAT_CHANGED','MESSAGE_EDITED']) {
        api.eventOn(api.tavern_events[event], data => log.push([event, data]))
    }
    await update({chatId:'乙',preset:'港口',messages:[{id:1, text:'片段', data:{}}],variables:{}})
    assert.deepEqual(plain(log), [['PRESET_CHANGED',{apiId:'openai',name:'港口'}],['CHAT_CHANGED','乙']])
    api.injectPrompts([{id:'route',role:'system',position:'in_chat',depth:0,content:'启程'}])
    const request = {messages:[]}
    await update.emit(api.tavern_events.CHAT_COMPLETION_SETTINGS_READY, request)
    assert.equal(request.messages[0].content,'启程')
})

test('闭包局部声明遮蔽外层变量，变量写入可更新外层值', async () => {
    const {api} = page()
    assert.equal(await api.triggerSlash('/let x 甲 | /let y 1 | /run {: /let x 乙 | /var y 2 | /pass {{var::x}} :} | /pass {{pipe}}-{{var::x}}-{{var::y}}'), '乙-甲-2')
})

test('类型宏按展开顺序读取，文本中的宏保留原样', () => {
    const {window, api} = page(3, {variables:{line:'{{incvar::n}}'}})
    window._ = {get:(data,key) => data[key], unescape:key => key}
    assert.equal(api.substitudeMacros('{{setvar::n::8}}{{get_chat_variable::n}} / {{get_chat_variable::line}}'), '8 / {{incvar::n}}')
    assert.equal(api.getVariables().n, '8')
    window.SillyTavern.registerMacro('nonce', id => id)
    assert.equal(api.substitudeMacros('{{nonce}}').length, 36)
})

test('消息渲染事件携带页面名，准备完成的快照开启转发', async () => {
    const state = {chatId:'甲', variables:{}, messages:[{id:1, data:{}, text:'码头'}]}
    const {api, ready, update, actions} = page(3, state)
    const log = []
    for (const event of [api.iframe_events.MESSAGE_IFRAME_RENDER_STARTED, api.tavern_events.CHARACTER_MESSAGE_RENDERED,
        api.iframe_events.MESSAGE_IFRAME_RENDER_ENDED]) {
        api.eventOn(event, value => log.push(value))
    }
    await ready()
    assert.deepEqual(log, ['TH-message--0--0',0,'TH-message--0--0'])
    await update({...state, relay:true})
    await api.eventEmit('ready')
    assert.equal(actions.at(-1).signal[2], 'ready')
})
