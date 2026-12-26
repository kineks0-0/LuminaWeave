import { test } from 'node:test'
import assert from 'node:assert/strict'
import { page } from './page.mjs'

const snapshot = (chatId, texts) => ({
    chatId, hostApi:3, variables:{}, messages:texts.map((text,i) => ({id:i+1, text, data:{}}))
})

test('页面只启动和卸载一次，卸载后忽略排队的写入、生成和快照', async () => {
    const {api, ready, actions, update} = page(3, snapshot('a',['港口']))
    const events = []
    api.eventOn(api.tavern_events.APP_READY, () => events.push('启动'))
    api.eventOn('pagehide', async () => { await Promise.resolve(); events.push('卸载') })
    await Promise.all([ready(),ready()])
    const pending = api.generate({user_input:'出发'})
    await Promise.resolve()
    const request = actions[0].requests[0]
    api.replaceVariables({unsaved:1})
    const rejected = assert.rejects(pending,/卸载/)
    await Promise.all([update.emit('pagehide'),update.emit('pagehide'), rejected])
    update.reply({id:request.id, result:{content:'迟到'}})
    await update(snapshot('b',['返航']))
    await assert.rejects(api.generate({}),/卸载/)
    assert.equal(api.getCurrentChatId(),'a')
    assert.deepEqual(events,['启动','卸载'])
    assert.equal(actions.length,1)
})

test('异步解析器按快照顺序独占更新，追加时保留历史，拒绝时不回退到内置解析', async () => {
    const {window, api, update} = page(3, snapshot('a',[]))
    const calls = []
    let resume
    const hold = new Promise(resolve => { resume = resolve })
    window.MvuSyntax = {initial: () => ({stat:{n:0}, applied:[]}), blocks:text => [text]}
    window.Mvu = {async parseMessage(text, data) {
        calls.push(text)
        if (text === '1') await hold
        if (text === '失败') throw Error('拒绝')
        data.stat_data.n += Number(text)
        return data
    }}
    const a = update(snapshot('a',['1']))
    const b = update(snapshot('a',['1','2','失败']))
    assert.deepEqual(calls,['1'])
    resume()
    await Promise.all([a,b])
    assert.deepEqual(calls,['1','2','失败'])
    assert.equal(update.frames()[1].n,3)
    assert.equal(update.frames().applied[2],undefined)
    assert.equal(api.getChatMessages(-1)[0].data.stat_data.n,3)
    await update(snapshot('a',['4']))
    assert.equal(update.frames()[0].n,4)
    await update(snapshot('b',['4']))
    assert.deepEqual(calls,['1','2','失败','4','4'])
})

test('已经由宿主重放的网页快照跳过自定义解析，切换分支拒绝旧请求', async () => {
    const {api, window, update, actions} = page(3, snapshot('a',[]))
    const pending = api.generateRaw({user_input:'询问'})
    await Promise.resolve()
    let calls = 0
    window.MvuSyntax = {initial: () => ({stat:{},applied:[]}), blocks:() => ['更新']}
    window.Mvu = {parseMessage() { calls++ }}
    const next = snapshot('b',['新分支'])
    next.preset = '航线'
    let newRequest
    api.eventOn(api.tavern_events.PRESET_CHANGED, () => {
        newRequest = api.generate({user_input:'新航线'})
    })
    next.prepared = true
    next.messages[0].data = {stat_data:{n:5}}
    const rejected = assert.rejects(pending,/切换/)
    api.replaceVariables({old:true})
    await update(next)
    await rejected
    update.reply({id:actions[0].requests[0].id,result:{content:'旧回复'}})
    assert.equal(actions.length,2)
    assert.equal(actions[1].chat,undefined)
    update.reply({id:actions[1].requests[0].id,result:{content:'新回复'}})
    assert.equal(await newRequest,'新回复')
    assert.equal(calls,0)
    assert.equal(api.getChatMessages(-1)[0].data.stat_data.n,5)
})

test('宿主提供的状态栏显示和差量可读，回写楼层时只保存变量', async () => {
    const data = snapshot('a',['时钟'])
    data.prepared = true
    data.messages[0].data = {
        stat_data:{hour:1}, display_data:{hour:'次日凌晨'}, delta_data:{hour:'9->1'}
    }
    const {window, actions} = page(3, data)
    const current = window.Mvu.getCurrentMvuData()
    assert.equal(current.display_data.hour,'次日凌晨')
    assert.equal(current.delta_data.hour,'9->1')
    current.stat_data.hour = 2
    await window.Mvu.replaceCurrentMvuData(current)
    assert.equal(JSON.stringify(actions[0].messages[0]),'{"stat_data":{"hour":2}}')
})

test('切换会话后丢弃异步脚本按钮更新', async () => {
    const {update, actions} = page(3, {chatId: 'a'})
    const script = update.scriptApi('menu', '菜单')
    let finish
    const result = script.updateScriptButtonsWith(() => new Promise(resolve => { finish = resolve }))
    await update({hostApi: 3, chatId: 'b', variables: {}, messages: [{id: 2, data: {}}]})
    finish([{name: '旧按钮'}])
    await assert.rejects(result, /切换/)
    assert.equal(actions.length, 0)
})
