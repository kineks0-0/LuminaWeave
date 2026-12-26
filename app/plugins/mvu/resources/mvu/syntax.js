(() => {
  // ../mvu/typescript/syntax.ts
  //! MagVarUpdate d8c59bf · structured_update.ts, update_variables.ts
  //! Copyright (c) 2025 MagicalAstrogy & StageDog. MIT, see MagVarUpdate-LICENSE.txt.
  function createSyntax() {
    const INCOMPLETE_PATCH_MARKER = "<!-- mvu:discard-incomplete-json-patch -->";
    function scanUpdateMarkup(input) {
      const structural = input.split("");
      const visible = input.split("");
      const tokens = [];
      const ignored = [];
      let mode;
      let pendingData = true;
      let quote = "";
      let escaped = false;
      let blockComment = false;
      let scalarIndent;
      let lineStart = 0;
      let markupDepth = 0;
      const hasExplicitUpdate = /<(?:updatevariable|variableupdate|update)\b[^>]*>/i.test(input);
      const mask = (start, end, hide = false) => {
        for (let i = start; i < end; i++) {
          if (input[i] !== "\n" && input[i] !== "\r") {
            structural[i] = " ";
            if (hide) visible[i] = " ";
          }
        }
      };
      for (let i = 0; i < input.length; i++) {
        const char = input[i];
        if (i === lineStart && pendingData && !ignored.length) {
          const first = input.slice(i).trimStart();
          if (first.startsWith("[") || first.startsWith("{") || /^(?:\/\/|\/\*|_\.)/.test(first))
            mode = "json";
          else if (/^(?:-(?:\s|$)|#|[\w]+\s*:)/.test(first)) mode = "yaml";
        }
        if (i === lineStart && mode === "yaml" && !quote && !ignored.length) {
          const lineEnd = input.indexOf("\n", i) < 0 ? input.length : input.indexOf("\n", i);
          const line = input.slice(i, lineEnd).replace(/\r$/, "");
          const indent = line.match(/^\s*/)?.[0].length ?? 0;
          if (scalarIndent !== void 0) {
            if (!line.trim() || indent > scalarIndent) {
              mask(i, lineEnd);
              i = lineEnd;
              lineStart = lineEnd + 1;
              continue;
            }
            scalarIndent = void 0;
          }
          if (/^\s*(?:-\s+)?[^#\r\n]*:\s*[|>](?:[+-]?[1-9]?|[1-9][+-]?)\s*(?:#.*)?$/.test(line)) {
            scalarIndent = indent + (line.trimStart().startsWith("- ") ? 2 : 0);
            pendingData = false;
            mask(i, lineEnd);
            i = lineEnd;
            lineStart = lineEnd + 1;
            continue;
          }
        }
        if (char === "\n") lineStart = i + 1;
        if (ignored.length) {
          const tag = input.slice(i).match(/^<(\/?)\s*(think|thinking|reasoning|analysis|analyze)\b[^>]*>/i);
          if (tag) {
            const name = tag[2].toLowerCase();
            if (tag[1]) {
              const opening = ignored.lastIndexOf(name);
              if (opening >= 0) ignored.length = opening;
            } else ignored.push(name);
            mask(i, i + tag[0].length, true);
            i += tag[0].length - 1;
            if (!ignored.length) pendingData = true;
          } else mask(i, i + 1, true);
          continue;
        }
        if (quote) {
          mask(i, i + 1);
          if (escaped) escaped = false;
          else if (char === "\\" && (mode !== "yaml" || quote === '"')) escaped = true;
          else if (char === quote) {
            if (mode === "yaml" && quote === "'" && input[i + 1] === "'") {
              mask(i + 1, i + 2);
              i++;
            } else quote = "";
          }
          continue;
        }
        if (blockComment) {
          mask(i, i + 1);
          if (char === "*" && input[i + 1] === "/") {
            mask(i + 1, i + 2);
            i++;
            blockComment = false;
          }
          continue;
        }
        if (char === "<") {
          const tag = input.slice(i).match(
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
                name: /^json/.test(name) ? "patch" : "update",
                closing: !!tag[1],
                start: i,
                end: i + tag[0].length
              });
              mode = void 0;
              scalarIndent = void 0;
              pendingData = !tag[1];
            }
            i += tag[0].length - 1;
            continue;
          }
        }
        if (pendingData && !/\s/.test(char)) {
          if (input.startsWith("```", i)) {
            const end = input.indexOf("\n", i);
            if (end >= 0) {
              i = end;
              lineStart = end + 1;
              continue;
            }
          }
          mode = char === "[" || char === "{" || input.startsWith("_.", i) ? "json" : /^-(?:\s|$)/.test(input.slice(i, i + 2)) || /^[\w]+\s*:/.test(input.slice(i)) ? "yaml" : mode;
          pendingData = false;
        }
        const proseApostrophe = hasExplicitUpdate && markupDepth === 0 && char === "'" && /[\p{L}\p{N}]/u.test(input[i - 1] ?? "");
        if (mode && (char === '"' || char === "'") && !proseApostrophe) {
          quote = char;
          mask(i, i + 1);
        } else if (mode === "json" && input.startsWith("/*", i)) {
          blockComment = true;
          mask(i, i + 2);
          i++;
        } else if (mode === "json" && input.startsWith("//", i) || mode === "yaml" && char === "#" && (i === lineStart || /\s/.test(input[i - 1]))) {
          let end = input.indexOf("\n", i);
          if (end < 0) end = input.length;
          if (mode === "json" && markupDepth && tokens.at(-1)?.name === "update") {
            const close = input.slice(i, end).search(/<\/\s*(?:updatevariable|variableupdate|update)\b[^>]*>/i);
            if (close >= 0) end = i + close;
          }
          mask(i, end);
          i = end - 1;
        } else if (mode === "yaml" && char === ":" && /\s/.test(input[i + 1] ?? "")) {
          const rest = input.slice(i + 1).match(/^[ \t]+([^\s"'[{|>#\r\n][^\r\n]*)/);
          if (rest) {
            mask(i + 1, i + 1 + rest[0].length);
            i += rest[0].length;
          }
        }
      }
      return {
        structural: structural.join(""),
        visible: visible.join(""),
        tokens
      };
    }
    function ranges(input, tokens, kind) {
      const stack = [];
      const blocks2 = [];
      for (const token of tokens) {
        if (token.name !== kind) continue;
        if (!token.closing) stack.push({ start: token.start, contentStart: token.end });
        else {
          const opening = stack.pop();
          if (opening) {
            blocks2.push({
              ...opening,
              contentEnd: token.start,
              end: token.end,
              closed: true,
              ...kind === "patch" && input.startsWith(INCOMPLETE_PATCH_MARKER, token.end) ? { discarded: true } : {}
            });
          }
        }
      }
      for (const opening of stack)
        blocks2.push({ ...opening, contentEnd: input.length, end: input.length, closed: false });
      return blocks2.sort((a, b) => a.start - b.start);
    }
    const yamlSchema = jsyaml.JSON_SCHEMA.extend({ implicit: [jsyaml.types.merge] });
    function parseData(source) {
      const raw = source.replace(/^\s*```(?:json5?|ya?ml)?[ \t]*\r?\n|\s*```\s*$/gi, "");
      const text = raw.trim();
      const yaml = () => jsyaml.load(raw, { schema: yamlSchema });
      if (!/^[\[{]/.test(text)) return yaml();
      try {
        return JSON.parse(text);
      } catch (_) {
      }
      try {
        return JSON5.parse(text);
      } catch (_) {
      }
      try {
        return JSON.parse(JSONRepair.jsonrepair(text));
      } catch (_) {
      }
      return yaml();
    }
    function legacy(input, structural) {
      const calls = /_\.(set|add|assign|insert|remove|delete|unset)\(/g;
      const result = [];
      let match;
      while (match = calls.exec(structural)) {
        const args = [];
        let start = calls.lastIndex, depth = 0, end = start;
        for (; end < structural.length; end++) {
          const c = structural[end];
          if (depth === 0 && (c === "," || c === ")")) {
            args.push(input.slice(start, end).trim());
            start = end + 1;
            if (c === ")") break;
          } else if ("([{".includes(c)) depth++;
          else if (")]}".includes(c)) depth--;
        }
        if (structural[end + 1] !== ";") continue;
        let tail = end + 2;
        const note = /^[ \t]*\/\/([^\r\n]*?)(?=<\/\s*(?:updatevariable|variableupdate|update)\b|[\r\n]|$)/i.exec(input.slice(tail));
        if (note) tail += note[0].length;
        const aliases = { assign: "insert", unset: "delete", remove: "delete" };
        result.push({
          start: match.index,
          end: tail,
          type: aliases[match[1]] || match[1],
          args,
          full_match: input.slice(match.index, tail),
          reason: note ? note[1].trim() : ""
        });
        calls.lastIndex = tail;
      }
      return result;
    }
    function outside(text, spans) {
      const chars = text.split("");
      for (const span of spans) chars.fill(" ", span.start, span.end);
      return chars.join("");
    }
    function blocks(text) {
      if (!text || !/(?:<\s*(?:update(?:variable)?|variableupdate|json_?patch)\b|_\.\w+\s*\()/i.test(text)) return [];
      const { tokens, structural } = scanUpdateMarkup(text);
      const updates = ranges(text, tokens, "update");
      const patches = ranges(text, tokens, "patch");
      const spans = [];
      for (const u of updates) {
        if (u.closed && (!spans.length || u.start >= spans[spans.length - 1].end)) spans.push(u);
      }
      for (const p of patches) {
        if (p.closed && !p.discarded && !updates.some((u) => u.closed && u.start <= p.start && p.end <= u.end)) spans.push(p);
      }
      const masked = outside(structural, [...updates.filter((u) => u.closed), ...patches]);
      spans.push(...legacy(text, masked));
      return spans.sort((a, b) => a.start - b.start).map((s) => text.slice(s.start, s.end));
    }
    function patchCommand(op) {
      const path = op.path ?? op.to;
      if (typeof path !== "string") throw Error("\u7F3A\u5C11\u8865\u4E01\u8DEF\u5F84");
      const parts = (p) => p === "" ? [] : p.replace(/^\//, "").split("/").map((k) => k.replace(/~1/g, "/").replace(/~0/g, "~"));
      const encode = (keys2) => keys2.map((key) => "[" + JSON.stringify(key) + "]").join("");
      const keys = parts(path);
      const type = { replace: "set", delta: "add", add: "insert", insert: "insert", remove: "delete", move: "move" }[op.op];
      if (typeof type !== "string") return;
      if (["set", "add", "insert"].includes(type) && !("value" in op)) throw Error("\u65E0\u6548\u8865\u4E01");
      const args = [encode(keys)];
      if (type === "insert" && keys.length) {
        const key = keys.pop();
        args[0] = encode(keys);
        args.push(/^\d+$/.test(key) ? key : JSON.stringify(key));
      }
      if (type === "move") args.unshift(encode(parts(op.from)));
      else if (type !== "delete") args.push(JSON.stringify(op.value));
      return { type, args, full_match: JSON.stringify(op), reason: "json_patch" };
    }
    function parse(text) {
      const { tokens, structural, visible } = scanUpdateMarkup(text);
      const patches = ranges(text, tokens, "patch");
      const commands = legacy(text, outside(structural, patches));
      let empty = false, invalid = false;
      for (const patch of patches) {
        if (!patch.closed || patch.discarded) {
          invalid = true;
          continue;
        }
        try {
          const ops = parseData(visible.slice(patch.contentStart, patch.contentEnd));
          if (!Array.isArray(ops) || !ops.every((op) => typeof op?.op === "string" && (typeof op.path === "string" || op.op === "move" && typeof op.to === "string"))) throw Error("JSONPatch");
          if (!ops.length) empty = true;
          for (const op of ops) {
            try {
              const cmd = patchCommand(op);
              if (cmd) commands.push({ start: patch.start, ...cmd });
            } catch (_) {
              invalid = true;
            }
          }
        } catch (_) {
          invalid = true;
        }
      }
      commands.sort((a, b) => a.start - b.start);
      const valid = [];
      for (const { start, end, ...cmd } of commands) {
        if (cmd.reason !== "json_patch" && (cmd.args.length < (cmd.type === "delete" ? 1 : 2) || cmd.type === "add" && cmd.args.length !== 2 || cmd.args.includes(""))) {
          invalid = true;
          continue;
        }
        valid.push(cmd);
      }
      return { commands: valid, empty, invalid };
    }
    function initial({ initvars = [], initvarIds = [], opening = "", user, character, variables = {} }) {
      const merge = (target, value) => {
        for (const [name, item] of Object.entries(value)) {
          if (name === "__proto__" || name === "constructor" || name === "prototype") continue;
          if (item && typeof item === "object" && !Array.isArray(item)) {
            const old = target[name];
            target[name] = merge(old && typeof old === "object" && !Array.isArray(old) ? old : {}, item);
          } else target[name] = item;
        }
        return target;
      };
      const applied = [], books = /* @__PURE__ */ new Map();
      function read(text) {
        const raw = /<initvar\b[^>]*>([\s\S]*?)<\/initvar>/i.exec(text)?.[1] ?? text;
        try {
          const expanded = raw.replace(
            /\{\{(user|char|getvar::([^{}]+))\}\}|<(user|char)>/gi,
            (match, a, key, b, offset) => {
              const value2 = key ? variables[key.trim()] : (a || b).toLowerCase() === "user" ? user : character;
              if (value2 == null) return key ? "" : match;
              return raw[offset - 1] === '"' ? JSON.stringify(String(value2)).slice(1, -1) : String(value2);
            }
          );
          const value = parseData(expanded);
          if (value && typeof value === "object" && !Array.isArray(value)) return value;
        } catch (_) {
          return;
        }
      }
      let stat;
      const visible = /<initvar\b/i.test(opening) ? scanUpdateMarkup(opening).visible : "";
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
      for (const book of books.values()) stat = { ...book, ...stat };
      const schema = stat && MvuOperations.reconcile(stat);
      return { stat, schema, applied };
    }
    function payload(text) {
      const { tokens, visible } = scanUpdateMarkup(text);
      const patches = ranges(text, tokens, "patch").filter((p) => p.closed && !p.discarded);
      if (!patches.length) return parseData(visible);
      return patches.flatMap((p) => {
        const values = parseData(visible.slice(p.contentStart, p.contentEnd));
        if (!Array.isArray(values)) throw Error("JSONPatch");
        return values;
      });
    }
    return { blocks, parse, parseData, initial, payload };
  }
  globalThis.MvuSyntax = createSyntax();
})();
