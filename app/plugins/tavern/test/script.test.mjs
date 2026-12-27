import { test } from 'node:test'
import assert from 'node:assert/strict'
import { page } from './page.mjs'

const plain = value => JSON.parse(JSON.stringify(value))

test('面板节点按清单注册，正文变化时回到整条消息解析', () => {
    const {nodes, renderNodes} = page()
    assert.deepEqual([...nodes.keys()], renderNodes.map(node => node.id))
    const render = nodes.get('script-panel')
    const original = [{start: 0, end: 12}]
    const after = '<div>y</div>'
    assert.deepEqual(plain(render('<div>x</div>', {original, after})), [after])
    assert.equal(render('<div>x</div>', {original, after: after + '。'}), after + '。')
})

test('两个独立网页之间的静态面板保留页码，正文变化时保留原网页', () => {
    const render = page().nodes.get('script-panel')
    const left = '```html\n<html><script>void 0</script></html>\n```'
    const right = '<div>尾页</div><script>void 1</script>'
    const prefix = '<!--lw-page:0-->\n正文\n'
    const suffix = '\n<!--lw-page:2-->'
    const panel = '<div>出发</div>'
    const changed = '<div><button>靠岸</button></div>'
    const before = prefix + panel + suffix
    const original = [{start:prefix.length, end:prefix.length + panel.length}]
    const isolated = new Map([[0, left], [2, right]])
    const after = prefix + changed + suffix
    assert.deepEqual(plain(render(before, {original, after, isolated})), [null, changed, null])
    assert.equal(render(before, {original, after:after.replace('正文', '新正文'), isolated}),
        left + '\n新正文\n' + changed + '\n' + right)
    const end = panel + '<!--lw-page:1-->'
    const last = {original:[{start:0, end:panel.length}], isolated:new Map([[1, left]])}
    assert.equal(render(end, {...last, after:end + '续文'}), panel + left + '\n续文')
    assert.equal(render(end, {...last, after:end + '\n续文'}), panel + left + '\n续文')
})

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

test('角色脚本保留目录、停用项与隐藏按钮，按脚本更新说明', async () => {
    const target = {type:'character'}
    const group = {type:'folder', name:'航行', enabled:false, scripts:[
        {type:'script', id:'guide', enabled:true, content:'void 0', info:'原始',
            button:{enabled:false, buttons:[{name:'航行', visible:true}]}}
    ]}
    const {api, update, actions} = page(4, {profile:{scriptTrees:[group]}, hiddenButtons:['guide']}, null)
    const guide = update.scriptApi('guide','向导')
    const first = api.getScriptTrees(target)
    first[0].scripts[0].info = '副本'
    assert.equal(guide.getScriptInfo(), '原始')
    guide.replaceScriptInfo('已修改')
    assert.equal(guide.getScriptInfo(), '已修改')
    const trees = await api.updateScriptTreesWith(async items => {
        items[0].name = '新目录'
        return items
    }, target)
    assert.equal(trees[0].name, '新目录')
    assert.equal(trees[0].enabled, false)
    assert.equal(trees[0].scripts[0].button.buttons[0].name, '航行')
    assert.deepEqual(plain(actions.at(-1).scriptTrees), plain(trees))
    assert.deepEqual(plain(guide.getAllEnabledScriptButtons()), {})
    assert.throws(() => page(4,{profile:{scriptTrees:[]}}).api.replaceScriptTrees([],target), /角色脚本/)
})

test('提示词按酒馆顺序经过三次发送前事件并保留各次修改', async () => {
    const {api,update} = page(4, {}, null)
    const events = api.tavern_events
    api.eventOn(events.CHAT_COMPLETION_PROMPT_READY, arg => { arg.chat = [{role:'user', content:'甲'}] })
    api.eventOn(events.GENERATE_AFTER_DATA, (arg,dry) => { if (!dry) arg.prompt[0].content += '乙' })
    api.eventOn(events.CHAT_COMPLETION_SETTINGS_READY, arg => { arg.messages[0].content += '丙' })
    const request = {messages:[]}
    await update.emit(events.CHAT_COMPLETION_SETTINGS_READY, request)
    assert.equal(request.messages[0].content, '甲乙丙')
})

test('角色脚本创建会话世界书并通过 Context 改写条目，消息页无权更改关联', async () => {
    const {api, actions, window} = page(3, {books:[]}, null)
    const name = await api.getOrCreateChatWorldbook('current', '航海日志')
    assert.equal(name, '航海日志')
    assert.equal(await api.getOrCreateChatLorebook('另一册'), name)
    assert.deepEqual(plain(actions[0].chatBook), {name, create:true})
    await api.createWorldbookEntries(name, [{uid:7, content:'启航'}])
    const ctx = window.SillyTavern.getContext()
    const book = await ctx.loadWorldInfo(name)
    book.entries[7].content = '靠岸'
    await ctx.saveWorldInfo(name, book)
    assert.equal((await api.getWorldbook(name))[0].content, '靠岸')
    await api.setChatLorebook(null)
    assert.equal(api.getChatWorldbookName('current'), null)
    await assert.rejects(page().api.getOrCreateChatWorldbook('current'), /角色脚本/)
})

test('显示副本使用当前角色正则，保留消息原文并转义标签', async () => {
    const {api, actions, window} = page(3, {character:'领航员', messages:[{text:'起点', data:{}}],
        profile:{regexes:{character:[]}}}, null)
    await api.replaceTavernRegexes([{id:'a',script_name:'航线',find_regex:'起点',replace_string:'{{char}}',
        source:{ai_output:true}, destination:{display:true},enabled:true}],{type:'character'})
    assert.equal(api.formatAsDisplayedMessage('起点\n<港>'), '领航员<br>&lt;港&gt;')
    assert.equal(window.SillyTavern.getContext().chat[0].mes, '起点')
    assert.equal(actions[0].characterRegexes[0].scriptName, '航线')
    await api.updateTavernRegexesWith(() => [], {type:'character'})
    assert.equal(api.formatAsDisplayedMessage('起点'), '起点')
    assert.equal(api.isInstalledExtension(api.getTavernHelperExtensionId()), true)
    assert.equal(api.getExtensionType('unknown'), null)
})

test('背景与环境音独立维护列表和播放设置', () => {
    const {api} = page()
    api.replaceAudioList('bgm', [{url:'audio/wind.ogg'}])
    api.appendAudioList('bgm', [{title:'雨', url:'audio/rain.ogg'}])
    api.setAudioSettings('bgm', {volume:20, muted:true})
    assert.deepEqual(plain(api.getAudioList('bgm')).map(row => row.title), ['wind','雨'])
    assert.equal(api.getAudioSettings('bgm').volume, 20)
    assert.equal(api.getAudioSettings('ambient').muted, false)
    assert.equal(api.getCurrentAudio('bgm').playing, false)
})

test('角色脚本读取正则生成的折叠区和按钮时保留 HTML 结构', async () => {
    const {api} = page(4, {messages:[{text:'面板',data:{}}], profile:{regexes:{character:[]}}}, null)
    const panel = '<div><details><summary>状态</summary><button>行动</button></details></div>'
    await api.replaceTavernRegexes([{id:'panel',script_name:'状态',find_regex:'面板',replace_string:panel,
        source:{ai_output:true},destination:{display:true},enabled:true}], {type:'character'})
    assert.equal(api.formatAsDisplayedMessage('出发 & 返航\n面板'), '出发 &amp; 返航<br>' + panel)
})

test('预设脚本的目录、说明和配置独立于角色卡', async () => {
    const row = {type:'script', enabled:true, content:'void 0'}
    const profile = {scriptTrees:[{...row,id:'card',info:'角色'}],
        presetScriptTrees:[{type:'folder',scripts:[{...row,id:'preset',info:'预设'}]}]}
    const {api,update,actions} = page(4, {profile}, null)
    const script = update.scriptApi('preset','航线')
    assert.equal(script.getScriptInfo(), '预设')
    script.replaceScriptInfo('航程')
    await Promise.resolve()
    assert.equal(api.getPreset().extensions.tavern_helper.scripts[0].scripts[0].info, '航程')
    assert.equal(api.getScriptTrees({type:'character'})[0].info, '角色')
    assert.equal(actions.at(-1).presetScriptTrees[0].scripts[0].info, '航程')
    assert.equal(actions.at(-1).scriptTrees, undefined)
    assert.throws(() => page(4,{profile}).api.replaceScriptTrees([],{type:'preset'}), /预设脚本/)
})

test('预设新增同 ID 脚本时保留角色脚本的按钮和变量', async () => {
    const row = {type:'script', enabled:true, content:'void 0', id:'map'}
    const profile = {scriptTrees:[row], presetScriptTrees:[{...row,id:'route'}]}
    const {api,actions} = page(4, {profile, buttons:{map:[{name:'角色'}]}, scopes:{'script:map':{n:1}}}, null)
    const next = {...row, data:{n:2}, button:{enabled:true,buttons:[{name:'预设'}]}}
    api.replaceScriptTrees([next], {type:'preset'})
    await Promise.resolve()
    const card = api.getScriptTrees({type:'character'})[0]
    assert.equal(card.data.n, 1)
    assert.equal(card.button.buttons[0].name, '角色')
    assert.deepEqual(plain(api.getScriptTrees({type:'preset'})), [next])
    assert.deepEqual(plain(actions.at(-1)), {presetScriptTrees:[next]})
})
