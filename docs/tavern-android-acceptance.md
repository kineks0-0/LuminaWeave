# 酒馆兼容 Android 真机验收

用 LuminaWeave 主应用打开角色卡，检查从 WebView 点击到会话存档的完整流程。先用仓库示例验证权限和消息，再用真实卡检查模型回复和脚本回调。接口范围见[兼容性矩阵](tavern-compatibility.md)。

## 实测记录

2026-12-26，应用版本对应提交 `5aec269`，内置适配包 `1.19.0`，宿主接口 `4`。设备型号 `2605EPN8EC`，Android 17，Android System WebView `159.0.8154.107`。通过 Android Debug 主应用的 `MainActivity` 在隔离数据库中验收，开启「限制酒馆网页联网」。应用通过 HTTPS 使用 `deepseek-flash` 的 OpenAI Chat Completions 接口，主回复输出上限为 384 tokens。

| 样本 | 实测结果 |
| --- | --- |
| 「新三国」原始 PNG，页面标题「新三国天意 - 开局设置」 | 离线加载 Vue 3 表单，填写 7 项并确认。消息数从 1 增至 2，再增至 3。用户消息含表单内容，助手回复 55 字符，未中断 |
| 重启主应用，重开上述会话 | 仍有 3 条消息，末条仍为助手回复，长度 55 字符，未中断 |
| 「新三国」加装测试脚本的副本 | 两个独立请求分别返回 `red` 和 `blue`，各自的流式增量拼接后与最终正文一致。聊天仍只有 1 条开场白 |

本次记录覆盖上述设备、构建和模型。`Test` 按钮及颜色回调仅存在于测试副本。其他设备、Release 构建、其他模型和下文的异常场景需分别记录结果。复测自然语言回复时只核对角色、内容、完成状态和恢复情况，不要求固定字数。

## 准备

1. 使用独立测试环境和新会话，记录应用提交、适配包、Android 和 WebView 版本。真实卡需自行准备，仓库提供[雾港领航员](../app/samples/tavern-page.json)作为公开样本。
2. 在「设置 → 酒馆兼容」开启兼容，选择「对话内显示」。开启「限制酒馆网页联网」，在「网页依赖」启用酒馆助手注入、Vue 3、jQuery、Lodash、Zod 和 js-yaml。JSON5 随 js-yaml 提供。
3. 只对可信的测试卡关闭「限制酒馆网页访问对话」。在「会话选项 → 会话插件 → 角色卡脚本」检查脚本状态。权限含义见[酒馆网页权限](guide/tavern.md#酒馆网页权限)。

> 限制网页联网后，应用仍可向远程模型发送请求。表单确认会触发一次主聊天生成，点击一次 `Test` 会发起两次独立生成，均可能计费。使用测试数据，关闭自动额外解析，不在记录中附上密钥、原卡或私人对话。

## 无需模型的检查

### 网页与消息

1. 导入「雾港领航员」，输入草稿，点击开场白中的「下一页」，再点「登船」。
2. 确认页面可翻页，只追加一条用户消息，目的地变成「白礁灯塔」，草稿保留，无模型回复。
3. 开启「限制酒馆网页访问对话」并重新打开页面。确认页面仍能翻页，「登船」按钮隐藏或失效，对话消息和变量保持不变。后续测试恢复对话访问权限。

### MVU 状态栏

1. 导入「青空 理」，选开场白 3。展开角色信息、切换「仅显示变更」，再打开全屏网页。切换开场白 2 后切回，核对身份和时间。
2. 通过助手追加角色消息 `夜深了。<UpdateVariable>_.set('时间', '09:00', '01:00');</UpdateVariable> <StatusPlaceHolderImpl/>`。正文与状态栏应分开显示，时间变为次日 01:00。切换分支再返回、冷启动后分别核对日期和差量。
3. 导入 `青空 理_initvar_variant.png`，选开场白 4。在全屏状态栏展开「理的信息」，开启「仅显示变更」，核对好感度从 0 变为 60、主导感从 0.1 变为 1。

## 远程模型检查

### 原卡表单与主聊天

1. 选择已配置的聊天模型，导入「新三国」原始 PNG 并新建会话。确认只有一条开场白，页面显示 5 个单行输入框和 2 个多行输入框。
2. 前 6 项依次填写「建安元年」「许昌」「旅人」「云」「子安」「游学」，最后一项填入 `请仅用一句话描写城门前的景象。` 点击「完成设置」，核对预览后点一次「确认」。
3. 确认 `createChatMessages` 追加一条用户消息，`triggerSlash('/trigger')` 生成一条非空助手回复。完成后共 3 条消息，无重复发送、持续忙碌或中断提示。
4. 结束应用进程后重新打开同一会话。检查消息数、末条角色、回复内容和完成状态，确认不会自动重复生成。

### 扩展脚本与并发生成

在「新三国」的 JSON 副本上加入两个角色脚本和一个网页按钮。没有原卡时可用「雾港领航员」生成测试副本，单独验证回调和流式结果。公开样本不覆盖原卡的 Vue 表单。

<details>
<summary>用 Node.js 生成测试副本</summary>

将代码保存为 `make-test-card.mjs`。传入「新三国」导出的 JSON 或仓库示例，输出到一个新文件，例如 `node make-test-card.mjs app/samples/tavern-page.json > test-card.json`。脚本只在本地构造副本，会替换副本中的角色脚本。

```js
import { readFileSync } from 'node:fs'

const card = JSON.parse(readFileSync(process.argv[2], 'utf8'))
const data = card.data
data.name += '（并发测试）'
const quick = `
  import {get} from 'lodash-es'
  eventOn(tavern_events.CHAT_COMPLETION_SETTINGS_READY, async request => {
    await Promise.resolve()
    const m = get(request, 'messages[0]')
    if (m?.content === 'A') m.content = 'red'
    if (m?.content === 'B') m.content = 'blue'
  })`
const browser = `
  import $ from 'jquery'
  import {z} from 'https://esm.sh/zod@4'
  eventOn(tavern_events.CHAT_COMPLETION_SETTINGS_READY, async request => {
    const m = request.messages[0]
    const color = z.string().parse(m.content)
    await new Promise(done => setTimeout(done, color === 'red' ? 180 : 30))
    m.content = 'Return only the following color in English without punctuation: ' + $.trim(color)
  })`
data.extensions.tavern_helper = {scripts: [
  {type: 'script', enabled: true, id: 'colors', name: '颜色映射', content: quick},
  {type: 'script', enabled: true, id: 'prompt', name: '颜色指令', content: browser}
]}
const panel = `
  <button id="run" disabled>Test</button><pre id="result"></pre>
  <script type="module">
    import {get} from 'https://cdn.jsdelivr.net/npm/lodash-es@4.17.21/+esm'
    import {z} from 'zod'
    import JSON5 from 'json5'
    import $ from 'jquery'
    const ids = z.array(z.string()).parse(get(JSON5.parse("{ids:['A','B']}"), 'ids'))
    const chunks = {}
    eventOn(iframe_events.STREAM_TOKEN_RECEIVED_INCREMENTALLY, (delta, id) => {
      chunks[id] += delta
    })
    $('#run').prop('disabled', false).one('click', async () => {
      $('#run').prop('disabled', true)
      try {
        const results = await Promise.all(ids.map(async id => {
          chunks[id] = ''
          const text = await generateRaw({
            user_input: id, generation_id: id, ordered_prompts: ['user_input'],
            should_stream: true, custom_api: {max_tokens: 128}
          })
          return [text, chunks[id] === text]
        }))
        $('#result').text(JSON.stringify(results))
      } catch (error) {
        $('#result').text(String(error))
      }
    })
  </script>`
const form = data.extensions.regex_scripts?.find(r => r.scriptName === '开局')
const page = form ? form.replaceString : data.first_mes
if (!page.includes('</body>')) throw Error('找不到开局网页')
const html = page.replace('</body>', () => panel + '</body>')
if (form) form.replaceString = html
else data.first_mes = html
console.log(JSON.stringify(card))
```

</details>

1. 导入副本并新建会话，确认「颜色映射」和「颜色指令」都已启用，网页中的 `Test` 按钮可点。保持网页联网限制开启。
2. 只点一次 `Test`。QuickJS 先把 A、B 改为 `red`、`blue`，网页脚本再异步添加输出要求。两个请求分别使用自己的 `generation_id`，完成顺序不限。
3. 按 A、B 的顺序查看结果。参考输出为 `[["red",true],["blue",true]]`。颜色用于检查请求修改，布尔值表示各自收到的增量拼接后是否等于最终正文。若模型多输出了文字，分别记录指令遵循和流式一致性。
4. 确认没有新增用户或助手消息。另开测试会话复测取消，在请求完成前关闭对应网页或切换会话，确认迟到结果不会写入新会话。

## 复测记录

| 应用提交与适配包 | 设备、系统与 WebView | 卡片与开场白 | 模型与协议 | 操作与预期 | 实际结果 |
| --- | --- | --- | --- | --- | --- |
|  |  |  |  |  |  |

定位问题时可对照[适配包回归基线](../app/plugins/tavern/README.md#回归基线)。Node 和 JVM 用例分别覆盖网页助手与宿主行为，真机结果单独记录。
