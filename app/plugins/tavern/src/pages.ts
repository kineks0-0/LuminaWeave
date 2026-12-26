type Page = {start: number, end: number, html: string, helper: string}

// start、end 与宿主一样使用 UTF-16 偏移，end 不包含在网页内。
export function extractTavernPages(text: string, helper: string) {
    const found: Page[] = []
    // 状态栏占位符可能紧跟正文，替换后的围栏不一定在行首。
    const fence = /(?:^[ \t]*)?(?:\\?`){3}([^\s`<]*)(?:[ \t]+|\r?\n|(?=<|\\<))([\s\S]*?)(?:\\?`){3}[ \t]*$/gm
    const block = /(?:<!doctype\s+html[^>]*>\s*)?<(\/?)(html|head|body|style|div|section|main|article|details|table|form|button|canvas|script)\b[^>]*>/gi

    const scriptEnd = /<\/script\s*>/gi
    const styleEnd = /<\/style\s*>/gi

    function add(start: number, end: number, html: string) {
        // 只还原标签起始位置，脚本和样式内容按原样保留。
        html = html.replace(/\\?(<(script|style)\b[^>]*>[\s\S]*?)\\?(<\/\2\s*>)|\\(<(?=\/?[a-z]|!doctype\b|!--))/gi, "$1$3$4")
        found.push({start, end, html, helper})
    }

    function raw(from: number, until: number) {
        const part = text.slice(from, until)
        if (/(?:\\?`){3}/.test(part)) return
        // 连续的样式、内容和脚本共用一页，只在最外层闭合后识别页面间的叙述。
        let start = 0, end = 0, depth = 0, root: string | undefined
        function emit() {
            if (end > start) add(from + start, from + end, part.slice(start, end))
        }
        block.lastIndex = 0
        let tag
        while ((tag = block.exec(part))) {
            const name = tag[2].toLowerCase()
            if (!depth) {
                if (tag[1]) continue
                if (!end || part.slice(end, tag.index).trim()) {
                    emit()
                    start = tag.index
                }
                root = name
            }
            // 脚本模板和 CSS 字符串里的 HTML 不参与外层标签配对。
            if (!tag[1] && (name === 'script' || name === 'style')) {
                const close = name === 'script' ? scriptEnd : styleEnd
                close.lastIndex = block.lastIndex
                if (!close.exec(part)) break
                block.lastIndex = close.lastIndex
                if (!depth) end = block.lastIndex
                continue
            }
            if (name !== root) continue
            depth += tag[1] ? -1 : 1
            if (!depth) end = block.lastIndex
        }
        emit()
    }

    let from = 0, match
    while ((match = fence.exec(text))) {
        raw(from, match.index)
        from = fence.lastIndex
        const language = match[1].toLowerCase()
        const html = match[2].trim()
        block.lastIndex = 0
        if (language === "html" ? /<[^>]+>/.test(html) : !language && block.test(html)) {
            add(match.index, from, html)
        }
    }
    raw(from, text.length)
    return found
}
