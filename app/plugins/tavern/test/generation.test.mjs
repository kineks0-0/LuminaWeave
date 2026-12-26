import { test } from 'node:test'
import assert from 'node:assert/strict'
import { page } from './page.mjs'

test('网页按请求编号接收并发结果和流式事件', async () => {
    const {api, update, actions} = page()
    const events = []
    for (const [key, name] of Object.entries(api.iframe_events)) {
        api.eventOn(name, (...args) => events.push([key, ...args]))
    }
    const first = api.generateRaw({generation_id: 'a', should_stream: true, user_input: '航线'})
    const second = api.generate({generation_id: 'b', should_return_reasoning: true})
    await Promise.resolve()
    const [a, b] = actions[0].requests
    assert.equal(a.method, 'generateRaw')
    assert.equal(a.params.ordered_prompts.at(-1), 'user_input')
    update.reply({id: a.id, started: true})
    update.reply({id: a.id, delta: '白'})
    update.reply({id: a.id, delta: '礁'})
    update.reply({id: b.id, result: {content: '港', reasoning: '东'}})
    update.reply({id: a.id, result: {content: '白礁'}})
    assert.equal(await first, '白礁')
    assert.deepEqual(await second, {content: '港', reasoning: '东'})
    assert.deepEqual(events.filter(e => e[0] === 'STREAM_TOKEN_RECEIVED_FULLY'),
        [['STREAM_TOKEN_RECEIVED_FULLY', '白', 'a'], ['STREAM_TOKEN_RECEIVED_FULLY', '白礁', 'a']])
    assert.deepEqual(events.at(-1), ['GENERATION_ENDED', '白礁', 'a'])
})

test('停止、失败及迟到响应互不干扰', async () => {
    const {api, update, actions} = page()
    const first = api.generate({generation_id: 'a'})
    const second = api.generate({generation_id: 'b'})
    await assert.rejects(api.generate({generation_id: 'b'}), /已在使用/)
    assert.equal(api.stopGenerationById('a'), true)
    assert.equal(api.stopGenerationById('a'), false)
    await assert.rejects(first, /停止/)
    const [a, b] = actions[0].requests
    assert.equal(actions.at(-1).requests[0].method, 'stop')
    update.reply({id: a.id, result: {content: '迟到'}})
    update.reply({id: b.id, error: '超出预算'})
    await assert.rejects(second, /超出预算/)
    assert.equal(api.stopAllGeneration(), false)
})

test('旧宿主直接提示升级，保留同步读取接口', async () => {
    const {api, actions} = page(1)
    await assert.rejects(api.generate({user_input: '航线'}), /升级/)
    assert.equal(api.getCurrentMessageId(), 0)
    assert.equal(actions.length, 0)
})

test('两个面板脚本可以使用相同生成编号并独立停止', async () => {
    const {update, actions} = page()
    const a = update.scriptApi('a', '甲')
    const b = update.scriptApi('b', '乙')
    const first = a.generate({generation_id: 'route'})
    const second = b.generate({generation_id: 'route'})
    await Promise.resolve()
    assert.equal(a.stopAllGeneration(), true)
    await assert.rejects(first, /停止/)
    update.reply({id: actions[0].requests[1].id, result: {content: '到港'}})
    assert.equal(await second, '到港')
})

test('脚本传入的密钥不进入宿主请求', async () => {
    const {api, actions} = page()
    await assert.rejects(api.generate({custom_api: {key: 'test'}}), /密钥/)
    assert.equal(actions.length, 0)
})
