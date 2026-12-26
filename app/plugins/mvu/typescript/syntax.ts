//! MagVarUpdate d8c59bf · structured_update.ts, update_variables.ts
//! Copyright (c) 2025 MagicalAstrogy & StageDog. MIT, see MagVarUpdate-LICENSE.txt.
declare global { var MvuSyntax: ReturnType<typeof createSyntax> }

declare const jsyaml: {JSON_SCHEMA: {extend(config: object): unknown}, types: {merge: unknown}, load(text: string, options: object): unknown}
declare const JSON5: {parse(text: string): unknown}
declare const JSONRepair: {jsonrepair(text: string): string}

type Span = {start: number, end: number}
type Token = Span & {name: 'patch' | 'update', closing: boolean}
type Block = Span & {contentStart: number, contentEnd: number, closed: boolean, discarded?: boolean}
type Patch = {op: string, path?: string, to?: string, from?: string, value?: unknown}
export type Command = {type: string, args: string[], full_match: string, reason: string}
type Stat = Record<string, unknown>
type Initial = {initvars?: string[], initvarIds?: number[], opening?: string, user?: string, character?: string, variables?: Stat}

function createSyntax() {
    const INCOMPLETE_PATCH_MARKER = '<!-- mvu:discard-incomplete-json-patch -->';
    function scanUpdateMarkup(input: string) {
        // 通过等长空格屏蔽数据而不删除字符，让两个扫描视图与原文共用切片偏移。
        const structural = input.split('');
        const visible = input.split('');
        const tokens: Token[] = [];
        const ignored: string[] = [];
        let mode: 'json' | 'yaml' | undefined;
        let pendingData = true;
        let quote = '';
        let escaped = false;
        let blockComment = false;
        let scalarIndent: number | undefined;
        let lineStart = 0;
        let markupDepth = 0;
        const hasExplicitUpdate = /<(?:updatevariable|variableupdate|update)\b[^>]*>/i.test(input);
        const mask = (start: number, end: number, hide = false) => {
            for (let i = start; i < end; i++) {
                if (input[i] !== '\n' && input[i] !== '\r') {
                    structural[i] = ' ';
                    if (hide) visible[i] = ' ';
                }
            }
        };
        for (let i = 0; i < input.length; i++) {
            const char = input[i];
            if (i === lineStart && pendingData && !ignored.length) {
                const first = input.slice(i).trimStart();
                if (first.startsWith('[') || first.startsWith('{') || /^(?:\/\/|\/\*|_\.)/.test(first))
                    mode = 'json';
                else if (/^(?:-(?:\s|$)|#|[\w]+\s*:)/.test(first)) mode = 'yaml';
            }
            if (i === lineStart && mode === 'yaml' && !quote && !ignored.length) {
                const lineEnd = input.indexOf('\n', i) < 0 ? input.length : input.indexOf('\n', i);
                const line = input.slice(i, lineEnd).replace(/\r$/, '');
                const indent = line.match(/^\s*/)?.[0].length ?? 0;
                // YAML 块标量内的标签属于文本，直到缩进退回标量声明所在层级才恢复标签识别。
                if (scalarIndent !== undefined) {
                    if (!line.trim() || indent > scalarIndent) {
                        mask(i, lineEnd);
                        i = lineEnd;
                        lineStart = lineEnd + 1;
                        continue;
                    }
                    scalarIndent = undefined;
                }
                if (/^\s*(?:-\s+)?[^#\r\n]*:\s*[|>](?:[+-]?[1-9]?|[1-9][+-]?)\s*(?:#.*)?$/.test(line)) {
                    scalarIndent = indent + (line.trimStart().startsWith('- ') ? 2 : 0);
                    pendingData = false;
                    mask(i, lineEnd);
                    i = lineEnd;
                    lineStart = lineEnd + 1;
                    continue;
                }
            }
            if (char === '\n') lineStart = i + 1;
            // 用栈跟踪嵌套思考标签；其中的补丁示例不能成为实际更新块。
            if (ignored.length) {
                const tag = input
                    .slice(i)
                    .match(/^<(\/?)\s*(think|thinking|reasoning|analysis|analyze)\b[^>]*>/i);
                if (tag) {
                    const name = tag[2].toLowerCase();
                    if (tag[1]) {
                        // 闭合到最近的同名标签，同时结束内部未闭合的思考标签。
                        const opening = ignored.lastIndexOf(name);
                        if (opening >= 0) ignored.length = opening;
                    } else ignored.push(name);
                    mask(i, i + tag[0].length, true);
                    i += tag[0].length - 1;
                    if (!ignored.length) pendingData = true;
                } else mask(i, i + 1, true);
                continue;
            }
            // 字符串中的闭合标签不能截断补丁，同时兼容 JSON 转义和 YAML 单引号双写。
            if (quote) {
                mask(i, i + 1);
                if (escaped) escaped = false;
                else if (char === '\\' && (mode !== 'yaml' || quote === '"')) escaped = true;
                else if (char === quote) {
                    if (mode === 'yaml' && quote === "'" && input[i + 1] === "'") {
                        mask(i + 1, i + 2);
                        i++;
                    } else quote = '';
                }
                continue;
            }
            if (blockComment) {
                mask(i, i + 1);
                if (char === '*' && input[i + 1] === '/') {
                    mask(i + 1, i + 2);
                    i++;
                    blockComment = false;
                }
                continue;
            }
            if (char === '<') {
                const tag = input
                    .slice(i)
                    .match(
                        /^<(\/?)\s*(updatevariable|variableupdate|update|json_?patch|think|thinking|reasoning|analysis|analyze)\b[^>]*>/i
                    );
                if (tag) {
                    const name = tag[2].toLowerCase();
                    if (/^(think|thinking|reasoning|analysis|analyze)$/.test(name)) {
                        if (!tag[1]) ignored.push(name);
                        mask(i, i + tag[0].length, true);
                    } else {
                        markupDepth = Math.max(0, markupDepth + (tag[1] ? -1 : 1));
                        tokens.push({
                            name: /^json/.test(name) ? 'patch' : 'update',
                            closing: !!tag[1],
                            start: i,
                            end: i + tag[0].length,
                        });
                        mode = undefined;
                        scalarIndent = undefined;
                        pendingData = !tag[1];
                    }
                    i += tag[0].length - 1;
                    continue;
                }
            }
            if (pendingData && !/\s/.test(char)) {
                if (input.startsWith('```', i)) {
                    const end = input.indexOf('\n', i);
                    if (end >= 0) {
                        i = end;
                        lineStart = end + 1;
                        continue;
                    }
                }
                mode =
                    char === '[' || char === '{' || input.startsWith('_.', i)
                        ? 'json'
                        : /^-(?:\s|$)/.test(input.slice(i, i + 2)) || /^[\w]+\s*:/.test(input.slice(i))
                          ? 'yaml'
                          : mode;
                pendingData = false;
            }
            // 有显式更新块时，块外单词中的撇号不是字符串起点，不能吞掉后面的块。
            // 块内的数据字符串及没有更新包装的输入仍沿用原有规则。
            const proseApostrophe =
                hasExplicitUpdate &&
                markupDepth === 0 &&
                char === "'" &&
                /[\p{L}\p{N}]/u.test(input[i - 1] ?? '');
            if (mode && (char === '"' || char === "'") && !proseApostrophe) {
                quote = char;
                mask(i, i + 1);
            } else if (mode === 'json' && input.startsWith('/*', i)) {
                blockComment = true;
                mask(i, i + 2);
                i++;
            } else if (
                (mode === 'json' && input.startsWith('//', i)) ||
                (mode === 'yaml' && char === '#' && (i === lineStart || /\s/.test(input[i - 1])))
            ) {
                let end = input.indexOf('\n', i);
                if (end < 0) end = input.length;
                // 旧命令常在行尾注释后直接闭合更新块。
                if (mode === 'json' && markupDepth && tokens.at(-1)?.name === 'update') {
                    const close = input.slice(i, end).search(/<\/\s*(?:updatevariable|variableupdate|update)\b[^>]*>/i);
                    if (close >= 0) end = i + close;
                }
                mask(i, end);
                i = end - 1;
            } else if (mode === 'yaml' && char === ':' && /\s/.test(input[i + 1] ?? '')) {
                const rest = input.slice(i + 1).match(/^[ \t]+([^\s"'[{|>#\r\n][^\r\n]*)/);
                if (rest) {
                    // YAML 普通标量允许包含类 XML 文本，冒号后的值不能误识别为结构标签。
                    mask(i + 1, i + 1 + rest[0].length);
                    i += rest[0].length;
                }
            }
        }
        return {
            structural: structural.join(''),
            visible: visible.join(''),
            tokens,
        };
    }
    function ranges(input: string, tokens: Token[], kind: Token['name']) {
        const stack: {start: number, contentStart: number}[] = [];
        const blocks: Block[] = [];
        for (const token of tokens) {
            if (token.name !== kind) continue;
            if (!token.closing) stack.push({ start: token.start, contentStart: token.end });
            else {
                const opening = stack.pop();
                if (opening) {
                    blocks.push({
                        ...opening,
                        contentEnd: token.start,
                        end: token.end,
                        closed: true,
                        ...(kind === 'patch' && input.startsWith(INCOMPLETE_PATCH_MARKER, token.end)
                            ? { discarded: true }
                            : {}),
                    });
                }
            }
        }
        // 保留未闭合块供调用方决定兼容或拒绝，避免扫描阶段默默丢失截断回复。
        for (const opening of stack)
            blocks.push({ ...opening, contentEnd: input.length, end: input.length, closed: false });
        return blocks.sort((a, b) => a.start - b.start);
    }

    const yamlSchema = jsyaml.JSON_SCHEMA.extend({implicit: [jsyaml.types.merge]});
    function parseData(source: string): unknown {
        const raw = source.replace(/^\s*```(?:json5?|ya?ml)?[ \t]*\r?\n|\s*```\s*$/gi, '');
        const text = raw.trim();
        const yaml = () => jsyaml.load(raw, {schema: yamlSchema});
        if (!/^[\[{]/.test(text)) return yaml();
        try { return JSON.parse(text); } catch (_) {}
        try { return JSON5.parse(text); } catch (_) {}
        try { return JSON.parse(JSONRepair.jsonrepair(text)); } catch (_) {}
        return yaml();
    }

    // 只读取命令参数，不执行模型返回的代码。
    function legacy(input: string, structural: string) {
        const calls = /_\.(set|add|assign|insert|remove|delete|unset)\(/g;
        const result: (Command & Span)[] = [];
        let match;
        while ((match = calls.exec(structural))) {
            const args = [];
            let start = calls.lastIndex, depth = 0, end = start;
            for (; end < structural.length; end++) {
                const c = structural[end];
                if (depth === 0 && (c === ',' || c === ')')) {
                    args.push(input.slice(start, end).trim());
                    start = end + 1;
                    if (c === ')') break;
                } else if ('([{'.includes(c)) depth++;
                else if (')]}'.includes(c)) depth--;
            }
            if (structural[end + 1] !== ';') continue;
            let tail = end + 2;
            const note = /^[ \t]*\/\/([^\r\n]*?)(?=<\/\s*(?:updatevariable|variableupdate|update)\b|[\r\n]|$)/i.exec(input.slice(tail));
            if (note) tail += note[0].length;
            const aliases: Record<string,string> = {assign: 'insert', unset: 'delete', remove: 'delete'};
            result.push({start: match.index, end: tail, type: aliases[match[1]] || match[1],
                args, full_match: input.slice(match.index, tail), reason: note ? note[1].trim() : ''});
            calls.lastIndex = tail;
        }
        return result;
    }

    function outside(text: string, spans: Span[]) {
        const chars = text.split('');
        for (const span of spans) chars.fill(' ', span.start, span.end);
        return chars.join('');
    }

    function blocks(text: string) {
        if (!text || !/(?:<\s*(?:update(?:variable)?|variableupdate|json_?patch)\b|_\.\w+\s*\()/i.test(text)) return [];
        const {tokens, structural} = scanUpdateMarkup(text);
        const updates = ranges(text, tokens, 'update');
        const patches = ranges(text, tokens, 'patch');
        const spans: Span[] = [];
        for (const u of updates) {
            if (u.closed && (!spans.length || u.start >= spans[spans.length - 1].end)) spans.push(u);
        }
        for (const p of patches) {
            if (p.closed && !p.discarded && !updates.some(u => u.closed && u.start <= p.start && p.end <= u.end)) spans.push(p);
        }
        const masked = outside(structural, [...updates.filter(u => u.closed), ...patches]);
        spans.push(...legacy(text, masked));
        return spans.sort((a, b) => a.start - b.start).map(s => text.slice(s.start, s.end));
    }

    function patchCommand(op: Patch): Command | undefined {
        const path = op.path ?? op.to;
        if (typeof path !== 'string') throw Error('缺少补丁路径');
        const parts = (p: string) => p === '' ? [] : p.replace(/^\//, '').split('/').map(k => k.replace(/~1/g, '/').replace(/~0/g, '~'));
        const encode = (keys: string[]) => keys.map(key => '[' + JSON.stringify(key) + ']').join('');
        const keys = parts(path);
        const type = {replace:'set', delta:'add', add:'insert', insert:'insert', remove:'delete', move:'move'}[op.op];
        if (typeof type !== 'string') return;
        if (['set','add','insert'].includes(type) && !('value' in op)) throw Error('无效补丁');
        const args = [encode(keys)];
        if (type === 'insert' && keys.length) {
            const key = keys.pop()!;
            args[0] = encode(keys);
            args.push(/^\d+$/.test(key) ? key : JSON.stringify(key));
        }
        if (type === 'move') args.unshift(encode(parts(op.from!)));
        else if (type !== 'delete') args.push(JSON.stringify(op.value));
        return {type, args, full_match: JSON.stringify(op), reason: 'json_patch'};
    }

    function parse(text: string) {
        const {tokens, structural, visible} = scanUpdateMarkup(text);
        const patches = ranges(text, tokens, 'patch');
        const commands: (Command & {start: number, end?: number})[] = legacy(text, outside(structural, patches));
        let empty = false, invalid = false;
        for (const patch of patches) {
            if (!patch.closed || patch.discarded) { invalid = true; continue; }
            try {
                const ops = parseData(visible.slice(patch.contentStart, patch.contentEnd));
                if (!Array.isArray(ops) || !ops.every(op => typeof op?.op === 'string' &&
                    (typeof op.path === 'string' || op.op === 'move' && typeof op.to === 'string'))) throw Error('JSONPatch');
                if (!ops.length) empty = true;
                // 路径缺失会让整个补丁无效，参数错误只影响对应命令。
                for (const op of ops) {
                    try {
                        const cmd = patchCommand(op);
                        if (cmd) commands.push({start: patch.start, ...cmd});
                    } catch (_) { invalid = true; }
                }
            } catch (_) { invalid = true; }
        }
        commands.sort((a, b) => a.start - b.start);
        const valid: Command[] = [];
        for (const {start, end, ...cmd} of commands) {
            if (cmd.reason !== 'json_patch' && (cmd.args.length < (cmd.type === 'delete' ? 1 : 2) ||
                cmd.type === 'add' && cmd.args.length !== 2 || cmd.args.includes(''))) {
                invalid = true;
                continue;
            }
            valid.push(cmd);
        }
        return {commands: valid, empty, invalid};
    }

    function initial({initvars = [], initvarIds = [], opening = '', user, character, variables = {}}: Initial) {
        const merge = (target: Stat, value: object): Stat => {
            for (const [name, item] of Object.entries(value)) {
                if (name === '__proto__' || name === 'constructor' || name === 'prototype') continue;
                if (item && typeof item === 'object' && !Array.isArray(item)) {
                    const old = target[name];
                    target[name] = merge(old && typeof old === 'object' && !Array.isArray(old) ? old as Stat : {}, item);
                } else target[name] = item;
            }
            return target;
        };
        const applied: string[] = [], books = new Map<number, Stat>();
        function read(text: string) {
            const raw = /<initvar\b[^>]*>([\s\S]*?)<\/initvar>/i.exec(text)?.[1] ?? text;
            try {
                const expanded = raw.replace(/\{\{(user|char|getvar::([^{}]+))\}\}|<(user|char)>/gi,
                    (match, a, key, b, offset) => {
                        const value = key ? variables[key.trim()] : (a || b).toLowerCase() === 'user' ? user : character;
                        if (value == null) return key ? '' : match;
                        return raw[offset - 1] === '"' ? JSON.stringify(String(value)).slice(1, -1) : String(value);
                    });
                const value = parseData(expanded);
                if (value && typeof value === 'object' && !Array.isArray(value)) return value;
            } catch (_) { return; }
        }
        let stat: Stat | undefined;
        const visible = /<initvar\b/i.test(opening) ? scanUpdateMarkup(opening).visible : '';
        for (const match of visible.matchAll(/<initvar\b[^>]*>[\s\S]*?<\/initvar>/gi)) {
            const text = opening.slice(match.index, match.index + match[0].length);
            const item = read(match[0]);
            if (item) {
                stat = merge(stat || {}, item);
                applied.push(text);
            }
        }
        for (const [i, text] of initvars.entries()) {
            const id = initvarIds[i] ?? 0;
            if (id === 0 && applied.length) continue;
            const item = read(text);
            if (item) books.set(id, merge(books.get(id) || {}, item));
        }
        // 同一世界书内后项覆盖，数组整体替换。不同世界书保留先加载的顶层变量。
        for (const book of books.values()) stat = {...book, ...stat};
        const schema = stat && MvuOperations.reconcile(stat);
        return {stat, schema, applied};
    }

    function payload(text: string) {
        const {tokens, visible} = scanUpdateMarkup(text);
        const patches = ranges(text, tokens, 'patch').filter(p => p.closed && !p.discarded);
        if (!patches.length) return parseData(visible);
        return patches.flatMap(p => {
            const values = parseData(visible.slice(p.contentStart, p.contentEnd));
            if (!Array.isArray(values)) throw Error('JSONPatch');
            return values;
        });
    }

    return {blocks, parse, parseData, initial, payload};
}

globalThis.MvuSyntax = createSyntax()
