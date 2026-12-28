import { extractTavernPages } from './pages'
import type { Tavern, Helper } from './contract'
import type { createProfiles } from './profiles'

// 静态面板内的变化不改变正文分段，不需要宿主重新识别和加载整条消息。
export function renderPanel(before: string, context: {original?: ReturnType<typeof extractTavernPages>, after?: string, isolated?: Map<number, string>}) {
    const {original, after, isolated} = context
    if (!original || after == null) return null
    // 只有正文或分段变化时才拼回独立网页，面板刷新无需传递整页脚本。
    const fullText = () => {
        if (!isolated?.size) return after
        return after.replace(/<!--lw-page:(\d+)-->/g, (marker, index, offset) => {
            const page = isolated.get(Number(index))
            if (!page) return marker
            // 末页后追加的正文不能与结束围栏同一行。
            const next = after[offset + marker.length]
            return next && next !== '\n' && next !== '\r' && /`[ \t]*$/.test(page) ? page + '\n' : page
        })
    }
    if (!original.length) return fullText()
    const pages = extractTavernPages(after, '')
    if (pages.length !== original.length) return fullText()
    let a = 0, b = 0
    for (const [i, page] of pages.entries()) {
        if (before.slice(a, original[i].start) !== after.slice(b, page.start)) return fullText()
        a = original[i].end
        b = page.end
    }
    if (before.slice(a) !== after.slice(b)) return fullText()
    const panels: (string|null)[] = pages.map(page => page.html)
    isolated?.forEach((_, index) => panels.splice(index, 0, null))
    return panels
}

// 角色脚本只操作显示副本。修改正文仍须通过消息 API。
export function createDisplay(rt: Tavern, helper: Helper, profiles: ReturnType<typeof createProfiles>, node: {id:string, render: typeof renderPanel}) {
    function formattedHtml(text: string, pages = extractTavernPages(text, '')) {
        const escape = (part: string) => part.replaceAll('&','&amp;').replaceAll('<','&lt;')
            .replaceAll('>','&gt;').replace(/\r?\n/g,'<br>')
        let html = '', offset = 0
        for (const page of pages) {
            html += escape(text.slice(offset, page.start)) + page.html
            offset = page.end
        }
        return html + escape(text.slice(offset))
    }
    function formatText(text: string, {message_id = 'last'}: {message_id?: number|'last'|'last_user'|'last_char'} = {}) {
        const rows = rt.state.messages
        let index = typeof message_id === 'number' ? message_id : rows.length - 1
        if (message_id === 'last_user' || message_id === 'last_char') {
            while (index >= 0 && !!rows[index].user !== (message_id === 'last_user')) index--
        }
        if (!rows[index]) throw RangeError('楼层不存在')
        const source = rows[index].user ? 'user_input' : 'ai_output'
        const formatted = profiles.api.formatAsTavernRegexedString(text, source, 'display', {depth:rows.length-index-1})
        return helper.api.substitudeMacros(formatted)
    }
    function formatAsDisplayedMessage(text: string, options?: Parameters<typeof formatText>[1]) {
        return formattedHtml(formatText(text, options))
    }
    const chat = () => typeof document === 'undefined' || rt.messageId != null ? null : document.getElementById('chat')
    function retrieveDisplayedMessage(index: number) {
        const jquery = (window as Window & {jQuery?: (node?: Element) => unknown}).jQuery
        if (!jquery) throw Error('读取显示消息需要 jQuery')
        return jquery(chat()?.querySelector('.mes[mesid="' + Number(index) + '"] .mes_text') ?? undefined)
    }
    function display(key:string, value:string|(string|null)[]|null) {
        const action = rt.action()
        action.renderNode = node.id
        ;(action.display ??= {})[key] = value
    }
    const rendered = new WeakMap<Element,string>()
    const controls = new WeakMap<Element, Map<number, HTMLElement>>()
    const controlIds = new WeakMap<Element, number>()
    const pending = new Set<() => void>()
    function publishFrame() {
        // 各楼层在宿主批量提交前独立运行，单个面板报错不会中断后续更新。
        for (const publish of pending) queueMicrotask(publish)
        pending.clear()
    }
    let nextControl = 0
    const fields = 'input:not([type]), input[type="text"], input[type="search"], select'
    if (rt.messageId == null) {
        rt.onInternal('__lwDisplayClick', (key, controlId, values) => {
            const item = Array.from(chat()?.children ?? []).find(el => el.getAttribute('data-key') === key)
            const elements = item && controls.get(item)
            const target = elements?.get(controlId)
            if (!elements || !target || !item?.contains(target)) return
            for (const [id, value] of Object.entries(values ?? {})) {
                const field = elements.get(Number(id))
                if (typeof value === 'string' && field?.matches(fields)) (field as HTMLInputElement).value = value
            }
            if (target.tagName === 'SELECT') target.dispatchEvent(new Event('change', {bubbles:true}))
            else if (target.matches(fields)) target.dispatchEvent(new KeyboardEvent('keydown', {key:'Enter', bubbles:true}))
            else target.click()
        })
    } else if (window.document) {
        function forward(target: Element) {
            const action = rt.action()
            action.displayClick = Number(target.getAttribute('data-lw-click'))
            // 点击时一并提交当前值，避免每次输入都跨 WebView 同步。
            for (const field of document.querySelectorAll<HTMLInputElement>('[data-lw-field]')) {
                ;(action.displayFields ??= {})[field.dataset.lwClick!] = field.value
            }
        }
        document.addEventListener('click', e => {
            const target = (e.target as Element)?.closest('[data-lw-click]')
            if (e.isTrusted && target && !target.hasAttribute('data-lw-field')) forward(target)
        }, true)
        document.addEventListener('change', e => {
            const target = e.target as Element
            if (e.isTrusted && target.matches('select[data-lw-field]')) forward(target)
        }, true)
        document.addEventListener('keydown', e => {
            const target = e.target as Element
            if (e.isTrusted && !e.isComposing && e.key === 'Enter' && target.matches('input[data-lw-field]')) forward(target)
        }, true)
    }
    function patchDisplay(html: string, original?: string | null) {
        const template = document.createElement('template')
        template.innerHTML = html
        // 只有与上游原样一致的子树保留事件绑定。普通节点追加的内容只允许静态标记。
        if (original != null) {
            const base = document.createElement('template')
            base.innerHTML = original
            const allowed = new Set('DIV SECTION MAIN ARTICLE DETAILS SUMMARY SPAN P BR B I EM STRONG SMALL UL OL LI TABLE THEAD TBODY TR TD TH H1 H2 H3 H4 BUTTON LABEL HR PRE CODE'.split(' '))
            function clean(parent: ParentNode, before?: ParentNode) {
                Array.from(parent.children).forEach((el, i) => {
                    const previous = before?.children[i]
                    if (previous?.isEqualNode(el)) return
                    if (el.namespaceURI !== 'http://www.w3.org/1999/xhtml' || !allowed.has(el.tagName)) {
                        el.replaceWith(document.createTextNode(el.textContent ?? ''))
                        return
                    }
                    for (const name of el.getAttributeNames()) {
                        if (!['class','title','open','disabled','colspan','rowspan'].includes(name)) el.removeAttribute(name)
                    }
                    clean(el, previous?.tagName === el.tagName ? previous : undefined)
                })
            }
            clean(template.content, base.content)
        }
        function patch(parent: Element, next: ParentNode, end: Element | null = null) {
            let i = 0
            for (const child of Array.from(next.childNodes)) {
                const old = parent.childNodes[i++]
                if (!old || old === end) parent.insertBefore(child, end)
                else if (old.nodeName !== child.nodeName) old.replaceWith(child)
                else if (old.isEqualNode(child)) continue
                else if (child instanceof Element && old instanceof Element) {
                    // 新控件不能继承同一位置上用户填过的值。
                    if (child.hasAttribute('data-lw-field') && child.getAttribute('data-lw-click') !== old.getAttribute('data-lw-click')) {
                        old.replaceWith(child)
                        continue
                    }
                    // 用户在消息页展开的详情不受后台刷新影响。
                    for (const name of new Set([...old.getAttributeNames(), ...child.getAttributeNames()])) {
                        if (name === 'open' && old.tagName === 'DETAILS') continue
                        const value = child.getAttribute(name)
                        if (value == null) old.removeAttribute(name)
                        else if (old.getAttribute(name) !== value) old.setAttribute(name, value)
                    }
                    patch(old, child)
                } else if (old.nodeValue !== child.nodeValue) old.nodeValue = child.nodeValue
            }
            while (parent.childNodes[i] && parent.childNodes[i] !== end) parent.childNodes[i].remove()
        }
        // 助手在面板后挂载的输入表单独立于角色脚本的显示副本。
        patch(document.body, template.content, document.querySelector('body > #send_form[hidden]'))
    }
    // 父页面与消息页是不同的 WebView，只同步脚本追加的样式。
    let watchingStyles = false
    function watchStyles() {
        watchingStyles = true
        const head = document.head
        const initial = new Set(head.querySelectorAll('style'))
        let previous = ''
        new MutationObserver(() => {
            const css = Array.from(head.querySelectorAll('style'))
                .filter(el => !initial.has(el)).map(el => el.textContent).join('\n')
            if (css === previous) return
            previous = css
            rt.action().renderNode = node.id
            rt.action().displayStyle = css
        }).observe(head, {childList:true, characterData:true, subtree:true})
    }
    let sheet: HTMLStyleElement | undefined
    function styleDisplay(css: string) {
        if (!css) {
            sheet?.remove()
            sheet = undefined
            return
        }
        if (!sheet) sheet = document.createElement('style')
        sheet.textContent = css
        if (!sheet.isConnected) document.head.appendChild(sheet)
    }
    function sync(refresh?:number) {
        const root = chat()
        if (!root) return
        if (!watchingStyles) watchStyles()
        if (!root.hasAttribute('data-messages')) return
        const rows = rt.state.messages
        while (root.children.length > rows.length) root.lastElementChild!.remove()
        rows.forEach((row, i) => {
            const key = row.key
            if (!key) return
            const old = root.children[i]
            const text = row.display ?? row.text
            if (old?.getAttribute('data-key') === key) {
                if (rendered.get(old) === text && refresh !== i) return
                display(key, null)
            }
            const item = document.createElement('div')
            rendered.set(item, text)
            item.hidden = true
            item.className = 'mes'
            item.dataset.key = key
            item.setAttribute('mesid', String(i))
            item.setAttribute('is_user', String(!!row.user))
            item.setAttribute('ch_name', row.name)
            item.setAttribute('swipeid', String(row.swipe_id ?? 0))
            const body = document.createElement('div')
            body.className = 'mes_text'
            // 镜像只承载静态控件。带脚本的页面继续由独立网页执行。
            const source = row.display ?? formatText(row.text, {message_id:i})
            const pages = extractTavernPages(source, '')
            const isolated = new Map<number, string>()
            let before = '', offset = 0
            for (const [index, page] of pages.entries()) {
                if (!/<(?:!doctype|html|head|body|script|iframe|object|embed|link|meta|base|style|svg|form)\b/i.test(page.html)) continue
                isolated.set(index, source.slice(page.start, page.end))
                before += source.slice(offset, page.start) + '<!--lw-page:' + index + '-->'
                offset = page.end
            }
            before += source.slice(offset)
            const original = isolated.size ? extractTavernPages(before, '') : pages
            const template = document.createElement('template')
            template.innerHTML = formattedHtml(before, original)
            const fragment = template.content
            const interactive = fragment.querySelector('script,iframe,object,embed,link,meta,base,style,svg,form')
            if (interactive || (isolated.size && !original.length)) body.textContent = row.text
            else {
                for (const el of fragment.querySelectorAll('*')) {
                    for (const attr of el.getAttributeNames()) {
                        if (/^(on|src|href|action|formaction|autofocus)/i.test(attr)) el.removeAttribute(attr)
                    }
                }
                body.appendChild(fragment)
            }
            item.appendChild(body)
            if (old) old.replaceWith(item)
            else root.appendChild(item)
            let previous: string | undefined
            function publish() {
                if (item.parentElement !== root) return
                const copy = body.cloneNode(true) as HTMLElement
                // cloneNode 不保留 onclick。按原节点记录可交互项，列表和卡片也能回到脚本处理。
                const targets = new Map<number, HTMLElement>()
                const clones = copy.querySelectorAll('*')
                body.querySelectorAll<HTMLElement>('*').forEach((el, i) => {
                    if (el instanceof HTMLOptionElement) clones[i].toggleAttribute('selected', el.selected)
                    const field = el.matches(fields)
                    if (!field && !el.onclick && !el.matches('button, [role="button"]')) return
                    if (field) clones[i].setAttribute('data-lw-field', '')
                    // 点击跨 WebView 到达时列表可能已重排，不能复用旧位置。
                    const id = controlIds.get(el) ?? nextControl++
                    controlIds.set(el, id)
                    clones[i].setAttribute('data-lw-click', String(id))
                    targets.set(id, el)
                })
                controls.set(item, targets)
                const content = Array.from(copy.childNodes, node => node.nodeName === 'BR' ? '\n' :
                    node instanceof Element ? node.outerHTML : node.textContent ?? '').join('')
                if (content === previous) return
                previous = content
                display(item.dataset.key!, node.render(before, {original, after:content, isolated}))
            }
            new MutationObserver(() => {
                if (!pending.size) requestAnimationFrame(publishFrame)
                pending.add(publish)
            }).observe(body, {childList:true, characterData:true, attributes:true, subtree:true})
        })
    }
    async function refreshOneMessage(index:number) {
        const key = rt.state.messages[index]?.key
        if (!key || !chat()) return
        sync(index)
        display(key, null)
    }
    return {sync, patchDisplay, styleDisplay, api:{formatAsDisplayedMessage, retrieveDisplayedMessage, refreshOneMessage}}
}
