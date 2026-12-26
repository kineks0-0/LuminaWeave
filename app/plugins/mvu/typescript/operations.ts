//! MagVarUpdate d8c59bf · schema.ts, update_variables.ts
//! Copyright (c) 2025 MagicalAstrogy & StageDog. MIT, see MagVarUpdate-LICENSE.txt.
declare global { var MvuOperations: ReturnType<typeof createOperations> }

import type { Command } from './syntax'

type Stat = Record<string, unknown>
export type Schema = {
    type: string, required?: boolean, extensible?: boolean, recursiveExtensible?: boolean, template?: unknown,
    properties?: Record<string, Schema>, elementType?: Schema, strictSet?: boolean, strictTemplate?: boolean,
    concatTemplateArray?: boolean
}
type Meta = Pick<Schema, 'extensible' | 'recursiveExtensible' | 'template'> & {required?: string[]}
type Input = {stat: Stat, schema?: Schema, blocks: string[], strict?: boolean}
type MathNode = {
    isSymbolNode?: boolean, isAccessorNode?: boolean, isAssignmentNode?: boolean, isFunctionAssignmentNode?: boolean,
    isFunctionNode?: boolean, name: string, object: MathNode, fn: MathNode, index: {dimensions: {isConstantNode: boolean, value: string}[]}
}
declare function loadMvuMath(): {
    parse(text: string): {filter(fn: (node: MathNode) => boolean): MathNode[], compile(): {evaluate(scope: object): number | object}}
    isComplex(value: unknown): boolean, isMatrix(value: unknown): boolean
}

function createOperations() {
    const _ = globalThis._;
    const marker = '$__META_EXTENSIBLE__$';
    const arrayMeta = (item: {$arrayMeta?: boolean, $meta?: Meta}) => item?.$arrayMeta === true && item.$meta;

    function generateSchema(value: unknown, old?: Schema, recursive = false): Schema {
        if (Array.isArray(value)) {
            const meta = value.find(arrayMeta)?.$meta;
            const first = value.find(item => item !== marker && !arrayMeta(item));
            const inherited = recursive || !!old?.recursiveExtensible;
            return {
                type: 'array',
                extensible: recursive || value.includes(marker) || (meta?.extensible ?? old?.extensible ?? false),
                recursiveExtensible: inherited,
                template: meta?.template ?? old?.template,
                elementType: generateSchema(first, old?.elementType, inherited)
            };
        }
        if (!_.isPlainObject(value)) return {type: value == null ? 'any' : typeof value};
        const meta = (value as Stat).$meta as Meta | undefined;
        const inherited = recursive || !!old?.recursiveExtensible || !!meta?.recursiveExtensible;
        const extensible = recursive || !!old?.extensible || !!meta?.extensible || !!meta?.recursiveExtensible;
        const properties: Record<string, Schema> = {};
        for (const [key, item] of Object.entries(value as Stat)) {
            if (key === '$meta') continue;
            const previous = old?.properties?.[key];
            const child = generateSchema(item, previous, extensible && inherited);
            child.required = previous?.required ?? (!extensible || !!meta?.required?.includes(key));
            properties[key] = child;
        }
        return {type: 'object', properties, extensible, recursiveExtensible: inherited,
            template: meta?.template ?? old?.template};
    }

    function clean(value: unknown) {
        if (Array.isArray(value)) {
            _.remove(value, item => item === marker || arrayMeta(item));
            value.forEach(clean);
        } else if (_.isPlainObject(value)) {
            delete (value as Stat).$meta;
            Object.values(value as Stat).forEach(clean);
        }
    }

    function reconcile(stat: Stat, previous?: Schema) {
        const schema = generateSchema(stat, previous);
        for (const key of ['strictSet', 'strictTemplate', 'concatTemplateArray'] as const) {
            schema[key] = (stat.$meta as Schema | undefined)?.[key] ?? previous?.[key];
        }
        clean(stat);
        return schema;
    }

    function schemaAt(schema: Schema | undefined, keys: string[]) {
        for (const key of keys) {
            schema = /^\d+$/.test(key) ? schema?.elementType : schema?.properties?.[key];
        }
        return schema;
    }

    function applyTemplate(value: unknown, template: unknown, schema: Schema) {
        if (!template) return value;
        if (_.isPlainObject(value)) return Array.isArray(template) ? value : _.merge({}, template, value);
        if (!Array.isArray(template) || (!Array.isArray(value) && schema.strictTemplate)) return value;
        const items = Array.isArray(value) ? value : [value];
        return schema.concatTemplateArray === false ? _.merge([], template, items) : items.concat(template);
    }

    // 只向表达式开放原版可复用的数学函数。首次遇到算式才初始化 math.js。
    let math: ReturnType<typeof loadMvuMath>, scope: Record<string, object>;
    function calculate(text: string) {
        if (!math) {
            math = loadMvuMath();
            const pure = 'abs acos acosh asin asinh atan atan2 atanh ceil cos cosh cube e exp expm1 floor gcd hypot lcm log log10 log1p log2 max mean median min mod nthRoot pi pow prod round sign sin sinh sqrt square std sum tan tanh tau variance';
            scope = {Math: _.pick(Math, Object.getOwnPropertyNames(Math)), math: _.pick(math, pure.split(' '))};
        }
        const expression = math.parse(text);
        const allowed = (node: MathNode) => {
            if (!node.isAccessorNode || !node.object.isSymbolNode || node.index.dimensions.length !== 1) return false;
            const name = node.object.name, key = node.index.dimensions[0];
            return Object.hasOwn(scope, name) && key.isConstantNode && Object.hasOwn(scope[name], key.value);
        };
        const unsafe = expression.filter(node => {
            if (node.isAssignmentNode || node.isFunctionAssignmentNode) return true;
            if (node.isAccessorNode) return !allowed(node);
            if (!node.isFunctionNode) return false;
            return node.fn.isSymbolNode ? !Object.hasOwn(scope.math, node.fn.name) : !allowed(node.fn);
        });
        if (unsafe.length) return;
        const result = expression.compile().evaluate(scope);
        if (math.isComplex(result) || math.isMatrix(result)) return result.toString();
        if (typeof result === "number" && Number.isFinite(result)) return Number(result.toPrecision(12));
    }

    function literal(raw: unknown, zod = false): unknown {
        if (typeof raw !== 'string') return raw;
        const text = raw.trim();
        if (text === 'undefined') return undefined;
        try { return JSON.parse(text); } catch (_) {}
        if (!zod && !/^['"\[{]/.test(text)) {
            try {
                const result = calculate(text);
                if (result !== undefined) return result;
            } catch (_) {}
        }
        try { return MvuSyntax.parseData(text); } catch (_) { return unquote(text); }
    }

    const unquote = (text: unknown) => String(text).replace(/^[\\"'\x60 ]*(.*?)[\\"'\x60 ]*$/, '$1');
    function pathFix(path: string) {
        return unquote(path).replace(/\[([^\]]*)\]/g, (_, raw) => {
            const token = raw.trim(), key = token.replace(/^(["'])(.*)\1$/, '$2');
            return '[' + (/\s/.test(key) || (key !== token && /^\d+$/.test(key)) ? JSON.stringify(key) : key) + ']';
        }).replace(/(^|\.)(["'])([^"']*)\2(?=\.|\[|$)/g, (_, prefix, quote, name) =>
            /[\s.[\]]/.test(name) ? '[' + JSON.stringify(name) + ']' : prefix + name);
    }

    function check(condition: unknown): asserts condition {
        if (!condition) throw Error('变量更新未通过校验');
    }
    function safeKey(key: unknown) {
        check(!['constructor', 'prototype', '__proto__'].includes(String(key)));
    }
    const isPair = (value: unknown): value is [unknown, string] => Array.isArray(value) && value.length === 2 && typeof value[1] === 'string';

    // 返回单条命令的事件参数。下一条命令要能读取监听器对 stat_data 的修改。
    function apply(data: {stat_data: Stat, schema?: Schema}, cmd: Command): [string, unknown, unknown] | [] | null {
        const {type, args} = cmd;
        if (type === 'move') return null;
        const path = cmd.reason === 'json_patch' ? args[0] : pathFix(args[0]);
        const keys = _.toPath(path);
        keys.forEach(safeKey);
        const stat = data.stat_data, schema = data.schema ??= reconcile(stat);
        const current = path ? _.get(stat, path) : stat;
        check(current !== undefined);
        let old = _.cloneDeep(current);
        if (type === 'set' || type === 'add') {
            check(args.length >= 2);
            let value = literal(args.at(-1));
            const pair = isPair(current) && (type === 'add' ? typeof current[0] !== 'object'
                : !schema.strictSet && !Array.isArray(current[0]));
            const before = pair ? current[0] : current;
            if (type === 'add') {
                check(args.length === 2 && typeof value === 'number');
                if (typeof before === 'number') value = Number((before + value).toPrecision(12));
                else {
                    check(typeof before === 'string' && isNaN(Number(before)));
                    value = new Date(Date.parse(before) + value).toISOString();
                }
            } else if (typeof before === 'number' && value !== null && (pair || typeof value === 'string')) {
                value = Number(value);
            }
            if (pair) {
                current[0] = value;
                return type === 'set' ? [path, before, value] : [path, old, current];
            }
            if (path) _.set(stat, path, value);
            else {
                check(_.isPlainObject(value));
                data.stat_data = value as Stat;
            }
            return [path, old, value];
        }

        if (type === 'insert') {
            const rule = schemaAt(schema, keys);
            const keyed = args.length >= 3;
            const key = keyed ? literal(args[1]) : undefined;
            safeKey(key);
            check(current === null || _.isObject(current));
            if (rule?.type === 'object' && !rule.extensible) check(keyed && Object.hasOwn(rule.properties!, String(key)));
            if (rule?.type === 'array') check(rule.extensible);
            const value = literal(args[keyed ? 2 : 1]);
            let target = current;
            if (target === null) {
                target = !keyed && Array.isArray(value) ? [] : {};
                _.set(stat, path, target);
            }
            if (Array.isArray(target)) {
                const index = !keyed || key === '-' ? target.length : key;
                check(typeof index === 'number');
                target.splice(index, 0, applyTemplate(value, rule?.template, schema));
            } else if (keyed) (target as Stat)[String(key)] = applyTemplate(value, rule?.template, schema);
            else {
                check(_.isPlainObject(value));
                _.merge(target, value);
            }
            if (rule) _.merge(rule, generateSchema(target, rule));
            clean(target);
            return [path, old, target];
        }

        check(type === 'delete');
        const keyed = args.length > 1;
        const key = keyed ? literal(args[1]) : keys.pop();
        safeKey(key);
        const parent = keys.length ? _.get(stat, keys) : stat;
        check(_.isObject(parent));
        if (!keyed && Array.isArray(parent) && /^\d+$/.test(String(key)) && Number(key) < parent.length) {
            old = _.cloneDeep(parent);
            parent.splice(Number(key), 1);
            return [keys.map(k => '[' + JSON.stringify(k) + ']').join(''), old, parent];
        }
        const rule = schemaAt(schema, keys);
        if (rule?.type === 'array') check(rule.extensible);
        if (rule?.type === 'object') check(!rule.properties?.[String(key)]?.required);
        if (!keyed) {
            _.unset(stat, keys.concat(String(key)));
            return [path, old, undefined];
        }
        if (Array.isArray(parent)) {
            const index = typeof key === 'number' ? key : parent.findIndex(item => _.isEqual(item, key));
            check(index >= 0 && index < parent.length);
            parent.splice(index, 1);
            return [path, old, parent];
        }
        const name = typeof key === 'number' ? Object.keys(parent)[key] : String(key);
        check(Object.hasOwn(parent, name));
        delete (parent as Stat)[name];
        return [];
    }

    function execute({stat, schema, blocks, strict}: Input) {
        const data = {stat_data: _.cloneDeep(stat || {}), schema: _.cloneDeep(schema) || reconcile(stat || {})};
        const applied = [];
        for (const [index, block] of blocks.entries()) {
            const parsed = MvuSyntax.parse(block);
            if (strict && parsed.invalid) return {stat, schema, applied: []};
            let accepted = parsed.empty;
            for (const cmd of parsed.commands) {
                try {
                    if (apply(data, cmd)) accepted = true;
                } catch (_) {
                    if (strict) return {stat, schema, applied: []};
                }
            }
            if (accepted) applied.push(index);
        }
        return applied.length ? {stat: data.stat_data, schema: reconcile(data.stat_data, data.schema), applied}
            : {stat, schema, applied};
    }

    return {apply, execute, literal, reconcile, safeKey, unquote};
}

globalThis.MvuOperations = createOperations()
