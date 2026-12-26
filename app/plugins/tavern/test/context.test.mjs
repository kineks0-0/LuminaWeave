import { test } from 'node:test'
import assert from 'node:assert/strict'
import { page } from './page.mjs'

const messages = ['甲', '乙', '丙'].map((text, i) => ({id: i+1, text, name: '船员', data: {i}}))
const plain = value => JSON.parse(JSON.stringify(value))

test('当前角色、身份和预设跟随快照，数据副本互不污染', async () => {
    const state = {
        messages, character:'船员', user:'小雨', avatar:'crew.png', personaId:'rain',
        profile: {description:'向导', first_mes:'甲', alternate_greetings:['乙'], personaDescription:'乘客'},
        capacity:8192, model:'test', preset:'航线', presetData:{prompts:[{id:'main'}], prompts_unused:[]}
    }
    const {api, window, update} = page(3, state)
    const ctx = window.SillyTavern.getContext()
    assert.equal(ctx.characters[ctx.characterId].avatar, api.getCurrentCharacterId())
    assert.equal(ctx.getCharacterCardFields().description, '向导')
    assert.equal(ctx.maxContext, 8192)
    assert.equal(ctx.getChatCompletionModel(), 'test')
    assert.equal(api.getPersona('rain').description, '乘客')
    assert.equal(api.getLoadedPresetName(), '航线')
    assert.ok(api.isPresetSystemPrompt(api.getPreset('in_use').prompts[0]))
    const actor = await api.getCharacter('crew.png')
    actor.first_messages.pop()
    assert.deepEqual(plain((await api.getCharacter('current')).first_messages), ['甲','乙'])
    await assert.rejects(api.getCharacter('其他'), /未关联/)
    assert.equal(api.getMessageId('TH-message--12--0'), 12)
    await update({...state, variables:{}, user:'新用户', model:'next', scopes:{character:{extensionSettings:{mode:1}}}})
    assert.equal(ctx.name1, '新用户')
    assert.equal(window.SillyTavern.extensionSettings.mode, 1)
    assert.equal(ctx.getChatCompletionModel(), 'next')
})

test('聊天元数据、变量和消息编辑分别写入当前分支', async () => {
    const {window, actions, api} = page(3, {messages:plain(messages), variables:{n:2}})
    const ctx = window.SillyTavern.getContext()
    ctx.chatMetadata.port = '东'
    ctx.chatMetadata.variables.n++
    await ctx.saveMetadata()
    assert.deepEqual(plain(actions.shift()), {metadata:{port:'东'}, chat:{n:3}})
    ctx.chat[1].mes = '下船'
    ctx.chat[1].variables[0].i = 42
    await ctx.saveChat()
    assert.equal(api.getChatMessages(1)[0].message, '下船')
    assert.equal(api.getChatMessages(1)[0].data.i, 42)
    assert.equal(actions.shift().send[0].at, 1)
    await api.rotateChatMessages(0,1,3)
    assert.deepEqual(plain(api.getChatMessages().map(m => m.message)), ['下船','丙','甲'])
    assert.equal(actions.shift().send[0].middle, 1)
    await assert.rejects(api.rotateChatMessages(-1,1,3), /范围/)
})

test('旧世界书接口往返保留关键词、位置与递归配置', async () => {
    const {api, window} = page(3, {books:[{name:'航线', sources:['Character'], entries:[]}]})
    const {new_uids} = await api.createLorebookEntries('航线', [{comment:'雾', keys:['/灯塔/i'], content:'起雾',
        position:'at_depth_as_user', depth:2, prevent_recursion:true}])
    const uid = new_uids[0]
    await api.setLorebookEntries('航线', [{uid, content:'雾散'}])
    const [row] = await api.getWorldbook('航线')
    assert.equal(row.position.role, 'user')
    assert.equal(row.strategy.keys[0].source, '灯塔')
    assert.equal(row.recursion.prevent_outgoing, true)
    assert.equal((await window.SillyTavern.loadWorldInfo('航线')).entries[uid].content, '雾散')
    assert.equal(new api.RawCharacter(api.getCharData('current')).getCharacterBook().entries[0].comment, '雾')
    assert.equal((await api.deleteLorebookEntries('航线', [uid])).delete_occurred, true)
    assert.equal((await api.getWorldbook('航线')).length, 0)
    await assert.rejects(api.getLorebookEntries('其他'), /未关联/)
})

test('正则遵循作用范围、深度和显示开关', () => {
    const rule = {id:'x', scriptName:'地名', placement:[2], findRegex:'/(港口)/g', replaceString:'{{char}}的$1',
        trimStrings:[], markdownOnly:true, promptOnly:false, minDepth:1, maxDepth:2}
    const {api} = page(3, {character:'向导', profile:{regexes:{character:[rule]}}})
    assert.equal(api.getTavernRegexes({type:'character'})[0].source.ai_output, true)
    const format = (destination, depth) => api.formatAsTavernRegexedString('港口','ai_output',destination,{depth})
    assert.equal(format('display',1), '向导的港口')
    assert.equal(format('display',3), '港口')
    assert.equal(format('prompt',1), '港口')
})

test('提示词支持异步过滤、一次注入和按 ID 撤销', async () => {
    const {api, window, update} = page()
    const ctx = window.SillyTavern.getContext()
    const send = async () => {
        const request = {messages:[{role:'user', content:'出发'}]}
        await update.emit(api.tavern_events.CHAT_COMPLETION_SETTINGS_READY, request)
        return request.messages.map(m => m.content)
    }
    const row = {id:'route', role:'system', content:'向东', depth:1, position:'in_chat'}
    const old = api.injectPrompts([row])
    api.injectPrompts([{...row, content:'向西', filter:async () => true}], {once:true})
    old.uninject()
    await ctx.setExtensionPrompt('weather','雨',1,0,false,2)
    assert.deepEqual(await send(), ['向西','出发','雨'])
    assert.deepEqual(await send(), ['出发','雨'])
    api.uninjectPrompts(['weather'])
    assert.deepEqual(await send(), ['出发'])
})

test('Context 将普通生成、静默生成和停止转交给发起脚本', async () => {
    const {actions, update} = page()
    const ctx = update.scriptApi('a','甲').SillyTavern.getContext()
    assert.equal(await ctx.getTokenCountAsync('出发abcd', 2), 5)
    await ctx.generate('normal')
    assert.equal(actions.shift().trigger, true)
    const result = ctx.generateQuietPrompt({quietPrompt:'询问天气'})
    await Promise.resolve()
    const request = actions.shift().requests[0]
    assert.equal(request.params.user_input, '询问天气')
    update.reply({id:request.id, result:{content:'晴'}})
    assert.equal(await result, '晴')
    const cancelled = ctx.generate('quiet', {quiet_prompt:'风向'})
    assert.equal(ctx.stopGeneration(), true)
    await assert.rejects(cancelled, /停止/)
})

test('消息网页独立生成合并常驻和临时注入，过滤器不会传给宿主', async () => {
    const {api, update, actions} = page(4)
    const row = {id:'route', role:'system', content:'向东', depth:1, position:'in_chat'}
    api.injectPrompts([{...row, filter:async () => true}], {once:true})
    const answer = api.generateRaw({user_input:'天气', injects:[{role:'assistant', depth:0, content:'晴', position:'in_chat'}]})
    await new Promise(resolve => setImmediate(resolve))
    const request = actions[0].requests[0]
    assert.deepEqual(plain(request.params.injects.map(p => p.content)), ['向东','晴'])
    assert.ok(!('filter' in request.params.injects[0]))
    update.reply({id:request.id, result:{content:'到港'}})
    assert.equal(await answer, '到港')
    await assert.rejects(api.generate({injects:[{...row, should_scan:true}]}), /扫描世界书/)
})
