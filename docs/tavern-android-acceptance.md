# 酒馆兼容 Android 真机验收

用 LuminaWeave 主应用打开角色卡，检查从 WebView 点击到会话存档的完整流程。先用仓库示例验证权限和消息，再用真实卡检查模型回复和脚本回调。接口范围见[兼容性矩阵](tavern-compatibility.md)。

## 静态面板交互

2026-12-27，内置适配包 `1.21.2`，在 Android 17 真机上打开脱敏卡的已有会话。第 15 条消息包含两个独立网页，中间夹着一个静态面板。面板由 3 个原始按钮更新为 7 个脚本按钮，另有 1 个可点击的列表项。展开面板、点列表项进入详情、返回和收起期间，消息网页未重载。隔离验证中，仅中间页收到更新，修改正文后重新解析仍保留前后两页的 HTML。

2026-12-27，内置适配包 `1.21.1`，Android 17，WebView `159.0.8154.107`。使用无联网权限的独立 Debug 包和保留 HTML、CSS、脚本逻辑的脱敏卡，在消息 WebView 中模拟触摸。

- 点列表项内部的文字区域、动态卡片和私信行，均能打开详情并返回。切换标签、打开设置后折叠区保持展开，消息网页未重新加载。重启进程后再次点击列表项仍能进入详情。
- 给面板文本框填入测试值并点提交，脚本端的酒馆草稿包含该值。将下拉框临时展开为三行，点第二项后消息页与脚本页的选中索引均为 1。未测试系统弹出的选择窗口或模型发送。

另在 Chromium 中延迟转发点击。点击列表项后向前插入一行，仍打开原来的详情。转发前删除目标行，不会触发其他控件。保留原输入框时输入值不变，换成新输入框时旧值清空。脚本预选的下拉项在首次显示和替换控件后均正确。

## 预设脚本

2026-12-27，在 Android 17 真机上使用无联网权限的独立 Debug 包，导入一张测试角色卡和一份测试预设。角色卡有一个脚本，预设内含一个同 ID 的网页脚本和一个 QuickJS 脚本。

- 首次选择预设时仅运行角色卡脚本。授权后共运行三个脚本，QuickJS 写入预设脚本变量，网页脚本从父页面读取消息，用预设变量替换静态面板内容。
- 切到标准预设后，旧会话的脚本授权失效，只剩角色卡脚本，原预设的面板替换消失。
- 切回测试预设并关闭角色卡脚本，两个预设脚本仍运行，面板替换生效。重启进程后，预设授权保留，再次切换结果一致。

## 插件渲染节点

2026-12-27，内置适配包 `1.21.0`。设备 `2605EPN8EC`，Android 17，WebView `159.0.8154.107`。独立 Debug 包无联网权限，使用保留 HTML、CSS 和脚本逻辑的脱敏卡。测试包将角色脚本启动延迟 2.4 秒。每轮重新启动进程，分别加载一次脚本环境和一次消息网页。

| 场景 | 结果 |
| --- | --- |
| 首次导入，没有缓存 | 等待 1.5 秒后显示原面板，脚本就绪后由 3 个按钮原地更新为 7 个，折叠区保持展开 |
| 重进会话，命中缓存 | 729 个采样帧均为 7 个按钮，146 条样式规则，未重复更新 DOM 或写入缓存 |
| 每隔 65 毫秒修改面板属性，共 20 次 | 原地更新 20 次，合并写入 1 次。重启后 120 毫秒和 1.8 秒均读到末值，实时结果到达后原地更新 1 次 |
| 追加 JS 和 Kotlin 节点 | 酒馆节点优先级 100，JS 节点 120 添加标记，Kotlin 节点 130 改写标记。重启后从首个内容帧起有最终标记，无 3 按钮帧。20 次变更后保留 7 个点击绑定、146 条样式规则和同一展开节点 |
| 控件权限 | 保留原样的按钮保留转发标记，新增或改写的按钮不保留转发标记和内联事件，新增 iframe 被移除 |

记录宿主收到更新至发出 DOM 补丁的耗时，未计入 WebView 绘制。每轮取连续 20 次变更。仅酒馆节点时中位数 7 ms，P95 为 8 ms。追加两个节点并重启后中位数 13.5 ms，P95 为 17 ms。

## 内嵌脚本离线验收

2026-12-27，内置适配包 `1.20.0`。真机 `2605EPN8EC`，Android 17，Android System WebView `159.0.8154.107`。使用独立包名和空数据库的 Debug 测试包，移除联网权限，关闭 WebView 网络加载。通过应用的导入、会话和脚本按钮接口执行，未连接模型。

| 样本 | 结果 |
| --- | --- |
| 仓库示例「雾港领航员」 | 开场白包含网页，角色脚本数为 0，未报告网页错误 |
| MVU 示例「青空 理」原始 PNG | 启动 2 个角色脚本，生成初始变量，未报告加载或运行错误 |
| 占位样卡 | 2 个脚本仅运行启用的 1 个。动态导入本地 `mvu_zod`，可访问 Zod、MVU、聊天上下文和父页面输入框。脚本按钮可回写变量 |
| 占位样卡的正则面板 | 开场白中的占位符经显示正则替换为折叠区和按钮。脚本启动前后都能在消息 WebView 中读取节点。脚本将文字由「启动前」更新为「启动后」，点击网页按钮后角色脚本回写变量。开场白原文仍含占位符 |
| 正则面板连续更新 | 展开折叠区后，每隔 250 毫秒刷新一次文字和属性，同一轮重复写入相同文字。5 轮更新共加载 1 次消息网页，折叠区保留同一 DOM 节点并保持展开。最后点击面板按钮，角色脚本成功回写变量 |
| 正则面板样式 | 角色脚本在父页面 `head` 添加 `<style>`，通过数据属性和类名选中面板文字。消息页首次加载读到字号 17.1px，改写后为 20.7px，移除后恢复为 11.7px，文字颜色也恢复。期间刷新 5 次文字，网页只加载 1 次，折叠区保持展开，按钮可回写变量 |
| 双脚本样卡 | 授权前运行 0 个脚本。交换发布者和等待者的顺序，两次都得到 7。切换开场分支后旧会话失效，新分支得到 7。撤销后运行 0 个脚本，重新授权并重启后仍得到 7 |

占位样卡沿用两项脚本的启停和按钮结构，内容及逻辑用测试数据替换。结果只覆盖表中列出的调用。导入页手动操作、真实模型费用和第三方联网模块需另外验证。

### 脱敏角色卡的静态面板

保留显示正则生成的 HTML 标签和属性、CSS 规则、脚本逻辑及启用状态。开场白、世界书、脚本与变量中的敏感内容使用一致的占位符。使用上述离线设备和独立测试包，按默认配置启动两个脚本中已启用的一个。

- 默认开场白的角色脚本将面板按钮从 3 个更新为 7 个。父页面和消息页都命中 36 条样式规则，覆盖 44 个元素。默认开场白自然启动时只发布一次面板内容，消息页只加载一次。
- 压测在面板展开后额外修改一个文本节点，每隔 80 毫秒写入一次，每轮 50 次。对比网页导航和 WebView 消息通道，每种各取两轮完整的前台数据，排除计时器被限速的一轮。用 WebView 的 `postVisualStateCallback` 记录更新可供绘制的时间，实际屏幕呈现时间未测量。

| 测量项 | 调整前 | 调整后 |
| --- | ---: | ---: |
| 角色脚本发布至宿主收到更新的中位耗时 | 15.5 ms | 1 ms |
| 写入至可绘制的中位耗时 | 43 ms | 24.5 ms |
| 写入至可绘制的第 95 百分位耗时 | 50 ms | 35 ms |
| 压测窗口内应用慢帧（Android `gfxinfo`） | 37 / 280 | 19 / 274 |

另以 20 毫秒间隔连续刷新 200 次。网页导航一轮收到 197 次，末值未显示。WebView 消息通道两轮均收到全部 200 次更新，末值正确，写入至可绘制的中位耗时为 31 ms，95 分位为 38 ms。两轮均未重载网页。

最长开场白另测 50 轮，每轮连续写入 20 次。1,000 次写入合并成 50 次面板更新，折叠区保持展开，7 个面板按钮均可见，助手输入框保留同一节点。

慢帧统计覆盖当时整个应用窗口。以上为单台设备 Debug 包的短时结果，刷新频率由测试指定。

### 首屏与延迟替换

在没有面板缓存时，用同一张脱敏卡分别测试默认设置、停用脚本和人为延迟或中断脚本执行。使用 `requestAnimationFrame` 逐帧记录按钮数量、事件转发标记、样式规则和折叠区状态，并在 WebView 可绘制时复查。每组均只加载一次消息网页。

| 启动条件 | 真机结果 |
| --- | --- |
| 默认启动 | 首个有内容的帧包含 7 个面板按钮，样式和事件转发标记均已就绪 |
| 延迟 900 ms | 等待时不插入未替换的 HTML，首次显示即为带样式的 7 个按钮，未观察到原来的 3 个按钮 |
| 执行报错或关闭脚本 | 直接显示原来的 3 个按钮 |
| 脚本无响应 | 会话共用的 1.5 秒等待窗口结束后显示原面板 |
| 延迟 2.4 秒 | 超时后先显示原面板，结果到达时原地更新为 7 个按钮，折叠区保留同一节点且仍展开 |

等待期间沿用已有快照或占位高度。切换角色脚本的消息替换功能后，网页快照和历史高度按新布局重新建立。超时后的样式和尺寸变化仍可能引起布局移动。

### 重新进入会话

保留同一会话的数据，结束独立测试包进程后重新启动。延迟只加在测试包的脚本入口，卡片中的脚本和正则保持一致。每轮只加载一次消息网页，首个内容帧均有 7 个按钮和对应样式。等待期间展开折叠区，脚本返回后仍为同一个展开节点。

| 条件 | 真机结果 |
| --- | --- |
| 缓存命中，脚本延迟 2.4 秒 | 399 个采样帧均为 7 个按钮。实时结果相同，未重复更新 DOM 或写入面板缓存 |
| 缓存命中，脚本延迟 5 秒 | 730 个采样帧均为 7 个按钮。1.5 秒后仍显示缓存，脚本返回前后测得的面板高度一致 |
| 每隔 65 毫秒修改一次面板属性，共 20 次 | 20 次原地更新，合并为 1 次面板缓存写入，最终值为 20 |
| 连续修改后再次重启 | 启动后 120 毫秒和 1.8 秒的消息页采样均读到 20，实时结果到达后原地更新 1 次，恢复当前值 |

采样时间从消息网页加载完成算起。缓存保存静态面板的 HTML 和 CSS，脚本事件由本轮角色脚本处理。实时内容本身改变高度时，布局仍会随内容调整。

### 复测跨脚本调用

将下面的 JSON 保存为角色卡，在 Android 上导入并开启酒馆助手脚本。打开会话后查看聊天变量 `result`。交换两个脚本在数组中的位置，用不同的角色名再次导入。两次的值都应为 7。

```json
{
  "name": "脚本联动验收",
  "description": "体力计算",
  "first_mes": "启程",
  "alternate_greetings": ["远航"],
  "extensions": {
    "tavern_helper": {
      "scripts": [
        {
          "type": "script", "id": "show", "enabled": true, "name": "行动面板",
          "content": "await waitGlobalInitialized('Stamina'); const value = Stamina.compute(10); setTimeout(() => insertOrAssignVariables({result: String(value)}), 150)"
        },
        {
          "type": "script", "id": "lib", "enabled": true, "name": "体力计算",
          "content": "initializeGlobal('Stamina', {compute: n => n - 3})"
        }
      ]
    }
  }
}
```

## 主聊天与独立生成实测记录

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
3. 只对可信的测试卡关闭「限制酒馆网页访问对话」。有内嵌脚本时，导入页开启「启用酒馆助手脚本」，再在「会话选项 → 会话插件 → 角色卡脚本」检查脚本状态。权限含义见[酒馆网页权限](guide/tavern.md#酒馆网页权限)。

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
