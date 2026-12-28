import { test } from 'node:test'
import assert from 'node:assert/strict'
import { page } from './page.mjs'

const plain = value => JSON.parse(JSON.stringify(value))

test('整批写回原消息不产生编辑，只变更当前候选的变量时走楼层变量', async () => {
    const {api, actions, window} = page(3, {
        swipe:0, swipes:['出发','归来'], messages:[
            {id:1, name:'领航员', text:'出发', data:{port:'甲'}},
            {id:2, name:'旅客', user:true, text:'登船', data:{}}
        ]
    })
    await api.setChatMessages(api.getChatMessages('all'))
    await api.setChatMessages(api.getChatMessages('all', {include_swipes:true}))
    await api.setChatMessages([{message_id:0, swipe_id:0}])
    assert.deepEqual(plain(actions), [])
    const ctx = window.SillyTavern.getContext()
    ctx.chat[0].variables[0].port = '乙'
    await ctx.saveChat()
    assert.deepEqual(plain(actions), [{messages:{0:{port:'乙'}}}])
    assert.equal(api.getChatMessages(0)[0].data.port,'乙')
    await api.setChatMessages(api.getChatMessages('all').map(r => r.message_id === 0 ? {...r,message:'清晨出发'} : r))
    assert.deepEqual(plain(actions[1].send), [{at:0, remove:1, rows:[{role:'assistant',text:'清晨出发'}]}])
    assert.deepEqual(plain(api.getChatMessages(0)[0].swipes), ['清晨出发','归来'])
})

test('仅修改未选中的候选时保留候选数组，重复保存不会触发编辑', async () => {
    const {api, actions} = page(3, {
        swipe:0, swipes:['出发','归来'], messages:[{id:1, text:'出发', data:{}}]
    })
    const [row] = api.getChatMessages(0, {include_swipes:true})
    row.swipes[1] = '返航'
    row.swipes_data[1].port = 2
    await api.setChatMessages([row])
    await api.setChatMessages(api.getChatMessages(0, {include_swipes:true}))
    assert.equal(actions.length, 1)
    const [edit] = actions[0].send[0].rows
    assert.deepEqual(plain(edit.swipes), ['出发','返航'])
    assert.equal(edit.swipes_data[1].port, 2)
    assert.equal(api.getChatMessages(0)[0].message, '出发')
})

test('开场白连续切换后立即读取候选正文和各自变量', async () => {
    const {api, actions, window} = page(3, {
        swipe:0, swipes:['出发','归来'], messages:[{id:1, name:'领航员', text:'出发', data:{port:'甲'}}]
    })
    const ctx = window.SillyTavern.getContext()
    assert.equal(ctx.chat[0].mes, '出发')
    await api.setChatMessages([{message_id:0, swipe_id:1}])
    assert.deepEqual(plain(actions), [{opening:1}])
    assert.equal(api.getChatMessages(0,{include_swipes:true})[0].swipe_id, 1)
    assert.equal(ctx.chat[0].mes, '归来')
    await api.setChatMessages([{message_id:0, swipe_id:0}])
    assert.equal(ctx.chat[0].mes, '出发')
    await api.setChatMessages([{message_id:0, swipe_id:1}])
    assert.deepEqual(plain(api.getVariables({type:'message'})), {})
    api.replaceVariables({port:'乙'}, {type:'message',message_id:0})
    assert.equal(ctx.chat[0].variables[1].port,'乙')
    await api.setChatMessages([{message_id:0, swipe_id:0}])
    assert.equal(api.getChatMessages('0')[0].data.port,'甲')
    assert.deepEqual(plain(api.getChatMessages(0,{include_swipes:true})[0].swipes_data), [{port:'甲'},{port:'乙'}])
})

test('选中的候选数据、附加信息和正文随编辑保留，外部对象不会回写快照', async () => {
    const {api, actions} = page(3, {messages:[{id:1, text:'甲', data:{route:1}, extra:{t:1}}]})
    const data = [{route:1},{route:2}]
    await api.setChatMessages([{message_id:-1, swipes:['甲','乙'], swipes_data:data, swipes_info:[{t:1},{t:2}], swipe_id:1}])
    data[1].route = 9
    assert.equal(api.getChatMessages(-1)[0].data.route,2)
    assert.equal(actions[0].send[0].rows[0].swipes_data[1].route,2)
    await api.setChatMessages([{message_id:0, message:'丙'}, {message_id:-1, extra:{t:3}}])
    await api.setChatMessages([{message_id:0, swipe_id:0}])
    const [row] = api.getChatMessages(0,{include_swipes:true})
    assert.deepEqual(plain(row.swipes), ['甲','丙'])
    assert.deepEqual(plain(row.swipes_info), [{t:1},{t:3}])
    assert.equal(row.swipes_data[0].route,1)
})

test('批量编辑同步移动楼层变量，筛选范围与消息角色一致', async () => {
    const messages = ['港','塔','船'].map((text,i) => ({id:i+1, text, data:{}, user:i===2, is_hidden:i===1}))
    const {api, actions} = page(3, {messages})
    api.replaceVariables({route:1}, {type:'message',message_id:2})
    const removed = api.deleteChatMessages([1,-2])
    const rotated = api.rotateChatMessages(0,1,2)
    await Promise.all([removed,rotated])
    assert.deepEqual(plain(actions[0].messages), {0:{route:1}})
    assert.equal(api.getChatMessages('0-{{lastMessageId}}', {role:'assistant',hide_state:'unhidden'})[0].message,'港')
    await api.createChatMessages([{role:'system',message:'注释', is_hidden:true}], {insert_before:-1})
    assert.equal(api.getChatMessages('-1-0', {hide_state:'hidden'})[0].message,'注释')
})

test('扩展变量与 Context 共用当前角色设置，保留其他扩展和脚本数据', async () => {
    const {api, window, update, actions} = page(3, {scopes:{character:{flag:true, extensionSettings:{music:{on:true}}}}})
    const ctx = window.SillyTavern.getContext()
    const option = {type:'extension',extension_id:'map'}
    assert.equal(ctx.extensionSettings.music.on,true)
    api.replaceVariables({x:1}, option)
    assert.equal(ctx.extensionSettings.map.x, 1)
    ctx.extensionSettings.map.x = 3
    await ctx.saveSettingsDebounced()
    assert.equal(api.getVariables(option).x,3)
    assert.deepEqual(plain(actions.at(-1).scopes.character), {flag:true, extensionSettings:{music:{on:true}, map:{x:3}}})
    const a = update.scriptApi('a','甲')
    const b = update.scriptApi('b','乙')
    await a.updateVariablesWith(async () => ({route:1}), {type:'script'})
    assert.equal(a.getVariables({type:'script'}).route,1)
    assert.equal(b.getVariables({type:'script'}).route,undefined)
})

test('结构化聊天变量能通过索引更新且保留数组和对象类型', async () => {
    const {api} = page(3, {variables:{media:{items:['灯'],enabled:true}, history:['甲']}})
    await api.triggerSlash('/setvar key=media index=enabled as=boolean false | /addvar key=history 乙')
    assert.deepEqual(plain(api.getVariables()), {media:{items:['灯'],enabled:false}, history:['甲','乙']})
    assert.equal(await api.triggerSlash('/getvar index=items media'),'["灯"]')
})

test('会话切换后异步变量和同名世界书的旧回调不能写入新会话', async () => {
    const state = {chatId:'旧', variables:{}, messages:[], books:[{name:'海图',sources:['Chat'],entries:[]}]}
    const {api, actions, update} = page(3, state)
    let resume
    const wait = new Promise(resolve => { resume = resolve })
    const vars = api.updateVariablesWith(async () => { await wait; return {flag:true} })
    const book = api.updateWorldbookWith('海图', async () => { await wait; return [{content:'旧'}] })
    await update({...plain(state),chatId:'新'})
    resume()
    await assert.rejects(vars,/会话已切换/)
    await assert.rejects(book,/会话已切换/)
    assert.equal(actions.length,0)
})

test('多来源世界书保留分组、角色、正则、递归及持续轮数，更新事件与 Context 一致', async () => {
    const books = [['主',['Character','Global']],['副',['Character']],['航线',['Chat']]]
        .map(([name,sources]) => ({name,sources, entries:[]}))
    const {api, window, actions} = page(3,{books})
    assert.deepEqual(plain(api.getCharWorldbookNames('current')), {primary:'主',additional:['副']})
    assert.deepEqual(plain(api.getGlobalWorldbookNames()), ['主'])
    assert.equal(api.getChatWorldbookName('current'),'航线')
    assert.throws(() => api.getCharWorldbookNames('其他角色'), /当前角色/)
    const events = []
    api.eventOn(api.tavern_events.WORLDINFO_UPDATED, (name, data) => events.push([name,data]))
    const {new_entries} = await api.createWorldbookEntries('主', [
        {uid:7, name:'潮汐', strategy:{type:'selective',keys:[/east/i], keys_secondary:{logic:'and_all', keys:[/a/g]}},
            position:{type:'at_depth',role:'assistant'}, recursion:{prevent_outgoing:true},
            group:'海况', groupWeight:36, groupOverride:true, effect:{sticky:2}, extra:{label:'夜'}},
        {uid:7, name:'日出'}
    ])
    assert.notEqual(new_entries[0].uid,new_entries[1].uid)
    assert.equal(actions[0].books['主'][0].strategy.keys[0],'/east/i')
    await api.setLorebookEntries('主',[{uid:7,content:'潮起'}])
    const [entry] = await api.getLorebookEntries('主',{filter:{group:'海况'}})
    assert.equal(entry.group_weight,36)
    assert.equal(entry.extra.label,'夜')
    const info = await window.SillyTavern.loadWorldInfo('主')
    assert.deepEqual(plain(events.at(-1)), ['主',plain(info)])
    assert.equal(info.entries[7].role,2)
    assert.equal(info.entries[7].selectiveLogic,3)
    assert.equal(info.entries[7].sticky,2)
    assert.equal(info.entries[7].preventRecursion,true)
    info.entries[7].extra.label = '日'
    const [row] = await api.getWorldbook('主')
    assert.equal(row.extra.label,'夜')
    assert.equal(row.strategy.keys_secondary.keys[0].source,'a')
    assert.equal(row.groupOverride,true)
})
