import { extractTavernPages } from './pages'
import type { Tavern, Helper } from './contract'
import type { createProfiles } from './profiles'

// 静态面板内的变化不改变正文分段，不需要宿主重新识别和加载整条消息。
export function renderPanel(before: string, context: {original?: ReturnType<typeof extractTavernPages>, after?: string}) {
    const {original, after} = context
    if (!original || after == null) return null
    if (!original.length) return after
    const pages = extractTavernPages(after, '')
    if (pages.length !== original.length) return after
    let a = 0, b = 0
    for (const [i, page] of pages.entries()) {
        if (before.slice(a, original[i].start) !== after.slice(b, page.start)) return after
        a = original[i].end
        b = page.end
    }
    return before.slice(a) === after.slice(b) ? pages.map(page => page.html) : after
}

// 角色脚本只操作显示副本。修改正文仍须通过消息 API。
export function createDisplay(rt: Tavern, helper: Helper, profiles: ReturnType<typeof createProfiles>, node: {id:string, render: typeof renderPanel}) {
    function formattedHtml(text: string) {
        const escape = (part: string) => part.replaceAll('&','&amp;').replaceAll('<','&lt;')
            .replaceAll('>','&gt;').replace(/\r?\n/g,'<br>')
        let html = '', offset = 0
        for (const page of extractTavernPages(text, '')) {
            html += escape(text.slice(offset, page.start)) + page.html
            offset = page.end
        }
        return html + escape(text.slice(offset))
    }
    function formatAsDisplayedMessage(text: string, {message_id = 'last'}: {message_id?: number|'last'|'last_user'|'last_char'} = {}) {
        const rows = rt.state.messages
        let index = typeof message_id === 'number' ? message_id : rows.length - 1
        if (message_id === 'last_user' || message_id === 'last_char') {
            while (index >= 0 && !!rows[index].user !== (message_id === 'last_user')) index--
        }
        if (!rows[index]) throw RangeError('楼层不存在')
        const source = rows[index].user ? 'user_input' : 'ai_output'
        const formatted = profiles.api.formatAsTavernRegexedString(text, source, 'display', {depth:rows.length-index-1})
        return formattedHtml(helper.api.substitudeMacros(formatted))
    }
    const chat = () => typeof document === 'undefined' || rt.messageId != null ? null : document.getElementById('chat')
    function retrieveDisplayedMessage(index: number) {
        const jquery = (window as Window & {jQuery?: (node?: Element) => unknown}).jQuery
        if (!jquery) throw Error('读取显示消息需要 jQuery')
        return jquery(chat()?.querySelector('.mes[mesid="' + Number(index) + '"] .mes_text') ?? undefined)
    }
    function display(key:string, value:string|string[]|null) {
        const action = rt.action()
        action.renderNode = node.id
        ;(action.display ??= {})[key] = value
    }
    const rendered = new WeakMap<Element,string>()
    const controls = 'button, [role="button"]'
    if (rt.messageId == null) {
        rt.onInternal('__lwDisplayClick', (key, index) => {
            const item = Array.from(chat()?.children ?? []).find(el => el.getAttribute('data-key') === key)
            item?.querySelectorAll<HTMLElement>(controls)[index]?.click()
        })
    } else if (window.document) {
        document.addEventListener('click', e => {
            const button = (e.target as Element)?.closest('[data-lw-click]')
            if (button && e.isTrusted) rt.action().displayClick = Number(button.getAttribute('data-lw-click'))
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
            const template = document.createElement('template')
            template.innerHTML = row.display == null ? formatAsDisplayedMessage(row.text,{message_id:i}) : formattedHtml(row.display)
            const fragment = template.content
            const interactive = fragment.querySelector('script,iframe,object,embed,link,meta,base,style,svg,form')
            if (interactive) body.textContent = row.text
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
            let original: ReturnType<typeof extractTavernPages> | undefined
            let queued = false, previous: string | undefined
            function publish() {
                queued = false
                if (item.parentElement !== root) return
                const copy = body.cloneNode(true) as HTMLElement
                copy.querySelectorAll(controls).forEach((button, index) => button.setAttribute('data-lw-click', String(index)))
                const content = Array.from(copy.childNodes, node => node.nodeName === 'BR' ? '\n' :
                    node instanceof Element ? node.outerHTML : node.textContent ?? '').join('')
                if (content === previous) return
                previous = content
                original ??= extractTavernPages(text, '')
                display(item.dataset.key!, node.render(text, {original, after:content}))
            }
            new MutationObserver(() => {
                if (queued) return
                queued = true
                requestAnimationFrame(publish)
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
