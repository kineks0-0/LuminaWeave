"use strict";
(() => {
  // src/pages.ts
  function extractTavernPages(text, helper) {
    const found = [];
    const fence = /(?:^[ \t]*)?(?:\\?`){3}([^\s`<]*)(?:[ \t]+|\r?\n|(?=<|\\<))([\s\S]*?)(?:\\?`){3}[ \t]*$/gm;
    const block = /(?:<!doctype\s+html[^>]*>\s*)?<(\/?)(html|head|body|style|div|section|main|article|details|table|form|button|canvas|script)\b[^>]*>/gi;
    const scriptEnd = /<\/script\s*>/gi;
    const styleEnd = /<\/style\s*>/gi;
    function add(start, end, html) {
      html = html.replace(/\\?(<(script|style)\b[^>]*>[\s\S]*?)\\?(<\/\2\s*>)|\\(<(?=\/?[a-z]|!doctype\b|!--))/gi, "$1$3$4");
      found.push({ start, end, html, helper });
    }
    function raw(from2, until) {
      const part = text.slice(from2, until);
      if (/(?:\\?`){3}/.test(part)) return;
      let start = 0, end = 0, depth = 0, root;
      function emit() {
        if (end > start) add(from2 + start, from2 + end, part.slice(start, end));
      }
      block.lastIndex = 0;
      let tag;
      while (tag = block.exec(part)) {
        const name = tag[2].toLowerCase();
        if (!depth) {
          if (tag[1]) continue;
          if (!end || part.slice(end, tag.index).trim()) {
            emit();
            start = tag.index;
          }
          root = name;
        }
        if (!tag[1] && (name === "script" || name === "style")) {
          const close = name === "script" ? scriptEnd : styleEnd;
          close.lastIndex = block.lastIndex;
          if (!close.exec(part)) break;
          block.lastIndex = close.lastIndex;
          if (!depth) end = block.lastIndex;
          continue;
        }
        if (name !== root) continue;
        depth += tag[1] ? -1 : 1;
        if (!depth) end = block.lastIndex;
      }
      emit();
    }
    let from = 0, match;
    while (match = fence.exec(text)) {
      raw(from, match.index);
      from = fence.lastIndex;
      const language = match[1].toLowerCase();
      const html = match[2].trim();
      block.lastIndex = 0;
      if (language === "html" ? /<[^>]+>/.test(html) : !language && block.test(html)) {
        add(match.index, from, html);
      }
    }
    raw(from, text.length);
    return found;
  }

  // src/display.ts
  function renderPanel(before, context) {
    const { original, after, isolated } = context;
    if (!original || after == null) return null;
    const fullText = () => {
      if (!isolated?.size) return after;
      return after.replace(/<!--lw-page:(\d+)-->/g, (marker, index, offset) => {
        const page = isolated.get(Number(index));
        if (!page) return marker;
        const next = after[offset + marker.length];
        return next && next !== "\n" && next !== "\r" && /`[ \t]*$/.test(page) ? page + "\n" : page;
      });
    };
    if (!original.length) return fullText();
    const pages = extractTavernPages(after, "");
    if (pages.length !== original.length) return fullText();
    let a = 0, b = 0;
    for (const [i, page] of pages.entries()) {
      if (before.slice(a, original[i].start) !== after.slice(b, page.start)) return fullText();
      a = original[i].end;
      b = page.end;
    }
    if (before.slice(a) !== after.slice(b)) return fullText();
    const panels = pages.map((page) => page.html);
    isolated?.forEach((_, index) => panels.splice(index, 0, null));
    return panels;
  }
  function createDisplay(rt, helper, profiles, node) {
    function formattedHtml(text, pages = extractTavernPages(text, "")) {
      const escape = (part) => part.replaceAll("&", "&amp;").replaceAll("<", "&lt;").replaceAll(">", "&gt;").replace(/\r?\n/g, "<br>");
      let html = "", offset = 0;
      for (const page of pages) {
        html += escape(text.slice(offset, page.start)) + page.html;
        offset = page.end;
      }
      return html + escape(text.slice(offset));
    }
    function formatText(text, { message_id = "last" } = {}) {
      const rows = rt.state.messages;
      let index = typeof message_id === "number" ? message_id : rows.length - 1;
      if (message_id === "last_user" || message_id === "last_char") {
        while (index >= 0 && !!rows[index].user !== (message_id === "last_user")) index--;
      }
      if (!rows[index]) throw RangeError("\u697C\u5C42\u4E0D\u5B58\u5728");
      const source = rows[index].user ? "user_input" : "ai_output";
      const formatted = profiles.api.formatAsTavernRegexedString(text, source, "display", { depth: rows.length - index - 1 });
      return helper.api.substitudeMacros(formatted);
    }
    function formatAsDisplayedMessage(text, options) {
      return formattedHtml(formatText(text, options));
    }
    const chat = () => typeof document === "undefined" || rt.messageId != null ? null : document.getElementById("chat");
    function retrieveDisplayedMessage(index) {
      const jquery = window.jQuery;
      if (!jquery) throw Error("\u8BFB\u53D6\u663E\u793A\u6D88\u606F\u9700\u8981 jQuery");
      return jquery(chat()?.querySelector('.mes[mesid="' + Number(index) + '"] .mes_text') ?? void 0);
    }
    function display(key, value) {
      const action = rt.action();
      action.renderNode = node.id;
      (action.display ?? (action.display = {}))[key] = value;
    }
    const rendered = /* @__PURE__ */ new WeakMap();
    const controls = /* @__PURE__ */ new WeakMap();
    const controlIds = /* @__PURE__ */ new WeakMap();
    const pending = /* @__PURE__ */ new Set();
    function publishFrame() {
      for (const publish of pending) queueMicrotask(publish);
      pending.clear();
    }
    let nextControl = 0;
    const fields = 'input:not([type]), input[type="text"], input[type="search"], select';
    if (rt.messageId == null) {
      rt.onInternal("__lwDisplayClick", (key, controlId, values) => {
        const item = Array.from(chat()?.children ?? []).find((el) => el.getAttribute("data-key") === key);
        const elements = item && controls.get(item);
        const target = elements?.get(controlId);
        if (!elements || !target || !item?.contains(target)) return;
        for (const [id, value] of Object.entries(values ?? {})) {
          const field = elements.get(Number(id));
          if (typeof value === "string" && field?.matches(fields)) field.value = value;
        }
        if (target.tagName === "SELECT") target.dispatchEvent(new Event("change", { bubbles: true }));
        else if (target.matches(fields)) target.dispatchEvent(new KeyboardEvent("keydown", { key: "Enter", bubbles: true }));
        else target.click();
      });
    } else if (window.document) {
      let forward2 = function(target) {
        const action = rt.action();
        action.displayClick = Number(target.getAttribute("data-lw-click"));
        for (const field of document.querySelectorAll("[data-lw-field]")) {
          ;
          (action.displayFields ?? (action.displayFields = {}))[field.dataset.lwClick] = field.value;
        }
      };
      var forward = forward2;
      document.addEventListener("click", (e) => {
        const target = e.target?.closest("[data-lw-click]");
        if (e.isTrusted && target && !target.hasAttribute("data-lw-field")) forward2(target);
      }, true);
      document.addEventListener("change", (e) => {
        const target = e.target;
        if (e.isTrusted && target.matches("select[data-lw-field]")) forward2(target);
      }, true);
      document.addEventListener("keydown", (e) => {
        const target = e.target;
        if (e.isTrusted && !e.isComposing && e.key === "Enter" && target.matches("input[data-lw-field]")) forward2(target);
      }, true);
    }
    function patchDisplay(html, original) {
      const template = document.createElement("template");
      template.innerHTML = html;
      if (original != null) {
        let clean2 = function(parent, before) {
          Array.from(parent.children).forEach((el, i) => {
            const previous = before?.children[i];
            if (previous?.isEqualNode(el)) return;
            if (el.namespaceURI !== "http://www.w3.org/1999/xhtml" || !allowed.has(el.tagName)) {
              el.replaceWith(document.createTextNode(el.textContent ?? ""));
              return;
            }
            for (const name of el.getAttributeNames()) {
              if (!["class", "title", "open", "disabled", "colspan", "rowspan"].includes(name)) el.removeAttribute(name);
            }
            clean2(el, previous?.tagName === el.tagName ? previous : void 0);
          });
        };
        var clean = clean2;
        const base = document.createElement("template");
        base.innerHTML = original;
        const allowed = new Set("DIV SECTION MAIN ARTICLE DETAILS SUMMARY SPAN P BR B I EM STRONG SMALL UL OL LI TABLE THEAD TBODY TR TD TH H1 H2 H3 H4 BUTTON LABEL HR PRE CODE".split(" "));
        clean2(template.content, base.content);
      }
      function patch(parent, next, end = null) {
        let i = 0;
        for (const child of Array.from(next.childNodes)) {
          const old = parent.childNodes[i++];
          if (!old || old === end) parent.insertBefore(child, end);
          else if (old.nodeName !== child.nodeName) old.replaceWith(child);
          else if (old.isEqualNode(child)) continue;
          else if (child instanceof Element && old instanceof Element) {
            if (child.hasAttribute("data-lw-field") && child.getAttribute("data-lw-click") !== old.getAttribute("data-lw-click")) {
              old.replaceWith(child);
              continue;
            }
            for (const name of /* @__PURE__ */ new Set([...old.getAttributeNames(), ...child.getAttributeNames()])) {
              if (name === "open" && old.tagName === "DETAILS") continue;
              const value = child.getAttribute(name);
              if (value == null) old.removeAttribute(name);
              else if (old.getAttribute(name) !== value) old.setAttribute(name, value);
            }
            patch(old, child);
          } else if (old.nodeValue !== child.nodeValue) old.nodeValue = child.nodeValue;
        }
        while (parent.childNodes[i] && parent.childNodes[i] !== end) parent.childNodes[i].remove();
      }
      patch(document.body, template.content, document.querySelector("body > #send_form[hidden]"));
    }
    let watchingStyles = false;
    function watchStyles() {
      watchingStyles = true;
      const head = document.head;
      const initial = new Set(head.querySelectorAll("style"));
      let previous = "";
      new MutationObserver(() => {
        const css = Array.from(head.querySelectorAll("style")).filter((el) => !initial.has(el)).map((el) => el.textContent).join("\n");
        if (css === previous) return;
        previous = css;
        rt.action().renderNode = node.id;
        rt.action().displayStyle = css;
      }).observe(head, { childList: true, characterData: true, subtree: true });
    }
    let sheet;
    function styleDisplay(css) {
      if (!css) {
        sheet?.remove();
        sheet = void 0;
        return;
      }
      if (!sheet) sheet = document.createElement("style");
      sheet.textContent = css;
      if (!sheet.isConnected) document.head.appendChild(sheet);
    }
    function sync(refresh) {
      const root = chat();
      if (!root) return;
      if (!watchingStyles) watchStyles();
      if (!root.hasAttribute("data-messages")) return;
      const rows = rt.state.messages;
      while (root.children.length > rows.length) root.lastElementChild.remove();
      rows.forEach((row, i) => {
        const key = row.key;
        if (!key) return;
        const old = root.children[i];
        const text = row.display ?? row.text;
        if (old?.getAttribute("data-key") === key) {
          if (rendered.get(old) === text && refresh !== i) return;
          display(key, null);
        }
        const item = document.createElement("div");
        rendered.set(item, text);
        item.hidden = true;
        item.className = "mes";
        item.dataset.key = key;
        item.setAttribute("mesid", String(i));
        item.setAttribute("is_user", String(!!row.user));
        item.setAttribute("ch_name", row.name);
        item.setAttribute("swipeid", String(row.swipe_id ?? 0));
        const body = document.createElement("div");
        body.className = "mes_text";
        const source = row.display ?? formatText(row.text, { message_id: i });
        const pages = extractTavernPages(source, "");
        const isolated = /* @__PURE__ */ new Map();
        let before = "", offset = 0;
        for (const [index, page] of pages.entries()) {
          if (!/<(?:!doctype|html|head|body|script|iframe|object|embed|link|meta|base|style|svg|form)\b/i.test(page.html)) continue;
          isolated.set(index, source.slice(page.start, page.end));
          before += source.slice(offset, page.start) + "<!--lw-page:" + index + "-->";
          offset = page.end;
        }
        before += source.slice(offset);
        const original = isolated.size ? extractTavernPages(before, "") : pages;
        const template = document.createElement("template");
        template.innerHTML = formattedHtml(before, original);
        const fragment = template.content;
        const interactive = fragment.querySelector("script,iframe,object,embed,link,meta,base,style,svg,form");
        if (interactive || isolated.size && !original.length) body.textContent = row.text;
        else {
          for (const el of fragment.querySelectorAll("*")) {
            for (const attr of el.getAttributeNames()) {
              if (/^(on|src|href|action|formaction|autofocus)/i.test(attr)) el.removeAttribute(attr);
            }
          }
          body.appendChild(fragment);
        }
        item.appendChild(body);
        if (old) old.replaceWith(item);
        else root.appendChild(item);
        let previous;
        function publish() {
          if (item.parentElement !== root) return;
          const copy = body.cloneNode(true);
          const targets = /* @__PURE__ */ new Map();
          const clones = copy.querySelectorAll("*");
          body.querySelectorAll("*").forEach((el, i2) => {
            if (el instanceof HTMLOptionElement) clones[i2].toggleAttribute("selected", el.selected);
            const field = el.matches(fields);
            if (!field && !el.onclick && !el.matches('button, [role="button"]')) return;
            if (field) clones[i2].setAttribute("data-lw-field", "");
            const id = controlIds.get(el) ?? nextControl++;
            controlIds.set(el, id);
            clones[i2].setAttribute("data-lw-click", String(id));
            targets.set(id, el);
          });
          controls.set(item, targets);
          const content = Array.from(copy.childNodes, (node2) => node2.nodeName === "BR" ? "\n" : node2 instanceof Element ? node2.outerHTML : node2.textContent ?? "").join("");
          if (content === previous) return;
          previous = content;
          display(item.dataset.key, node.render(before, { original, after: content, isolated }));
        }
        new MutationObserver(() => {
          if (!pending.size) requestAnimationFrame(publishFrame);
          pending.add(publish);
        }).observe(body, { childList: true, characterData: true, attributes: true, subtree: true });
      });
    }
    async function refreshOneMessage(index) {
      const key = rt.state.messages[index]?.key;
      if (!key || !chat()) return;
      sync(index);
      display(key, null);
    }
    return { sync, patchDisplay, styleDisplay, api: { formatAsDisplayedMessage, retrieveDisplayedMessage, refreshOneMessage } };
  }

  // src/audio.ts
  function createAudio() {
    function track({ title, url }) {
      return { title: title || url.split("/").at(-1)?.split(".")[0] || url, url };
    }
    function channel(mode) {
      const settings = { enabled: true, muted: false, volume: 50, mode };
      const list = [];
      let src = "";
      let player;
      function play(input) {
        const next = track(input);
        const existing = list.find((row) => row.url === next.url || row.title === next.title);
        if (existing) Object.assign(existing, next);
        else list.push(next);
        if (typeof Audio === "undefined") throw Error("\u97F3\u9891\u64AD\u653E\u9700\u8981\u7F51\u9875\u73AF\u5883");
        if (!player) {
          player = new Audio();
          player.onended = () => {
            if (!list.length || settings.mode === "play_one_and_stop") return;
            const index = list.findIndex((row) => row.url === src);
            const i = settings.mode === "shuffle" ? Math.floor(Math.random() * list.length) : settings.mode === "repeat_one" ? Math.max(0, index) : (index + 1) % list.length;
            play(list[i]);
          };
        }
        player.src = src = next.url;
        configure({});
        if (settings.enabled) player.play().catch((e) => console.error("lumina:event-error:\u97F3\u9891\u64AD\u653E\u5931\u8D25 \xB7 " + e.name));
      }
      function configure(patch) {
        Object.assign(settings, patch);
        settings.volume = Math.max(0, Math.min(100, settings.volume));
        if (player) {
          player.muted = settings.muted;
          player.volume = settings.volume / 100;
          if (!settings.enabled) player.pause();
        }
      }
      function current() {
        return {
          src,
          title: list.find((row) => row.url === src)?.title ?? "",
          playing: !!player && !player.paused,
          progress: player && player.duration ? player.currentTime / player.duration : 0
        };
      }
      return { play, pause: () => player?.pause(), list, settings, configure, current };
    }
    const channels = { bgm: channel("repeat_all"), ambient: channel("play_one_and_stop") };
    if (window.document) window.addEventListener("pagehide", () => {
      for (const c of Object.values(channels)) c.pause();
    }, { once: true });
    return {
      playAudio: (type, input) => channels[type].play(input),
      pauseAudio: (type) => channels[type].pause(),
      getAudioList: (type) => channels[type].list.map(track),
      replaceAudioList(type, rows) {
        const list = channels[type].list;
        list.splice(0, list.length, ...rows.map(track));
      },
      appendAudioList(type, rows) {
        channels[type].list.push(...rows.map(track));
      },
      getAudioSettings: (type) => ({ ...channels[type].settings }),
      setAudioSettings: (type, patch) => channels[type].configure(patch),
      getCurrentAudio: (type) => channels[type].current()
    };
  }

  // src/helper.ts
  function createTavernHelper(rt, variables, macros, messages, books) {
    const {
      clone,
      getCurrentMessageId,
      getLastMessageId,
      events,
      iframeEvents,
      getIframeName,
      errorCatched,
      eventOn,
      eventOnce,
      eventMakeFirst,
      eventMakeLast,
      eventRemoveListener,
      eventClearListener,
      eventClearEvent,
      eventClearAll,
      emitToChat,
      initializeGlobal,
      waitGlobalInitialized,
      action
    } = rt;
    const { getVariables, replaceVariables, variable } = variables;
    const { variants, createRows, readRows } = messages;
    const { expandMacros, registerMacroLike, unregisterMacroLike } = macros;
    const substitudeMacros = (text) => expandMacros(text);
    const getCurrentChatId = () => rt.state.chatId;
    const buttons = clone(rt.state.buttons || {});
    const scriptId = () => window.getScriptId ? window.getScriptId() : "";
    const buttonEvent = (id, name) => "script_button_" + id + ":" + name;
    const getButtonEvent = (name) => buttonEvent(scriptId(), name);
    const getScriptButtons = (id = scriptId()) => clone(buttons[id] || []);
    function replaceScriptButtons(list, id = scriptId()) {
      buttons[id] = list.map(({ name, visible }) => ({ name, visible: visible !== false }));
      if (rt.state.hiddenButtons?.includes(id)) return;
      if (typeof document !== "undefined") {
        let bar = document.getElementById("script-buttons-" + id);
        if (!bar) {
          bar = document.createElement("div");
          bar.id = "script-buttons-" + id;
          document.body.appendChild(bar);
        }
        bar.textContent = "";
        for (const { name, visible } of buttons[id]) if (visible) {
          const button = document.createElement("button");
          button.textContent = name;
          button.onclick = () => rt.eventEmit(buttonEvent(id, name));
          bar.appendChild(button);
        }
      }
      if (rt.messageId == null || typeof document === "undefined") {
        const batch = action();
        if (!batch.buttons) batch.buttons = {};
        batch.buttons[id] = buttons[id];
      }
    }
    function updateScriptButtonsWith(fn, id = scriptId()) {
      const chat = rt.state.chatId;
      const value = fn(getScriptButtons(id));
      const save = (next) => {
        if (chat !== rt.state.chatId) throw Error("\u4F1A\u8BDD\u5DF2\u5207\u6362");
        replaceScriptButtons(next, id);
        return next;
      };
      return Array.isArray(value) ? save(value) : value.then(save);
    }
    function appendInexistentScriptButtons(list, id = scriptId()) {
      const all = getScriptButtons(id);
      for (const item of list) if (!all.some((b) => b.name === item.name)) all.push(item);
      replaceScriptButtons(all, id);
    }
    const fill = (text) => {
      action().draft = String(text);
    };
    const eventOnButton = (name, fn) => eventOn(getButtonEvent(name), fn);
    const api = {
      ...variables.api(),
      ...messages.api,
      ...books.api,
      getScriptButtons,
      replaceScriptButtons,
      updateScriptButtonsWith,
      appendInexistentScriptButtons,
      getCurrentChatId,
      getButtonEvent,
      getIframeName,
      getCurrentMessageId,
      getMessageId: getCurrentMessageId,
      getLastMessageId,
      substitudeMacros,
      substituteMacros: substitudeMacros,
      registerMacroLike,
      unregisterMacroLike,
      errorCatched,
      initializeGlobal,
      waitGlobalInitialized,
      tavern_events: events,
      iframe_events: iframeEvents,
      eventOn,
      eventOnButton,
      eventOnce,
      eventRemoveListener,
      eventEmit: emitToChat,
      eventEmitAndWait: emitToChat,
      eventMakeFirst,
      eventMakeLast,
      eventClearEvent,
      eventClearListener,
      eventClearAll
    };
    Object.assign(window, api, { TavernHelper: api });
    function extend(extra) {
      Object.assign(api, extra);
      Object.assign(window, extra);
    }
    function scriptApi(id, name) {
      const scoped = rt.eventsFor(() => id, name);
      return {
        ...api,
        ...scoped,
        ...variables.api(id),
        getButtonEvent: (name2) => buttonEvent(id, name2),
        eventOnButton: (name2, fn) => scoped.eventOn(buttonEvent(id, name2), fn),
        getScriptButtons: () => getScriptButtons(id),
        replaceScriptButtons: (list) => replaceScriptButtons(list, id),
        updateScriptButtonsWith: (fn) => updateScriptButtonsWith(fn, id),
        appendInexistentScriptButtons: (list) => appendInexistentScriptButtons(list, id),
        getScriptId: () => id,
        getScriptName: () => name,
        getIframeName: () => "TH-script--" + name + "--" + id
      };
    }
    return { api, extend, worldInfo: books.worldInfo, saveWorldInfo: books.saveWorldInfo, variable, variants, buttons, fill, macros, createRows, readRows, getVariables, replaceVariables, substitudeMacros, expandMacros, scriptApi };
  }

  // src/replay.ts
  function createMvuReplay(rt, ops) {
    const { clone } = rt;
    const manual = /* @__PURE__ */ new WeakMap();
    let history;
    function prepare(snapshot, provider, hooks = false) {
      if (snapshot.prepared) {
        history = void 0;
        return;
      }
      const messages = snapshot.messages ?? [];
      const raw = messages.map((m) => {
        if (!manual.has(m)) manual.set(m, m.data);
        return { ...m, data: manual.get(m) };
      });
      const { description, personality, scenario, personaDescription } = snapshot.profile ?? {};
      const inputs = JSON.stringify([
        snapshot.chatId,
        snapshot.user,
        snapshot.character,
        snapshot.swipe,
        snapshot.model,
        description,
        personality,
        scenario,
        personaDescription,
        snapshot.initvars,
        snapshot.initvarIds,
        snapshot.variables,
        snapshot.scopes
      ]);
      const schema = ops.schemaFactory();
      const previous = history && history.inputs === inputs && history.provider === provider && history.hooks === hooks && history.schema === schema && history.raw.length > 0 && history.raw.length <= raw.length && history.raw.every((m, i) => window._ ? window._.isEqual(m, raw[i]) : JSON.stringify(m) === JSON.stringify(raw[i])) ? history : void 0;
      const start = previous?.raw.length ?? 0;
      const changes = { ...previous?.frames };
      const applied = { ...changes.applied };
      const details = { ...changes.details };
      let stat = previous?.stat, rules = previous?.rules;
      function* replay() {
        let extras;
        let initialBlocks;
        if (previous) {
          for (let i = 0; i < start; i++) messages[i].data = previous.rows[i].data;
        } else {
          const first2 = messages[0];
          const opening = first2 && !first2.user && !first2.stopped ? first2.text || "" : "";
          const seed = window.MvuSyntax?.initial({ ...snapshot, opening });
          stat = ops.initial(seed?.stat);
          rules = seed?.schema;
          initialBlocks = seed?.applied;
          if (hooks && stat !== void 0 && ops.hasInit()) {
            const init = { stat_data: clone(stat) };
            yield ops.initialize(init, snapshot.swipe ?? 0);
            const { stat_data, ...rest } = init;
            if (stat_data !== void 0) stat = stat_data;
            if (Object.keys(rest).length) extras = rest;
          }
          if (stat !== void 0) changes.initial = stat;
        }
        for (let i = start; i < messages.length; i++) {
          const m = messages[i];
          m.data = raw[i].data;
          const before = m.trialBase ?? stat;
          const text = m.update || m.text || "";
          const blocks = m.user || m.stopped ? [] : window.MvuSyntax?.blocks(text) ?? [];
          let updated;
          if (blocks.length) {
            const base = { stat_data: clone(before ?? {}) };
            if (provider) {
              try {
                const result = yield provider.parseMessage(text, base);
                if (result?.stat_data) {
                  stat = ops.validate(result.stat_data, i);
                  updated = result;
                  applied[i] = blocks;
                }
              } catch (error) {
                console.warn("\u89D2\u8272\u5361 MVU \u89E3\u6790\u5931\u8D25", i, error instanceof Error ? error.name : error);
              }
            } else {
              base.schema = m.strict && rules ? clone(rules) : rules;
              let context = snapshot;
              if (text.includes("{{")) {
                const rows = messages.slice(0, i);
                rows.push({ ...m, data: { ...m.data, stat_data: before } });
                context = { ...snapshot, messages: rows };
              }
              if (hooks) {
                const data = { ...i === 0 ? extras : void 0, ...m.data, ...base };
                updated = (yield ops.applyMessageUpdate(data, clone(data), text, i, context, applied, blocks)) || void 0;
                ops.notifiedUpdate.add(m);
                if (m.strict && !applied[i]) updated = void 0;
              } else {
                ops.applyPlain(base, text, i, context, applied, blocks);
                if (applied[i]) updated = base;
              }
              if (updated) {
                stat = updated.stat_data;
                rules = updated.schema;
              }
            }
          }
          if (m.data.stat_data !== void 0) {
            try {
              stat = ops.validate(m.data.stat_data, i);
            } catch {
              m.data = { ...m.data };
              delete m.data.stat_data;
            }
          }
          if (stat === void 0) continue;
          if (stat !== before && !window._?.isEqual(before, stat)) changes[i] = stat;
          if (i === 0 && extras) ops.notifiedInit.add(m);
          m.data = { ...i === 0 ? extras : void 0, ...m.data, stat_data: stat };
          if (updated?.delta_data || updated?.display_data) {
            const derived = { delta_data: updated.delta_data, display_data: updated.display_data };
            details[i] = derived;
            for (const [key, value] of Object.entries(derived)) {
              if (value) Object.defineProperty(m.data, key, { value, writable: true, configurable: true });
            }
          }
        }
        if (initialBlocks?.length) applied[0] = [...applied[0] ?? [], ...initialBlocks];
        if (Object.keys(details).length) changes.details = details;
        if (Object.keys(applied).length) changes.applied = applied;
        history = { inputs, provider, hooks, schema, raw, rows: messages.slice(), frames: changes, stat, rules };
        return changes;
      }
      const steps = replay();
      const first = steps.next();
      if (first.done) return first.value;
      return (async () => {
        let step = first;
        while (!step.done) {
          let result;
          try {
            result = await step.value;
          } catch (error) {
            step = steps.throw(error);
            continue;
          }
          step = steps.next(result);
        }
        return step.value;
      })();
    }
    return prepare;
  }

  // src/runtime.ts
  function createTavernRuntime(initialState, messageId, post, eventsFactory) {
    let disposed = false;
    let observer;
    const globals = window;
    let state = initialState;
    const clone = (value) => JSON.parse(JSON.stringify(value));
    const getLastMessageId = () => state.messages.length - 1;
    const getCurrentMessageId = () => messageId == null ? getLastMessageId() : state.messages.findIndex((m) => m.id === messageId);
    const currentMessage = () => ({ type: "message", message_id: getCurrentMessageId() });
    const index = (n) => Number(n) < 0 ? state.messages.length + Number(n) : Number(n);
    const bus = eventsFactory();
    const { events, iframeEvents, listeners, eventsFor, eventApi, eventEmit, duringGenerating } = bus;
    const { eventOnce } = eventApi;
    const getIframeName = () => window.getScriptId ? "TH-script--" + (window.getScriptName ? window.getScriptName() : "") + "--" + window.getScriptId() : "TH-message--" + getCurrentMessageId() + "--0";
    if (!globals.YAML && window.jsyaml) {
      globals.YAML = {
        parse: (text, options) => window.jsyaml.load(text, options),
        stringify: (value, a, b) => {
          const options = b && typeof b === "object" ? b : a && typeof a === "object" ? a : null;
          const opts = { lineWidth: -1, noRefs: true };
          if (options && (options.defaultStringType === "QUOTE_DOUBLE" || options.forceQuotes)) {
            opts.forceQuotes = true;
            opts.quotingType = '"';
          }
          return window.jsyaml.dump(value, opts);
        }
      };
    }
    if (!globals.toastr) {
      const notify = (level, message, title) => {
        const text = title ? "[" + title + "] " + message : String(message == null ? "" : message);
        console[level](text);
      };
      globals.toastr = {
        options: {},
        info: (msg, title) => notify("info", msg, title),
        success: (msg, title) => notify("info", msg, title),
        warning: (msg, title) => notify("warn", msg, title),
        error: (msg, title) => notify("error", msg, title),
        clear() {
        },
        remove() {
        }
      };
    }
    function errorCatched(fn) {
      function report(error) {
        console.error(error instanceof Error ? error.stack : error);
        throw error;
      }
      return function(...args) {
        try {
          const result = fn.apply(this, args);
          return result && typeof result.then === "function" ? result.then(void 0, report) : result;
        } catch (error) {
          report(error);
        }
      };
    }
    let workerRelay = false;
    function emitToChat(name, ...args) {
      if (disposed) return Promise.resolve();
      if (workerRelay || state.relay) post({ signal: ["__lwRelay", bus.source, name, ...args] });
      return eventEmit(name, ...args);
    }
    if (messageId == null && window.document && typeof window.CSSStyleSheet?.prototype.replaceSync === "function") {
      const icons = new CSSStyleSheet();
      icons.replaceSync(":where(button svg) { will-change: transform }");
      document.adoptedStyleSheets = [...document.adoptedStyleSheets, icons];
      observer = new MutationObserver((records) => {
        for (const record of records) for (const node of record.addedNodes) {
          const root = node.shadowRoot;
          if (root && !root.adoptedStyleSheets.includes(icons)) root.adoptedStyleSheets = [...root.adoptedStyleSheets, icons];
        }
      });
      observer.observe(document.documentElement, { childList: true, subtree: true });
    }
    function initializeGlobal(name, value) {
      globals[name] = value;
      eventEmit("global_" + name + "_initialized");
    }
    async function waitGlobalInitialized(name) {
      if (globals[name] === void 0) await new Promise((resolve) => eventOnce("global_" + name + "_initialized", () => resolve()));
      return globals[name];
    }
    let pending, creating = 0;
    function flush() {
      if (!pending || creating) return;
      const batch = pending;
      pending = void 0;
      post(batch);
    }
    async function created(at, rows) {
      creating++;
      try {
        for (const [offset, row] of rows.entries()) {
          const user = row.role === "user";
          const i = at + offset;
          await eventEmit(user ? events.MESSAGE_SENT : events.MESSAGE_RECEIVED, i, "extension");
          await eventEmit(user ? events.USER_MESSAGE_RENDERED : events.CHARACTER_MESSAGE_RENDERED, i);
        }
      } finally {
        creating--;
        Promise.resolve().then(() => Promise.resolve().then(flush));
      }
    }
    function action() {
      if (disposed) return {};
      if (!pending) {
        pending = {};
        Promise.resolve().then(() => {
          if (pending?.send && !pending.trigger) Promise.resolve().then(flush);
          else flush();
        });
      }
      return pending;
    }
    function messageIndex(option, writing = false) {
      const id = option.message_id;
      const latest = id == null || id === "latest";
      let i = latest ? getLastMessageId() : index(id);
      if (latest && !writing) while (i >= 0 && state.messages[i].is_hidden) i--;
      if (latest && !writing && i < 0) return -1;
      if (!state.messages[i]) throw new RangeError("\u65E0\u6548\u7684\u6D88\u606F\u697C\u5C42");
      return i;
    }
    let beforeWrite, messageRevision = 0;
    function splice(at, remove, rows) {
      if (!beforeWrite) {
        beforeWrite = state;
        state = { ...state, messages: state.messages.slice() };
      }
      state.messages.splice(at, remove, ...rows);
      messageRevision++;
    }
    function boot(helper, mvu, generation) {
      let ready = false;
      async function receive(name, ...args) {
        if (disposed) return;
        if (name === "pagehide") {
          disposed = true;
          pending = void 0;
          observer?.disconnect();
          generation.dispose();
        }
        if (name === events.CHAT_COMPLETION_SETTINGS_READY) {
          const request = args[0];
          const ready2 = { chat: request.messages, dryRun: false };
          await eventEmit(events.CHAT_COMPLETION_PROMPT_READY, ready2);
          const data = { prompt: ready2.chat };
          await eventEmit(events.GENERATE_AFTER_DATA, data, false);
          request.messages = data.prompt;
        }
        await bus.receive(name, ...args);
      }
      if (window.document) window.addEventListener("pagehide", () => receive("pagehide"), { once: true });
      function mountInput() {
        if (typeof document !== "undefined" && !document.querySelector("#send_form, #send_textarea, #send_but")) {
          const form = document.createElement("form");
          form.id = "send_form";
          form.hidden = true;
          form.innerHTML = '<textarea id="send_textarea"></textarea><button id="send_but" type="submit"></button>';
          const input = form.querySelector("textarea");
          input.addEventListener("input", () => helper.fill(input.value));
          form.onsubmit = (e) => {
            e.preventDefault();
            if (messageId != null || !Array.isArray(globals.__lwCardModules)) return helper.fill(input.value);
            const text = input.value.trim();
            if (!text) return;
            const batch = action();
            delete batch.draft;
            batch.send = text;
            batch.trigger = true;
            input.value = "";
          };
          document.body.appendChild(form);
        }
      }
      window.addEventListener("DOMContentLoaded", async () => {
        if (ready || disposed) return;
        ready = true;
        mountInput();
        if (Array.isArray(globals.__lwCardModules)) await Promise.all(globals.__lwCardModules);
        if (disposed) return;
        if (messageId != null) await eventEmit(iframeEvents.MESSAGE_IFRAME_RENDER_STARTED, getIframeName());
        await eventEmit(events.SETTINGS_LOADED);
        await eventEmit(events.APP_READY);
        await eventEmit(events.CHAT_CHANGED, state.chatId);
        if (messageId == null) for (const event of state.changes || []) await eventEmit(...event);
        await mvu?.onDomReady();
        if (state.swipes && !state.changes) await eventEmit(events.MESSAGE_SWIPED, 0);
        if (messageId != null) {
          await eventEmit(events.CHARACTER_MESSAGE_RENDERED, getCurrentMessageId());
          await eventEmit(iframeEvents.MESSAGE_IFRAME_RENDER_ENDED, getIframeName());
        }
      }, { once: true });
      async function apply(next) {
        if (disposed) return;
        const prev = beforeWrite || state;
        const local = beforeWrite && state;
        beforeWrite = void 0;
        const switched = prev.chatId !== next.chatId;
        if (switched) {
          pending = void 0;
          generation.cancelPending();
        }
        const prepared = mvu && mvu.prepare(next);
        if (prepared) await prepared;
        if (disposed) return;
        state = next;
        update.syncDisplay?.();
        if (prev.preset !== next.preset) await eventEmit(events.PRESET_CHANGED, { apiId: "openai", name: next.preset });
        if (prev.model !== next.model) await eventEmit(events.CHATCOMPLETION_MODEL_CHANGED, next.model);
        if (switched) {
          await eventEmit(events.CHAT_CHANGED, next.chatId);
          return;
        }
        if (next.messages.length < prev.messages.length) await eventEmit(events.MESSAGE_DELETED, next.messages.length);
        for (const [i, m] of next.messages.entries()) {
          const old = prev.messages[i];
          const before = old || prev.messages[prev.messages.length - 1];
          if (mvu && !m.stopped && (messageId == null || m.id === messageId || i === getLastMessageId()) && before && JSON.stringify(before.data) !== JSON.stringify(m.data)) {
            await mvu.onMessageDataChange(m, before, i);
          }
          if (old && (m.swipe_id ?? (i === 0 ? next.swipe : 0) ?? 0) !== (old.swipe_id ?? (i === 0 ? prev.swipe : 0) ?? 0)) {
            await eventEmit(events.MESSAGE_SWIPED, i);
            continue;
          }
          if (old && old.id === m.id && old.text === m.text && old.is_hidden === m.is_hidden) continue;
          if (m.stopped) continue;
          const added = local?.messages[i];
          if (added?.announced && added.text === m.text && added.user === m.user) continue;
          if (old && old.id === m.id) {
            await eventEmit(events.MESSAGE_EDITED, i);
            await eventEmit(events.MESSAGE_UPDATED, i);
          } else if (m.user) await eventEmit(events.MESSAGE_SENT, i);
          else await eventEmit(events.MESSAGE_RECEIVED, i, m.origin || bus.generationType);
          await eventEmit(m.user ? events.USER_MESSAGE_RENDERED : events.CHARACTER_MESSAGE_RENDERED, i);
        }
      }
      let tail;
      const update = (next) => {
        const job = tail ? tail.then(() => apply(next)) : apply(next);
        const done = () => {
          if (tail === completed) tail = void 0;
        };
        const completed = tail = job.then(done, done);
        return job;
      };
      let activation;
      update.mountInput = mountInput;
      update.activate = () => activation ?? (activation = disposed || !mvu ? Promise.resolve() : mvu.activate());
      update.scriptApi = helper.scriptApi;
      update.emit = receive;
      update.enableRelay = () => {
        workerRelay = true;
      };
      update.frames = () => mvu ? mvu.frames() : {};
      update.validate = (messages) => mvu ? mvu.validateMessages(messages) : true;
      return update;
    }
    return {
      get state() {
        return state;
      },
      get messageRevision() {
        return messageRevision;
      },
      messageId,
      splice,
      created,
      clone,
      index,
      getCurrentMessageId,
      getLastMessageId,
      currentMessage,
      messageIndex,
      events,
      iframeEvents,
      getIframeName,
      listeners,
      errorCatched,
      eventsFor,
      ...eventApi,
      eventEmit,
      emitToChat,
      duringGenerating,
      onInternal: bus.onInternal,
      initializeGlobal,
      waitGlobalInitialized,
      action,
      boot,
      validateStat: (stat) => stat,
      messageVariables: void 0
    };
  }

  // src/messages.ts
  function createMessages(rt, variables, expand) {
    const { clone, index, action, getLastMessageId } = rt;
    const roleOf = (m) => m.role ?? (m.user ? "user" : "assistant");
    const same = (a, b) => window._?.isEqual?.(a, b) ?? JSON.stringify(a) === JSON.stringify(b);
    const clamp = (i, max) => Math.max(0, Math.min(i, max));
    function variants(m, i) {
      const opening = i === 0 && !m.swipes ? rt.state.swipes : void 0;
      const swipe_id = m.swipe_id ?? (opening ? rt.state.swipe : 0) ?? 0;
      const swipes = (m.swipes ?? opening ?? [m.text]).slice();
      swipes[swipe_id] = m.text;
      const swipes_data = swipes.map((_, n) => n === swipe_id ? rt.messageVariables?.({ type: "message", message_id: i }) ?? clone(m.data) : clone(m.swipes_data?.[n] ?? {}));
      const swipes_info = swipes.map((_, n) => clone((n === swipe_id ? m.extra : m.swipes_info?.[n]) ?? {}));
      return { swipe_id, swipes, swipes_data, swipes_info };
    }
    function getChatMessages(range = "all", options) {
      return readRows(expand(String(range)), options);
    }
    function readRows(range, options = {}) {
      const spec = range.trim();
      const match = /^(-?\d+)(?:\s*-\s*(-?\d+))?$/.exec(spec);
      if (!match && spec !== "all") return [];
      const last = getLastMessageId();
      const a = match ? clamp(index(match[1]), last) : 0;
      const b = match ? clamp(index(match[2] ?? match[1]), last) : last;
      const result = [];
      for (let i = Math.min(a, b); i <= Math.max(a, b); i++) {
        const m = rt.state.messages[i];
        if (!m) continue;
        const role = roleOf(m), is_hidden = !!m.is_hidden;
        if (options.role && options.role !== "all" && options.role !== role) continue;
        if (options.hide_state && options.hide_state !== "all" && options.hide_state === "hidden" !== is_hidden) continue;
        const row = { message_id: i, name: m.name, role, is_hidden };
        const { swipe_id, swipes, swipes_data, swipes_info } = variants(m, i);
        const common = { ...row, swipe_id, swipes, swipes_data };
        result.push(options.include_swipes ? { ...common, swipes_info } : { ...common, message: m.text ?? "", data: swipes_data[swipe_id], extra: swipes_info[swipe_id] });
      }
      return result;
    }
    function edits() {
      const batch = action();
      if (typeof batch.send === "string") {
        batch.send = [{ at: getLastMessageId(), remove: 0, rows: [{ role: "user", text: batch.send }] }];
      }
      batch.send ?? (batch.send = []);
      return batch.send;
    }
    function spliceRows(at, remove, rows) {
      const messages = rt.state.messages;
      const old = remove === 1 && rows.length === 1 ? messages[at] : void 0;
      const next = rows.map((row, offset) => {
        const m = { ...old, ...clone(row) };
        if (!["user", "assistant", "system"].includes(m.role) || typeof m.text !== "string") throw Error("\u65E0\u6548\u7684\u6D88\u606F");
        const user = m.role === "user";
        const name = m.name ?? (user ? rt.state.user : m.role === "system" ? "system" : rt.state.character);
        const data = m.data ?? {};
        if (row.data?.stat_data !== void 0) data.stat_data = rt.validateStat(data.stat_data, at + offset);
        return { ...m, text: m.text, user, name, data };
      });
      const batch = action();
      if (batch.messages) {
        const shifted = {};
        for (const [key, value] of Object.entries(batch.messages)) {
          const i = Number(key);
          if (i < at || i >= at + remove) shifted[i < at ? i : i + rows.length - remove] = value;
          else if (next.length && !rows[0].data) shifted[i] = value;
        }
        batch.messages = shifted;
      }
      if (batch.send == null && at === messages.length && !remove && rows.length === 1 && rows[0].role === "user" && Object.keys(rows[0]).every((k) => k === "role" || k === "text")) batch.send = rows[0].text;
      else edits().push({ at, remove, rows });
      rt.splice(at, remove, next);
    }
    function createRows(messages, options = {}) {
      const n = rt.state.messages.length;
      const target = options.insert_at ?? options.insert_before ?? "end";
      const at = target === "end" ? n : clamp(index(target), n);
      if (!Number.isInteger(at)) throw Error("\u65E0\u6548\u7684\u63D2\u5165\u697C\u5C42");
      if (messages.length) spliceRows(at, 0, messages.map(({ role, message, content, name, is_hidden, data, extra }) => clone({ role, text: message ?? content, name, is_hidden, data, extra })));
      return at;
    }
    function createChatMessages(messages, options) {
      const at = createRows(messages, options);
      for (let i = at; i < at + messages.length; i++) rt.state.messages[i].announced = true;
      return rt.created(at, messages);
    }
    async function deleteChatMessages(ids) {
      for (const i of [...new Set(ids.map(index))].sort((a, b) => b - a)) {
        if (rt.state.messages[i]) spliceRows(i, 1, []);
      }
    }
    async function setChatMessages(changes) {
      const merged = /* @__PURE__ */ new Map();
      for (const row of changes) {
        const i = index(row.message_id);
        if (rt.state.messages[i]) merged.set(i, { ...merged.get(i), ...row });
      }
      for (const [i, row] of merged) {
        const m = rt.state.messages[i];
        const { message, role, name, is_hidden, data, extra, swipe_id } = row;
        if (i === 0 && !m.swipes && swipe_id != null && rt.state.swipes?.[swipe_id] != null && Object.keys(row).length === 2) {
          if (swipe_id === rt.state.swipe) continue;
          const { swipes, swipes_data, swipes_info } = variants(m, i);
          action().opening = swipe_id;
          rt.splice(i, 1, [{
            ...m,
            swipe_id,
            swipes_data,
            swipes_info,
            text: swipes[swipe_id],
            data: swipes_data[swipe_id],
            extra: swipes_info[swipe_id]
          }]);
          rt.state.swipe = swipe_id;
          continue;
        }
        if (data && Object.keys(row).length === 2) {
          variables.replaceVariables(data, { type: "message", message_id: i });
          continue;
        }
        const patch = { role: role ?? roleOf(m), name, is_hidden, text: message, data, extra };
        let currentData = m.data;
        if (swipe_id != null || row.swipes || row.swipes_data || row.swipes_info) {
          const current = variants(m, i);
          currentData = current.swipes_data[current.swipe_id];
          const size = Math.max(row.swipes?.length ?? 0, row.swipes_data?.length ?? 0, row.swipes_info?.length ?? 0) || current.swipes.length;
          const id = patch.swipe_id = clamp(swipe_id ?? current.swipe_id, size - 1);
          patch.swipes = Array.from({ length: size }, (_, n) => (row.swipes ?? current.swipes)[n] ?? "");
          patch.swipes_data = Array.from({ length: size }, (_, n) => (row.swipes_data ?? current.swipes_data)[n] ?? {});
          patch.swipes_info = Array.from({ length: size }, (_, n) => (row.swipes_info ?? current.swipes_info)[n] ?? {});
          patch.text = patch.swipes[id] = message ?? patch.swipes[id];
          patch.data = patch.swipes_data[id] = data ?? patch.swipes_data[id];
          patch.extra = patch.swipes_info[id] = extra ?? patch.swipes_info[id];
          if (id === current.swipe_id && size === current.swipes.length && patch.swipes.every((s, n) => n === id || s === current.swipes[n] && same(patch.swipes_data[n], current.swipes_data[n]) && same(patch.swipes_info[n], current.swipes_info[n]))) {
            delete patch.swipe_id;
            delete patch.swipes;
            delete patch.swipes_data;
            delete patch.swipes_info;
          }
        }
        if (patch.name === m.name) delete patch.name;
        if (patch.is_hidden === !!m.is_hidden) delete patch.is_hidden;
        if (patch.text === m.text) delete patch.text;
        if (patch.extra && same(patch.extra, m.extra ?? {})) delete patch.extra;
        if (patch.data && same(patch.data, currentData)) delete patch.data;
        if (!patch.swipes && patch.role === roleOf(m) && patch.name == null && patch.is_hidden == null && patch.text == null && patch.extra == null) {
          if (patch.data) variables.replaceVariables(patch.data, { type: "message", message_id: i });
          continue;
        }
        if (!patch.swipes && patch.text != null && m.swipes) {
          patch.swipes = m.swipes.slice();
          patch.swipes[m.swipe_id ?? 0] = patch.text;
        }
        spliceRows(i, 1, [clone(patch)]);
      }
    }
    async function rotateChatMessages(at, middle, end) {
      if ((rt.state.hostApi ?? 1) < 3) throw Error("\u8BF7\u5347\u7EA7\u5E94\u7528\u4EE5\u4F7F\u7528\u697C\u5C42\u65CB\u8F6C");
      const list = rt.state.messages;
      if (![at, middle, end].every(Number.isInteger) || at < 0 || at > middle || middle > end || end > list.length) {
        throw RangeError("\u65E0\u6548\u7684\u65CB\u8F6C\u8303\u56F4");
      }
      if (at === middle || middle === end) return;
      const batch = rt.action();
      edits().push({ at, middle, end, remove: 0, rows: [] });
      if (batch.messages) {
        const data = batch.messages;
        batch.messages = Object.fromEntries(Object.entries(data).map(([key, value]) => {
          const i = Number(key);
          return [i < at || i >= end ? i : i < middle ? i + end - middle : i - middle + at, value];
        }));
      }
      rt.splice(at, end - at, [...list.slice(middle, end), ...list.slice(at, middle)]);
    }
    return {
      readRows,
      createRows,
      variants,
      api: { getChatMessages, createChatMessages, setChatMessages, deleteChatMessages, rotateChatMessages }
    };
  }

  // src/variables.ts
  function createVariables(rt) {
    const { clone, action, messageIndex } = rt;
    const schemas = /* @__PURE__ */ new Map();
    function registerVariableSchema(schema, { type } = {}) {
      if (typeof schema?.safeParse !== "function") throw TypeError("\u9700\u8981 Zod Schema");
      if (type && ["global", "preset", "character", "chat", "message"].includes(type)) schemas.set(type, schema);
    }
    function scopeKey({ type, script_id }) {
      if (type === "script") return "script:" + (script_id || window.getScriptId?.() || "");
      if (type === "global" || type === "character" || type === "preset") return type;
      throw Error("\u672A\u77E5\u7684\u53D8\u91CF\u8303\u56F4");
    }
    function extensionKey(option) {
      if (!option.extension_id) throw Error("\u7F3A\u5C11\u6269\u5C55 ID");
      return option.extension_id;
    }
    function getVariables(option = {}) {
      const { state } = rt;
      if (option.type === "message") return clone(state.messages[messageIndex(option)]?.data ?? {});
      if (option.type === "extension") {
        const settings = state.scopes?.character?.extensionSettings;
        const key = extensionKey(option);
        return clone(settings?.[key] ?? {});
      }
      if (option.type && option.type !== "chat") {
        const key = scopeKey(option);
        return clone(state.scopes?.[key] ?? {});
      }
      return clone(state.variables);
    }
    function replaceVariables(value, option = {}) {
      var _a, _b, _c;
      const { state } = rt;
      if (!value || typeof value !== "object" || Array.isArray(value)) throw new TypeError("\u53D8\u91CF\u5E94\u4E3A\u5BF9\u8C61");
      if (option.type === "extension") {
        const character = state.scopes?.character;
        const extensionSettings = { ...character?.extensionSettings, [extensionKey(option)]: value };
        replaceVariables({ ...character, extensionSettings }, { type: "character" });
        return;
      }
      const next = clone(value);
      if (option.type === "message") {
        const i = messageIndex(option, true);
        const current = state.messages[i];
        if (JSON.stringify(current.data) === JSON.stringify(next)) return;
        const data = next.stat_data === void 0 ? next : { ...next, stat_data: rt.validateStat(next.stat_data, i) };
        state.messages = state.messages.slice();
        state.messages[i] = { ...current, data };
        const messages = (_a = action()).messages ?? (_a.messages = {});
        messages[i] = next;
      } else if (option.type && option.type !== "chat") {
        const key = scopeKey(option);
        if (JSON.stringify(state.scopes?.[key] ?? {}) === JSON.stringify(next)) return;
        const scopes = state.scopes ?? (state.scopes = {});
        const pending = (_b = action()).scopes ?? (_b.scopes = {});
        scopes[key] = pending[key] = next;
      } else {
        for (const key of /* @__PURE__ */ new Set([...Object.keys(state.variables), ...Object.keys(next)])) {
          if (JSON.stringify(state.variables[key]) !== JSON.stringify(next[key])) {
            const changes = (_c = action()).chat ?? (_c.chat = /* @__PURE__ */ Object.create(null));
            changes[key] = Object.prototype.hasOwnProperty.call(next, key) ? next[key] : null;
          }
        }
        state.variables = next;
      }
    }
    function allVariables(id) {
      const result = { ...getVariables({ type: "global" }), ...getVariables({ type: "character" }) };
      if (id) Object.assign(result, getVariables({ type: "script", script_id: id }));
      Object.assign(result, rt.state.variables);
      if (!id && rt.messageId != null) {
        const end = rt.getCurrentMessageId();
        for (let i = 0; i <= end; i++) Object.assign(result, rt.state.messages[i].data);
      }
      return clone(result);
    }
    function merge(target, source) {
      return window._ ? window._.mergeWith(target, source, (_, rhs) => Array.isArray(rhs) ? rhs : void 0) : Object.assign(target, source);
    }
    function api(id) {
      const owner = () => id ?? window.getScriptId?.();
      const local = (option) => option?.type === "script" && !option.script_id ? { ...option, script_id: owner() } : option;
      function updateVariablesWith(fn, option) {
        const target = local(option);
        const chat = rt.state.chatId;
        const result = fn(getVariables(target));
        function save(value) {
          if (rt.state.chatId !== chat) throw Error("\u4F1A\u8BDD\u5DF2\u5207\u6362\uFF0C\u53D8\u91CF\u672A\u4FDD\u5B58");
          replaceVariables(value, target);
          return value;
        }
        return typeof result?.then === "function" ? result.then(save) : save(result);
      }
      function deleteVariable(key, option) {
        const target = local(option);
        const variables = getVariables(target);
        const delete_occurred = window._ ? window._.has(variables, key) && window._.unset(variables, key) : Object.prototype.hasOwnProperty.call(variables, key) && delete variables[key];
        if (delete_occurred) replaceVariables(variables, target);
        return { variables, delete_occurred };
      }
      return {
        registerVariableSchema,
        updateVariablesWith,
        deleteVariable,
        getAllVariables: () => allVariables(owner()),
        getVariables: (option) => getVariables(local(option)),
        replaceVariables: (value, option) => replaceVariables(value, local(option)),
        insertOrAssignVariables: (value, option) => updateVariablesWith((old) => merge(old, clone(value)), option),
        insertVariables: (value, option) => updateVariablesWith((old) => merge(clone(value), old), option)
      };
    }
    function variable(op, key, value, global, args = {}, snapshot) {
      if (!key) throw Error("\u7F3A\u5C11\u53D8\u91CF\u540D");
      const state = snapshot ?? rt.state;
      const vars = global ? state.scopes?.global ?? {} : state.variables ?? {};
      const own = Object.prototype.hasOwnProperty.call(vars, key);
      if (op === "has" || op === "exists") return own;
      let old = own ? vars[key] : void 0;
      let result = value;
      if (args.index !== void 0 && (op === "get" || op === "set")) {
        const index = isNaN(Number(args.index)) ? String(args.index) : Number(args.index);
        const typed = old !== null && typeof old === "object";
        try {
          const obj = typed ? clone(old) : JSON.parse(String(old ?? "null")) ?? (typeof index === "number" ? [] : {});
          if (op === "get") {
            old = obj[index];
            if (typeof old === "object") old = JSON.stringify(old);
          } else {
            obj[index] = args.as === "number" ? Number(value) : args.as === "boolean" ? /^(true|1|yes|on)$/i.test(String(value)) : value;
            value = typed ? obj : JSON.stringify(obj);
          }
        } catch {
          return op === "get" ? old ?? "" : value;
        }
      }
      const current = typeof old === "string" && !old.trim() || isNaN(Number(old)) ? old ?? "" : Number(old);
      if (op === "get") return current;
      if (["add", "inc", "dec"].includes(op)) {
        const delta = op === "add" ? value : op === "inc" ? 1 : -1;
        let array = old;
        if (typeof current === "string" && current.trimStart().startsWith("[")) {
          try {
            array = JSON.parse(current);
          } catch {
          }
        }
        if (Array.isArray(array)) {
          result = [...array, delta];
          value = Array.isArray(old) ? result : JSON.stringify(result);
        } else result = value = isNaN(Number(current)) || isNaN(Number(delta)) ? String(current || "") + String(delta) : Number(current) + Number(delta);
      }
      const next = { ...vars, [key]: value };
      if (op === "flush" || op === "delete") {
        delete next[key];
        result = "";
      }
      if (!snapshot) replaceVariables(next, { type: global ? "global" : "chat" });
      else if (global) snapshot.scopes = { ...snapshot.scopes, global: next };
      else snapshot.variables = next;
      return result;
    }
    return { api, variable, getVariables, replaceVariables };
  }

  // src/worldbooks.ts
  function createWorldbooks(rt) {
    const booksOf = (source) => (rt.state.books ?? []).filter((b) => b.sources.includes(source)).map((b) => b.name);
    function getCharWorldbookNames(character = "current") {
      if (!["current", rt.state.character, rt.state.avatar].includes(character)) throw Error("\u4EC5\u53EF\u8BFB\u53D6\u5F53\u524D\u89D2\u8272\u7684\u4E16\u754C\u4E66");
      const [primary = null, ...additional] = booksOf("Character");
      return { primary, additional };
    }
    const getGlobalWorldbookNames = () => booksOf("Global");
    function getChatWorldbookName(chat = "current") {
      if (chat !== "current") throw Error("\u4EC5\u652F\u6301\u5F53\u524D\u4F1A\u8BDD");
      return booksOf("Chat")[0] ?? null;
    }
    async function rebindChatWorldbook(chat, name) {
      if (rt.messageId != null) throw Error("\u4EC5\u89D2\u8272\u811A\u672C\u53EF\u5173\u8054\u4F1A\u8BDD\u4E16\u754C\u4E66");
      const previous = getChatWorldbookName(chat);
      if (previous === name) return;
      const next = name === null ? null : linkedBook(name);
      if (previous) {
        const old = linkedBook(previous);
        old.sources = old.sources.filter((s) => s !== "Chat");
      }
      next?.sources.push("Chat");
      rt.action().chatBook = { name, create: false };
    }
    async function getOrCreateChatWorldbook(chat, name) {
      var _a;
      const previous = getChatWorldbookName(chat);
      if (previous) return previous;
      if (rt.messageId != null) throw Error("\u4EC5\u89D2\u8272\u811A\u672C\u53EF\u521B\u5EFA\u4F1A\u8BDD\u4E16\u754C\u4E66");
      name = name?.trim() || rt.state.character + " \xB7 " + rt.state.chatId;
      if (getWorldbookNames().includes(name)) await rebindChatWorldbook(chat, name);
      else {
        const books = (_a = rt.state).books ?? (_a.books = []);
        books.push({ name, sources: ["Chat"], entries: [] });
        rt.action().chatBook = { name, create: true };
      }
      return name;
    }
    const getWorldbookNames = () => (rt.state.books ?? []).map((b) => b.name);
    function linkedBook(name) {
      const book = rt.state.books?.find((b) => b.name === name);
      if (!book?.entries) throw Error("\u672A\u5173\u8054\u6B64\u4E16\u754C\u4E66");
      return book;
    }
    const positions = [
      "before_character_definition",
      "after_character_definition",
      "before_author_note",
      "after_author_note",
      "at_depth",
      "before_example_messages",
      "after_example_messages",
      "outlet"
    ];
    function worldInfo(name) {
      const book = rt.state.books?.find((b) => b.name === name);
      if (!book?.entries) return null;
      return { entries: Object.fromEntries(book.entries.map((row, displayIndex) => {
        const { strategy, position, recursion } = row;
        return [row.uid, {
          uid: row.uid,
          displayIndex,
          comment: row.name,
          content: row.content,
          disable: !row.enabled,
          key: strategy.keys.map(String),
          keysecondary: strategy.keys_secondary.keys.map(String),
          selectiveLogic: ["and_any", "not_all", "not_any", "and_all"].indexOf(strategy.keys_secondary.logic),
          constant: strategy.type === "constant",
          selective: strategy.type === "selective",
          vectorized: strategy.type === "vectorized",
          scanDepth: strategy.scan_depth === "same_as_global" ? null : strategy.scan_depth,
          position: positions.indexOf(position.type),
          role: ["system", "user", "assistant"].indexOf(position.role),
          order: position.order,
          depth: position.depth,
          probability: row.probability,
          useProbability: true,
          excludeRecursion: recursion.prevent_incoming,
          preventRecursion: recursion.prevent_outgoing,
          delayUntilRecursion: recursion.delay_until ?? false,
          ...row.effect,
          group: row.group ?? "",
          groupOverride: row.groupOverride ?? false,
          groupWeight: row.groupWeight ?? 100,
          caseSensitive: row.caseSensitive ?? null,
          matchWholeWords: row.matchWholeWords ?? null,
          outletName: row.outletName ?? "",
          extra: row.extra && rt.clone(row.extra)
        }];
      })) };
    }
    async function saveWorldInfo(name, info) {
      await replaceWorldbook(name, Object.values(info.entries).map((row) => ({
        uid: row.uid,
        name: row.comment,
        content: row.content,
        enabled: !row.disable,
        strategy: {
          type: row.constant ? "constant" : row.vectorized ? "vectorized" : "selective",
          keys: row.key,
          keys_secondary: { keys: row.keysecondary, logic: ["and_any", "not_all", "not_any", "and_all"][row.selectiveLogic] },
          scan_depth: row.scanDepth ?? "same_as_global"
        },
        position: {
          type: positions[row.position],
          role: ["system", "user", "assistant"][row.role],
          order: row.order,
          depth: row.depth
        },
        probability: row.useProbability ? row.probability : 100,
        recursion: {
          prevent_incoming: row.excludeRecursion,
          prevent_outgoing: row.preventRecursion,
          delay_until: Number(row.delayUntilRecursion) || null
        },
        effect: { sticky: row.sticky, cooldown: row.cooldown, delay: row.delay },
        group: row.group,
        groupOverride: row.groupOverride,
        groupWeight: row.groupWeight,
        caseSensitive: row.caseSensitive ?? void 0,
        matchWholeWords: row.matchWholeWords ?? void 0,
        outletName: row.outletName,
        extra: row.extra
      })));
    }
    function asKey(key) {
      const pattern = /^\/(.+)\/([a-z]*)$/i.exec(String(key));
      if (pattern) try {
        return new RegExp(pattern[1], pattern[2]);
      } catch {
      }
      return key;
    }
    async function getWorldbook(name) {
      const rows = rt.clone(linkedBook(name).entries);
      for (const row of rows) {
        if (row.strategy?.keys) row.strategy.keys = row.strategy.keys.map(asKey);
        const secondary = row.strategy?.keys_secondary;
        if (secondary?.keys) secondary.keys = secondary.keys.map(asKey);
      }
      return rows;
    }
    async function replaceWorldbook(name, entries) {
      var _a;
      const book = linkedBook(name);
      const reserved = new Set(entries.map((row) => row.uid));
      const ids = /* @__PURE__ */ new Set();
      const rows = entries.map((row) => {
        let uid = row.uid;
        if (uid == null || ids.has(uid)) {
          uid = Math.floor(Math.random() * 2147483647);
          while (reserved.has(uid) || ids.has(uid)) uid = (uid + 1) % 2147483647;
        }
        ids.add(uid);
        const s = row.strategy ?? {}, secondary = s.keys_secondary ?? {};
        return {
          ...row,
          uid,
          name: row.name ?? "",
          enabled: row.enabled ?? true,
          content: row.content ?? "",
          strategy: {
            type: s.type ?? "constant",
            keys: (s.keys ?? []).map(String),
            keys_secondary: { logic: secondary.logic ?? "and_any", keys: (secondary.keys ?? []).map(String) },
            scan_depth: s.scan_depth ?? "same_as_global"
          },
          position: { type: "at_depth", role: "system", depth: 4, order: 100, ...row.position },
          probability: row.probability ?? 100,
          recursion: { prevent_incoming: false, prevent_outgoing: false, delay_until: null, ...row.recursion },
          effect: { sticky: null, cooldown: null, delay: null, ...row.effect }
        };
      });
      const encoded = rt.clone(rows);
      if (JSON.stringify(book.entries) === JSON.stringify(encoded)) return;
      book.entries = encoded;
      const books = (_a = rt.action()).books ?? (_a.books = /* @__PURE__ */ Object.create(null));
      books[name] = encoded;
      await rt.eventEmit(rt.events.WORLDINFO_UPDATED, name, worldInfo(name));
    }
    async function updateWorldbookWith(name, updater) {
      const chat = rt.state.chatId;
      const updated = await updater(await getWorldbook(name));
      if (rt.state.chatId !== chat) throw Error("\u4F1A\u8BDD\u5DF2\u5207\u6362\uFF0C\u4E16\u754C\u4E66\u672A\u4FDD\u5B58");
      await replaceWorldbook(name, updated);
      return getWorldbook(name);
    }
    async function createWorldbookEntries(name, rows) {
      const worldbook = await updateWorldbookWith(name, (old) => [...old, ...rows]);
      return { worldbook, new_entries: worldbook.slice(worldbook.length - rows.length) };
    }
    async function deleteWorldbookEntries(name, predicate) {
      const deleted_entries = [];
      const worldbook = await updateWorldbookWith(name, (old) => old.filter((row, i) => {
        if (!predicate(row, i, old)) return true;
        deleted_entries.push(row);
        return false;
      }));
      return { worldbook, deleted_entries };
    }
    return {
      worldInfo,
      saveWorldInfo,
      api: {
        rebindChatWorldbook,
        getOrCreateChatWorldbook,
        getOrCreateChatLorebook: (name) => getOrCreateChatWorldbook("current", name),
        setChatLorebook: (name) => rebindChatWorldbook("current", name),
        getCharWorldbookNames,
        getChatWorldbookName,
        getGlobalWorldbookNames,
        getWorldbookNames,
        getWorldbook,
        replaceWorldbook,
        updateWorldbookWith,
        createWorldbookEntries,
        deleteWorldbookEntries,
        getCharLorebooks: ({ name } = {}) => getCharWorldbookNames(name),
        getLorebooks: getWorldbookNames,
        getChatLorebook: getChatWorldbookName,
        getLorebookSettings: () => ({ selected_global_lorebooks: getGlobalWorldbookNames() })
      }
    };
  }

  // src/events.ts
  function createEvents() {
    const events = {
      APP_READY: "app_ready",
      CHAT_CHANGED: "chat_id_changed",
      MESSAGE_SENT: "message_sent",
      MESSAGE_RECEIVED: "message_received",
      MESSAGE_EDITED: "message_edited",
      CHARACTER_MESSAGE_RENDERED: "character_message_rendered",
      USER_MESSAGE_RENDERED: "user_message_rendered",
      MESSAGE_UPDATED: "message_updated",
      MESSAGE_DELETED: "message_deleted",
      MESSAGE_SWIPED: "message_swiped",
      MESSAGE_REASONING_EDITED: "message_reasoning_edited",
      MESSAGE_REASONING_DELETED: "message_reasoning_deleted",
      MESSAGE_SWIPE_DELETED: "message_swipe_deleted",
      MORE_MESSAGES_LOADED: "more_messages_loaded",
      GENERATION_AFTER_COMMANDS: "GENERATION_AFTER_COMMANDS",
      GENERATE_AFTER_DATA: "generate_after_data",
      GENERATION_STARTED: "generation_started",
      GENERATION_ENDED: "generation_ended",
      GENERATION_STOPPED: "generation_stopped",
      STREAM_TOKEN_RECEIVED: "stream_token_received",
      CHAT_COMPLETION_SETTINGS_READY: "chat_completion_settings_ready",
      CHAT_COMPLETION_PROMPT_READY: "chat_completion_prompt_ready",
      CHARACTER_EDITED: "character_edited",
      SETTINGS_LOADED: "settings_loaded",
      CHATCOMPLETION_MODEL_CHANGED: "chatcompletion_model_changed",
      SMOOTH_STREAM_TOKEN_RECEIVED: "stream_token_received",
      ONLINE_STATUS_CHANGED: "online_status_changed",
      PRESET_CHANGED: "preset_changed",
      SETTINGS_UPDATED: "settings_updated",
      EXTENSIONS_FIRST_LOAD: "extensions_first_load",
      EXTENSION_SETTINGS_LOADED: "extension_settings_loaded",
      WORLDINFO_UPDATED: "worldinfo_updated",
      WORLDINFO_SETTINGS_UPDATED: "worldinfo_settings_updated",
      WORLDINFO_ENTRIES_LOADED: "worldinfo_entries_loaded",
      WORLDINFO_SCAN_DONE: "worldinfo_scan_done"
    };
    const iframeEvents = {
      MESSAGE_IFRAME_RENDER_STARTED: "message_iframe_render_started",
      MESSAGE_IFRAME_RENDER_ENDED: "message_iframe_render_ended",
      GENERATION_REQUESTED: "js_generation_requested",
      GENERATION_STARTED: "js_generation_started",
      STREAM_TOKEN_RECEIVED_FULLY: "js_stream_token_received_fully",
      STREAM_TOKEN_RECEIVED_INCREMENTALLY: "js_stream_token_received_incrementally",
      REASONING_TOKEN_RECEIVED_FULLY: "js_reasoning_token_received_fully",
      REASONING_TOKEN_RECEIVED_INCREMENTALLY: "js_reasoning_token_received_incrementally",
      GENERATION_ENDED: "js_generation_ended"
    };
    const context = window;
    const listeners = /* @__PURE__ */ new Map();
    const source = Math.random().toString(36).slice(2);
    function eventsFor(owner, scriptName) {
      function remove(name, fn) {
        const entries = listeners.get(name);
        if (!entries) return;
        const id = owner();
        for (const entry of entries) {
          if (entry.id === id && (!fn || entry.fn === fn)) entries.delete(entry);
        }
        if (!entries.size) listeners.delete(name);
      }
      function subscribe(name, fn, once = false, order) {
        if (order) remove(name, fn);
        const entries = listeners.get(name) ?? /* @__PURE__ */ new Set();
        const id = owner();
        const entry = [...entries].find((e) => e.fn === fn && e.id === id) ?? { fn, once, id, script: scriptName === void 0 ? context.getScriptName : () => scriptName };
        if (order === "first") listeners.set(name, /* @__PURE__ */ new Set([entry, ...entries]));
        else listeners.set(name, entries.add(entry));
        return { stop() {
          const current = listeners.get(name);
          if (current?.delete(entry) && !current.size) listeners.delete(name);
        } };
      }
      function clear(fn) {
        for (const name of listeners.keys()) remove(name, fn);
      }
      return {
        eventOn: (name, fn) => subscribe(name, fn),
        eventOnce: (name, fn) => subscribe(name, fn, true),
        eventMakeFirst: (name, fn) => subscribe(name, fn, false, "first"),
        eventMakeLast: (name, fn) => subscribe(name, fn, false, "last"),
        eventRemoveListener: remove,
        eventClearListener: clear,
        eventClearEvent: (name) => remove(name),
        eventClearAll: () => clear()
      };
    }
    let generating = false, generationType = "normal";
    async function eventEmit(name, ...args) {
      if (name === "__lwRelay") {
        if (args.shift() === source) return;
        name = String(args.shift());
      }
      if (name === events.GENERATION_STARTED) {
        generating = true;
        generationType = String(args[0] ?? "normal");
      }
      if (name === events.GENERATION_ENDED || name === events.GENERATION_STOPPED) generating = false;
      const entries = listeners.get(name);
      if (entries) for (const entry of [...entries]) {
        const current = listeners.get(name);
        if (!current?.has(entry)) continue;
        if (entry.once) {
          current.delete(entry);
          if (!current.size) listeners.delete(name);
        }
        const { getScriptId, getScriptName } = context;
        const { fn, script, id } = entry;
        if (script && typeof id === "string") {
          context.getScriptId = () => id;
          context.getScriptName = script;
        }
        try {
          await fn(...args);
        } catch (error) {
          console.error(`lumina:event-error:${script?.() || name} \xB7 ${String(error)}`);
        } finally {
          if (script) Object.assign(context, { getScriptId, getScriptName });
        }
      }
    }
    async function receive(name, ...args) {
      await eventEmit(name, ...args);
      if (name === "pagehide") listeners.clear();
    }
    const internal = /* @__PURE__ */ Symbol();
    return {
      events,
      iframeEvents,
      listeners,
      eventsFor,
      eventEmit,
      receive,
      source,
      eventApi: eventsFor(() => context.getScriptId?.()),
      onInternal: eventsFor(() => internal).eventOn,
      duringGenerating: () => generating,
      get generationType() {
        return generationType;
      }
    };
  }

  // src/macros.ts
  function createMacros(rt, variable, read) {
    const custom = /* @__PURE__ */ new Map();
    const patterns = /* @__PURE__ */ new Map();
    function unregisterMacroLike(regex) {
      patterns.delete(String(regex));
    }
    function registerMacroLike(regex, replace) {
      const key = String(regex);
      patterns.set(key, { regex, replace });
      return { unregister() {
        if (patterns.get(key)?.replace === replace) patterns.delete(key);
      } };
    }
    function expandMacros(text, snapshot, scope) {
      const replay = snapshot && snapshot !== rt.state;
      if (snapshot) snapshot = { ...snapshot };
      const state = snapshot ?? rt.state;
      const list = state.messages ?? [];
      const last = list.length - 1;
      const id = snapshot ? last : rt.getCurrentMessageId();
      const message = list[id];
      const isUser = (row) => row.role ? row.role === "user" : !!row.user;
      function lastByRole(user) {
        for (let i = last; i >= 0; i--) {
          if (list[i].role !== "system" && isUser(list[i]) === user) return list[i].text ?? "";
        }
        return "";
      }
      function token(body, prefix) {
        const [key, ...args] = body.trim().split("::");
        const name = key.trim().toLowerCase();
        const fallback = "{{" + body + "}}";
        const arg = args[0]?.trim();
        if (scope) {
          if (name === "pipe") return scope.pipe;
          if (name === "var") return scope.locals.get(arg)?.value ?? "";
          if (name === "timesindex" && scope.index !== void 0) return String(scope.index);
        }
        const typed = /^(get|format)_(message|chat|character|preset|global)_variable(_quoted)?$/.exec(name);
        if (typed && arg) {
          const type = typed[2];
          const data = !replay ? read(type) : type === "message" ? message?.data ?? {} : type === "chat" ? state.variables : state.scopes?.[type] ?? {};
          const path = window._.unescape(args.join("::").trim());
          const value = window._.get(data, path, null);
          const json = JSON.stringify(value, (k, v) => k.startsWith("$") ? void 0 : v);
          const format = typed[1] === "format";
          const output = typeof value === "string" ? value : !format ? json : window.jsyaml.dump(JSON.parse(json), { forceQuotes: !!typed[3], quotingType: '"', lineWidth: -1, noRefs: true }).trimEnd();
          const indent = prefix.length - prefix.lastIndexOf("\n") - 1;
          return format ? output.replace(/\n/g, "\n" + " ".repeat(indent)) : output;
        }
        const op = /^(set|add|get|inc|dec|has|exists|flush|delete)(global|chat)?var$/.exec(name);
        if (op && arg) {
          const write = op[1] === "set" || op[1] === "add";
          if (write && args.length < 2) return fallback;
          const result = variable(op[1], arg, args.slice(1).join("::"), op[2] === "global", {}, snapshot);
          return write ? "" : String(result);
        }
        if (name === "random" && args.length) {
          const choices = args.length === 1 ? args[0].split(",") : args;
          return choices[Math.floor(Math.random() * choices.length)].trim();
        }
        if (name === "reverse") return [...args.join("::")].reverse().join("");
        if (name.startsWith("//") || name === "noop") return "";
        if (name === "newline") return "\n";
        if (name === "space") return " ";
        if (name === "user") return state.user ?? fallback;
        if (name === "char") return state.character ?? fallback;
        if (name === "chatid") return state.chatId ?? "";
        if (name === "model") return state.model ?? "";
        if (name === "persona") return state.profile?.personaDescription ?? "";
        if (name === "description" || name === "personality" || name === "scenario") return state.profile?.[name] ?? "";
        if (name === "messageid") return String(id);
        if (name === "lastmessageid") return String(last);
        if (name === "lastmessage") return list[last]?.text ?? "";
        if (name === "lastusermessage") return lastByRole(true);
        if (name === "lastcharmessage") return lastByRole(false);
        if (name === "date") return (/* @__PURE__ */ new Date()).toLocaleDateString();
        if (name === "time") return (/* @__PURE__ */ new Date()).toLocaleTimeString();
        const handler = custom.get(name);
        return typeof handler === "function" ? String(handler()) : handler ?? fallback;
      }
      let input = String(text);
      if (patterns.size) {
        const role = message && (message.role ?? (isUser(message) ? "user" : "assistant"));
        const context = message ? { message_id: id, role } : {};
        for (const { regex, replace } of patterns.values()) {
          input = input.replace(regex, (match, ...args) => replace(context, match, ...args));
        }
      }
      const stack = [""];
      let start = 0;
      for (const match of input.matchAll(/\\[{}|"\\]|\{\{|\}\}|<(?:user|char)>/gi)) {
        const part = match[0];
        stack[stack.length - 1] += input.slice(start, match.index);
        start = match.index + part.length;
        if (part === "{{") stack.push("");
        else if (part === "}}" && stack.length > 1) {
          const body = stack.pop();
          const value = token(body, stack[stack.length - 1]);
          stack[stack.length - 1] += value;
        } else if (part.startsWith("<")) stack[stack.length - 1] += token(part.slice(1, -1), "");
        else stack[stack.length - 1] += part.startsWith("\\") && scope ? part.slice(1) : part;
      }
      return stack.join("{{") + input.slice(start);
    }
    return {
      expandMacros,
      registerMacroLike,
      unregisterMacroLike,
      registerMacro(key, value) {
        custom.set(key.toLowerCase(), value);
      },
      unregisterMacro(key) {
        custom.delete(key.toLowerCase());
      }
    };
  }

  // src/slash.ts
  function createSlash(rt, helper, generation) {
    const { variable, macros, readRows } = helper;
    const unquote = (s) => s.startsWith('"') && s.endsWith('"') ? s.slice(1, -1) : s;
    const closure = (s) => s.startsWith("{:") && s.endsWith(":}");
    const truth = (s) => !/^(?:0|false|off|no|null|)$/i.test(s);
    function split(text, words = false) {
      const parts = [];
      let quoted = false, depth = 0, braces = 0, start = 0;
      for (let i = 0; i < text.length; i++) {
        const ch = text[i];
        if (ch === "\\") {
          i++;
          continue;
        }
        if (ch === '"') quoted = !quoted;
        if (quoted) continue;
        const pair = text.slice(i, i + 2);
        if (pair === "{{") {
          braces++;
          i++;
          continue;
        }
        if (braces) {
          if (pair === "}}") {
            braces--;
            i++;
          }
          continue;
        }
        if (pair === "{:") {
          depth++;
          i++;
          continue;
        }
        if (pair === ":}" && depth) {
          depth--;
          i++;
          continue;
        }
        if (!depth && (words ? /\s/.test(ch) : ch === "|")) {
          if (i > start) parts.push(text.slice(start, i));
          start = i + 1;
        }
      }
      if (quoted || depth || braces) throw SyntaxError("\u9152\u9986\u547D\u4EE4\u7684\u5F15\u53F7\u3001\u5B8F\u6216\u95ED\u5305\u672A\u95ED\u5408");
      if (start < text.length) parts.push(text.slice(start));
      return parts;
    }
    function parse(text) {
      return split(text).map((s) => s.trim()).filter(Boolean).map((line) => {
        const match = /^\/(\w[\w-]*|\/|:)(?:\s+([\s\S]*))?$/.exec(line);
        if (!match) throw SyntaxError("\u65E0\u6548\u7684\u9152\u9986\u547D\u4EE4 " + line);
        const name = match[1].toLowerCase().replace(/chatvar$/, "var");
        let raw = match[2] ?? "";
        const args = {};
        for (const word of split(raw, true)) {
          const key = /^(\w+)=/.exec(word);
          if (!key) break;
          args[key[1]] = word.slice(key[0].length);
          raw = raw.slice(word.length).trimStart();
        }
        return { name, args, raw };
      });
    }
    function compare(left, right, rule) {
      if (right === void 0) {
        if (!rule || rule === "not") return rule ? !truth(left) : truth(left);
        throw Error("\u7F3A\u5C11\u53F3\u64CD\u4F5C\u6570");
      }
      const a = Number(left), b = Number(right);
      const equal = isNaN(a) || isNaN(b) ? left.toLowerCase() === right.toLowerCase() : a === b;
      switch (rule ?? "eq") {
        case "eq":
          return equal;
        case "neq":
          return !equal;
        case "lt":
          return a < b;
        case "lte":
          return a <= b;
        case "gt":
          return a > b;
        case "gte":
          return a >= b;
        case "in":
          return left.toLowerCase().includes(right.toLowerCase());
        case "nin":
          return !left.toLowerCase().includes(right.toLowerCase());
        default:
          throw Error("\u672A\u77E5\u7684\u6BD4\u8F83\u89C4\u5219 " + rule);
      }
    }
    const math = {
      add: (xs) => xs.reduce((a, b) => a + b),
      sub: (xs) => xs.reduce((a, b) => a - b),
      mul: (xs) => xs.reduce((a, b) => a * b),
      div: (xs) => xs.reduce((a, b) => a / b),
      mod: ([a, b]) => a % b,
      pow: ([a, b]) => a ** b,
      min: (xs) => Math.min(...xs),
      max: (xs) => Math.max(...xs),
      round: ([a]) => Math.round(a),
      floor: ([a]) => Math.floor(a),
      ceil: ([a]) => Math.ceil(a),
      abs: ([a]) => Math.abs(a),
      sqrt: ([a]) => Math.sqrt(a)
    };
    return function bind(id) {
      const model = generation.api(id);
      async function execute(text, options = {}) {
        const scope = { pipe: "", locals: /* @__PURE__ */ new Map() };
        const result = {
          interrupt: false,
          pipe: "",
          isBreak: false,
          isAborted: false,
          isQuietlyAborted: false,
          abortReason: "",
          isError: false,
          errorMessage: ""
        };
        let remaining = 1e4;
        const expand = (s) => macros.expandMacros(unquote(s), void 0, scope);
        function operand(s) {
          const local = scope.locals.get(s);
          if (local) return local.value;
          for (const global of [false, true]) {
            if (variable("has", s, "", global)) return String(variable("get", s, "", global));
          }
          return s;
        }
        function condition(args) {
          const left = args.left ?? args.a ?? args.x ?? args.first;
          const right = args.right ?? args.b ?? args.y ?? args.second;
          return compare(
            left === void 0 ? scope.pipe : operand(expand(left)),
            right === void 0 ? void 0 : operand(expand(right)),
            args.rule && expand(args.rule)
          );
        }
        function body(raw) {
          if (closure(raw)) return parse(raw.slice(2, -2));
          const saved = scope.locals.get(raw)?.closure;
          if (saved !== void 0) return parse(saved);
          return parse(unquote(raw).replace(/\\(["|])/g, "$1"));
        }
        function tick() {
          if (--remaining < 0) throw Error("STscript \u8D85\u51FA\u6267\u884C\u6B65\u6570\u4E0A\u9650");
        }
        function* run(commands, depth = 0) {
          if (depth > 64) throw Error("STscript \u95ED\u5305\u5D4C\u5957\u8FC7\u6DF1");
          const outer = scope.locals;
          if (depth) scope.locals = new Map(outer);
          yield* commandsInScope(commands, depth);
          scope.locals = outer;
        }
        function* commandsInScope(commands, depth) {
          for (const { name, args: params, raw } of commands) {
            if (result.isAborted || result.isBreak) return;
            tick();
            if (name === "/" || name === "comment") continue;
            if (name === "if" || name === "test") {
              const ok = condition(params);
              if (name === "test") scope.pipe = String(ok);
              else {
                const branch = ok ? raw : params.else;
                if (branch) yield* run(body(branch), depth + 1);
                else scope.pipe = "";
              }
              continue;
            }
            if (name === "times" || name === "while") {
              const count = name === "times" ? split(raw, true)[0] : "";
              const limit = count ? Number(operand(expand(count))) : 0;
              const block = body(raw.slice(count.length).trimStart());
              const outer = scope.index;
              for (let i = 0; name === "times" ? i < limit : condition(params); i++) {
                tick();
                if (name === "times") scope.index = i;
                yield* run(block, depth + 1);
                if (result.isAborted || result.isBreak) {
                  result.isBreak = false;
                  break;
                }
              }
              scope.index = outer;
              continue;
            }
            if (name === "run" || name === ":") {
              yield* run(body(raw), depth + 1);
              continue;
            }
            const args = {};
            for (const [k, v] of Object.entries(params)) args[k] = expand(v);
            if (name === "let" || name === "var") {
              const first = args.key ? "" : split(raw, true)[0] ?? "";
              const key = args.key || expand(first);
              if (!key) throw Error("\u7F3A\u5C11\u5C40\u90E8\u53D8\u91CF\u540D");
              const rest = raw.slice(first.length).trimStart();
              if (name === "let" || rest || args.key) {
                const local = name === "var" ? scope.locals.get(key) ?? { value: "" } : { value: "" };
                local.closure = closure(rest) ? rest.slice(2, -2) : void 0;
                local.value = local.closure !== void 0 ? rest : rest ? expand(rest) : args.key ? scope.pipe : "";
                scope.locals.set(key, local);
              }
              scope.pipe = scope.locals.get(key)?.value ?? "";
              continue;
            }
            const value = raw ? expand(raw) : scope.pipe;
            const cmd = /^(set|add|get|inc|dec|flush|delete|has|exists)(global)?var$/.exec(name);
            if (cmd) {
              const key = args.key || args.name || (["set", "add"].includes(cmd[1]) ? "" : value);
              scope.pipe = String(variable(cmd[1], key, value, !!cmd[2], args));
            } else if (Object.prototype.hasOwnProperty.call(math, name)) {
              const numbers = value.trim().split(/\s+/).map((s) => Number(operand(s)));
              scope.pipe = String(math[name](numbers));
            } else switch (name) {
              case "pass":
                scope.pipe = value;
                break;
              case "echo":
                console.info(value);
                scope.pipe = value;
                break;
              case "upper":
                scope.pipe = value.toUpperCase();
                break;
              case "lower":
                scope.pipe = value.toLowerCase();
                break;
              case "trim":
                scope.pipe = value.trim();
                break;
              case "len": {
                let item;
                try {
                  item = JSON.parse(value);
                } catch {
                }
                scope.pipe = String(Array.isArray(item) ? item.length : value.length);
                break;
              }
              case "messages":
              case "message":
                scope.pipe = readRows(value, { role: args.role, hide_state: truth(args.hidden ?? "on") ? "all" : "visible" }).map((row) => (truth(args.names ?? "") ? row.name + ": " : "") + row.swipes[row.swipe_id]).join("\n");
                break;
              case "input":
              case "setinput":
                helper.fill(value);
                scope.pipe = value;
                break;
              case "trigger":
                rt.action().trigger = true;
                scope.pipe = "";
                break;
              case "send":
              case "sendas":
              case "sys": {
                const role = name === "send" ? "user" : name === "sys" ? "system" : "assistant";
                const at = helper.createRows([{ role, message: value, name: args.name }], { insert_at: args.at });
                scope.pipe = args.return === "string" ? value : args.return === "id" ? String(at) : "";
                break;
              }
              case "gen":
              case "genraw": {
                const generate = name === "gen" ? model.generate : model.generateRaw;
                scope.pipe = yield generate({ user_input: value, ...name === "genraw" ? { ordered_prompts: ["user_input"] } : {} });
                break;
              }
              case "return":
                scope.pipe = value;
                return;
              case "break":
                scope.pipe = value;
                result.isBreak = true;
                return;
              case "abort":
                result.abortReason = raw ? value : "";
                result.isAborted = true;
                result.isQuietlyAborted = truth(args.quiet ?? "true");
                return;
              default:
                throw Error("\u4E0D\u652F\u6301\u6B64\u9152\u9986\u547D\u4EE4 /" + name);
            }
          }
        }
        try {
          const script = run(parse(String(text)));
          let step = script.next();
          while (!step.done) {
            const reply = await step.value;
            step = script.next(typeof reply === "string" ? reply : reply.content);
          }
          result.pipe = scope.pipe;
        } catch (error) {
          if (error instanceof SyntaxError ? options.handleParserErrors === false : !options.handleExecutionErrors) throw error;
          result.isError = true;
          result.errorMessage = error instanceof Error ? error.message : String(error);
        }
        result.interrupt = result.isError || result.isAborted || result.isBreak;
        return result;
      }
      async function triggerSlash(text) {
        const result = await execute(text, { handleParserErrors: false });
        return result.isAborted ? void 0 : result.pipe;
      }
      return { execute, api: { triggerSlash, triggerSlashWithResult: triggerSlash } };
    };
  }

  // src/lorebook.ts
  function createLorebook({ api }) {
    function legacy(row, display_index) {
      const { strategy, position, recursion } = row;
      return {
        uid: row.uid,
        display_index,
        comment: row.name,
        enabled: row.enabled,
        content: row.content,
        type: strategy.type,
        constant: strategy.type === "constant",
        keys: strategy.keys.map(String),
        filters: strategy.keys_secondary.keys.map(String),
        logic: strategy.keys_secondary.logic,
        scan_depth: strategy.scan_depth,
        probability: row.probability,
        position: position.type === "at_depth" ? "at_depth_as_" + position.role : position.type,
        depth: position.depth,
        order: position.order,
        case_sensitive: row.caseSensitive ?? "same_as_global",
        match_whole_words: row.matchWholeWords ?? "same_as_global",
        group: row.group ?? "",
        group_prioritized: row.groupOverride ?? false,
        group_weight: row.groupWeight ?? 100,
        outlet_name: row.outletName,
        extra: row.extra,
        exclude_recursion: recursion.prevent_incoming,
        prevent_recursion: recursion.prevent_outgoing,
        delay_until_recursion: recursion.delay_until ?? false,
        ...row.effect
      };
    }
    function modern(row) {
      const role = row.position?.split("at_depth_as_")[1];
      const delay = row.delay_until_recursion;
      return {
        uid: row.uid,
        name: row.comment,
        content: row.content,
        enabled: row.enabled,
        probability: row.probability,
        strategy: {
          type: row.type ?? (row.constant ? "constant" : "selective"),
          keys: row.keys,
          keys_secondary: { keys: row.filters, logic: row.logic },
          scan_depth: row.scan_depth
        },
        position: {
          type: role ? "at_depth" : row.position ?? "before_character_definition",
          role: role === "user" || role === "assistant" ? role : "system",
          depth: row.depth ?? 4,
          order: row.order ?? 100
        },
        caseSensitive: typeof row.case_sensitive === "boolean" ? row.case_sensitive : void 0,
        matchWholeWords: typeof row.match_whole_words === "boolean" ? row.match_whole_words : void 0,
        group: row.group,
        groupOverride: row.group_prioritized,
        groupWeight: row.group_weight,
        outletName: row.outlet_name,
        extra: row.extra,
        recursion: {
          prevent_incoming: row.exclude_recursion ?? false,
          prevent_outgoing: row.prevent_recursion ?? false,
          delay_until: delay ? Number(delay) : null
        },
        effect: { sticky: row.sticky ?? null, cooldown: row.cooldown ?? null, delay: row.delay ?? null }
      };
    }
    async function getLorebookEntries(name, { filter } = {}) {
      const entries = (await api.getWorldbook(name)).map(legacy);
      if (!filter || filter === "none") return entries;
      return entries.filter((row) => Object.entries(filter).every(([key, value]) => JSON.stringify(row[key]) === JSON.stringify(value)));
    }
    const replaceLorebookEntries = (name, entries) => api.replaceWorldbook(name, entries.map(modern));
    async function updateLorebookEntriesWith(name, updater) {
      await replaceLorebookEntries(name, await updater(await getLorebookEntries(name)));
      return getLorebookEntries(name);
    }
    function setLorebookEntries(name, patches) {
      return updateLorebookEntriesWith(name, (rows) => rows.map((row) => ({ ...row, ...patches.find((p) => p.uid === row.uid) })));
    }
    async function createLorebookEntries(name, additions) {
      const { worldbook, new_entries } = await api.createWorldbookEntries(name, additions.map(modern));
      return { entries: worldbook.map(legacy), new_uids: new_entries.map((row) => row.uid) };
    }
    async function deleteLorebookEntries(name, ids) {
      const { worldbook, deleted_entries } = await api.deleteWorldbookEntries(name, (row) => ids.includes(row.uid));
      return { entries: worldbook.map(legacy), delete_occurred: deleted_entries.length > 0 };
    }
    return {
      getLorebookEntries,
      replaceLorebookEntries,
      updateLorebookEntriesWith,
      setLorebookEntries,
      createLorebookEntries,
      deleteLorebookEntries
    };
  }

  // src/generation.ts
  function createGeneration(rt, bridge, prompts, inline) {
    const events = rt.iframeEvents;
    const context = window;
    const order = [
      "world_info_before",
      "persona_description",
      "char_description",
      "char_personality",
      "scenario",
      "world_info_after",
      "dialogue_examples",
      "chat_history",
      "user_input"
    ];
    let disposed = false;
    const pending = /* @__PURE__ */ new Map();
    function start(owner, method, config = {}) {
      return new Promise((resolve, reject) => {
        if (disposed) throw Error("\u811A\u672C\u5DF2\u5378\u8F7D");
        const id = bridge.next();
        const name = config.generation_id ?? String(id);
        if ([...pending.values()].some((item) => item.owner === owner && item.name === name)) throw Error("\u751F\u6210\u7F16\u53F7\u5DF2\u5728\u4F7F\u7528");
        const params = { ...config };
        if (params.custom_api?.key) throw Error("\u8BF7\u5728\u5E94\u7528\u4E2D\u914D\u7F6E\u6A21\u578B\u5BC6\u94A5");
        if (params.custom_api) params.custom_api = { ...params.custom_api };
        if (method === "generateRaw") params.ordered_prompts ?? (params.ordered_prompts = order);
        const { getScriptId, getScriptName } = context;
        const resume = () => {
          if (getScriptId) Object.assign(context, { getScriptId, getScriptName });
        };
        pending.set(id, { owner, resume, name, text: "", reasoning: "", detailed: !!config.should_return_reasoning, resolve, reject });
        void rt.eventEmit(events.GENERATION_REQUESTED, name, method, params);
        const send = () => {
          if (pending.has(id)) bridge.send({ id, method, params });
        };
        const collectLocal = inline || (rt.state.hostApi ?? 1) < 4;
        if (!(collectLocal && prompts.active) && !params.injects) send();
        else prompts.collect(params.injects, collectLocal).then((rows) => {
          params.injects = rows;
          send();
        }, (error) => reply({ id, error: String(error) }));
      });
    }
    function reply(message) {
      const item = pending.get(message.id);
      if (!item) return;
      const { name } = item;
      if ("started" in message) {
        void rt.eventEmit(events.GENERATION_STARTED, name);
      } else if ("delta" in message) {
        const field = message.reasoning ? "reasoning" : "text";
        const prefix = message.reasoning ? "REASONING_TOKEN_RECEIVED_" : "STREAM_TOKEN_RECEIVED_";
        item[field] += message.delta;
        void rt.eventEmit(events[prefix + "FULLY"], item[field], name);
        void rt.eventEmit(events[prefix + "INCREMENTALLY"], message.delta, name);
      } else {
        pending.delete(message.id);
        item.resume();
        if ("error" in message) item.reject(Error(message.error));
        else {
          void rt.eventEmit(events.GENERATION_ENDED, message.result.content, name);
          item.resolve(item.detailed ? message.result : message.result.content);
        }
      }
    }
    function stop(owner, name) {
      let stopped = false;
      for (const [id, item] of pending) {
        if (item.owner !== owner || name !== void 0 && item.name !== name) continue;
        bridge.send({ id, method: "stop" });
        reply({ id, error: "\u751F\u6210\u5DF2\u505C\u6B62" });
        stopped = true;
      }
      return stopped;
    }
    function api(script) {
      const owner = () => script ?? context.getScriptId?.() ?? "";
      return {
        generate: (params) => start(owner(), "generate", params),
        generateRaw: (params) => start(owner(), "generateRaw", params),
        stopGenerationById: (id) => stop(owner(), id),
        stopAllGeneration: () => stop(owner()),
        placeholder_prompt_default_order: [...order],
        builtin_prompt_default_order: [...order]
      };
    }
    function cancelPending() {
      for (const item of pending.values()) item.reject(Error(disposed ? "\u811A\u672C\u5DF2\u5378\u8F7D" : "\u4F1A\u8BDD\u5DF2\u5207\u6362"));
      pending.clear();
    }
    return { reply, api, cancelPending, dispose() {
      disposed = true;
      cancelPending();
    } };
  }

  // src/bridge.ts
  function createBridge(rt) {
    let serial = 0;
    return {
      next() {
        if ((rt.state.hostApi ?? 1) < 2) throw Error("\u8BF7\u5347\u7EA7\u5E94\u7528\u4EE5\u4F7F\u7528\u72EC\u7ACB\u751F\u6210");
        if (typeof canRequestModel === "function" && !canRequestModel()) throw Error("\u8BF7\u70B9\u51FB\u811A\u672C\u6309\u94AE\u8BF7\u6C42\u751F\u6210");
        return ++serial;
      },
      send(request) {
        const batch = rt.action();
        batch.requests ?? (batch.requests = []);
        batch.requests.push(request);
      }
    };
  }

  // src/context.ts
  function createContext(rt, helper, generation, profiles, prompts, slash, display) {
    const { api, variable, variants } = helper;
    const { clone } = rt;
    const builtin = {
      duringGenerating: rt.duringGenerating,
      uuidv4: () => typeof crypto !== "undefined" && crypto.randomUUID ? crypto.randomUUID() : "xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx".replace(/[xy]/g, (c) => {
        const r = Math.random() * 16 | 0;
        return (c === "x" ? r : r & 3 | 8).toString(16);
      }),
      copyText: (text) => typeof navigator !== "undefined" && navigator.clipboard ? navigator.clipboard.writeText(String(text)) : Promise.resolve()
    };
    function variableApi(global) {
      return {
        get: (key, args) => variable("get", key, void 0, global, args),
        set: (key, value, args) => variable("set", key, value, global, args),
        add: (key, value) => variable("add", key, value, global),
        inc: (key) => variable("inc", key, 1, global),
        dec: (key) => variable("dec", key, -1, global),
        has: (key) => variable("has", key, void 0, global),
        del: (key) => variable("delete", key, void 0, global)
      };
    }
    let metadata = {};
    let settings = {};
    let storedSettings;
    let snapshot;
    let variables;
    function sync() {
      const stored = rt.state.scopes?.character?.extensionSettings;
      if (stored !== storedSettings) {
        storedSettings = stored;
        settings = clone(stored ?? {});
      }
      if (snapshot === rt.state) return;
      snapshot = rt.state;
      metadata = clone(snapshot.metadata ?? {});
      variables = void 0;
    }
    function chatMetadata() {
      sync();
      if (variables !== rt.state.variables) {
        variables = rt.state.variables;
        metadata.variables = api.getVariables();
      }
      return metadata;
    }
    function saveMetadata() {
      const { variables: local, ...rest } = chatMetadata();
      if (JSON.stringify(rest) !== JSON.stringify(rt.state.metadata ?? {})) {
        rt.action().metadata = rt.state.metadata = clone(rest);
      }
      if (JSON.stringify(local) !== JSON.stringify(rt.state.variables)) api.replaceVariables(local ?? {});
    }
    function updateChatMetadata(values, reset = false) {
      const old = chatMetadata();
      metadata = { ...reset ? { variables: {} } : old, ...values };
      saveMetadata();
    }
    function rows() {
      return rt.state.messages.map((m, i) => {
        const { swipe_id, swipes, swipes_data, swipes_info } = variants(m, i);
        return {
          name: m.name,
          mes: m.text,
          is_user: !!m.user,
          is_system: !!m.is_hidden || m.role === "system",
          send_date: m.sentAt,
          swipe_id,
          swipes,
          variables: swipes_data,
          swipe_info: swipes_info,
          extra: swipes_info[swipe_id]
        };
      });
    }
    let messages;
    let revision;
    let editable;
    let original;
    function chat() {
      if (messages !== rt.state.messages || revision !== rt.messageRevision) {
        revision = rt.messageRevision;
        messages = rt.state.messages;
        original = rows();
        editable = clone(original);
      }
      return editable;
    }
    async function saveChat() {
      saveMetadata();
      const list = chat();
      if (list.length !== original.length) throw Error("\u8BF7\u4F7F\u7528\u6D88\u606F\u63A5\u53E3\u589E\u5220\u697C\u5C42");
      const changes = [];
      list.forEach((row, i) => {
        const before = original[i];
        if (JSON.stringify(row) === JSON.stringify(before)) return;
        const change = { message_id: i };
        if (row.name !== before.name) change.name = row.name;
        if (row.is_system !== before.is_system) change.is_hidden = row.is_system;
        if (row.is_user !== before.is_user) change.role = row.is_user ? "user" : "assistant";
        if (row.mes !== before.mes) change.message = row.mes;
        if (JSON.stringify(row.extra) !== JSON.stringify(before.extra)) change.extra = row.extra;
        const swiped = row.swipe_id !== before.swipe_id;
        if (swiped || JSON.stringify(row.swipes) !== JSON.stringify(before.swipes)) {
          change.swipe_id = row.swipe_id;
          if (JSON.stringify(row.swipes) !== JSON.stringify(before.swipes)) change.swipes = row.swipes;
        }
        if (JSON.stringify(row.variables) !== JSON.stringify(before.variables)) change.swipes_data = row.variables;
        if (JSON.stringify(row.swipe_info) !== JSON.stringify(before.swipe_info)) change.swipes_info = row.swipe_info;
        if (Object.keys(change).length > 1) changes.push(change);
      });
      if (changes.length) await api.setChatMessages(changes);
      messages = void 0;
    }
    function getCharacterCardFields() {
      const p = profiles.getCharData();
      return {
        description: p.description,
        personality: p.personality,
        scenario: p.scenario,
        persona: profiles.getPersona().description,
        system: p.system_prompt,
        mesExamples: p.mes_example,
        jailbreak: p.post_history_instructions,
        version: p.character_version,
        creatorNotes: p.creator_notes,
        firstMessage: p.first_mes,
        alternateGreetings: p.alternate_greetings
      };
    }
    async function saveReply({ type = "normal", getMessage, reasoning }) {
      const extra = reasoning ? { reasoning } : {};
      if (type === "normal") return api.createChatMessages([{ role: "assistant", message: getMessage, extra }]);
      const last = api.getLastMessageId();
      if (last < 0 || rt.state.messages[last].user) throw Error("\u6CA1\u6709\u53EF\u4FEE\u6539\u7684\u89D2\u8272\u56DE\u590D");
      if (!["append", "continue", "appendFinal"].includes(type)) throw Error("\u4E0D\u652F\u6301\u6B64\u56DE\u590D\u7C7B\u578B");
      return api.setChatMessages([{
        message_id: last,
        message: rt.state.messages[last].text + getMessage,
        extra: { ...chat()[last].extra, ...extra }
      }]);
    }
    async function getTokenCountAsync(text, padding = 0) {
      const ascii = text.replace(/[^\x00-\x7f]/g, "").length;
      return text.length - ascii + Math.ceil(ascii / 4) + padding;
    }
    function bind(events, id) {
      const model = generation.api(id);
      const context = {
        eventSource: {
          on: events.eventOn,
          once: events.eventOnce,
          removeListener: events.eventRemoveListener,
          off: events.eventRemoveListener,
          emit: events.eventEmit,
          emitAndWait: events.eventEmit,
          makeFirst: events.eventMakeFirst,
          makeLast: events.eventMakeLast
        },
        eventTypes: rt.events,
        event_types: rt.events,
        getCurrentChatId: api.getCurrentChatId,
        get chatId() {
          return rt.state.chatId;
        },
        get chat_id() {
          return rt.state.chatId;
        },
        get name1() {
          return rt.state.user;
        },
        get name2() {
          return rt.state.character;
        },
        get chat() {
          return chat();
        },
        get chatMetadata() {
          return chatMetadata();
        },
        get characters() {
          return [profiles.getCharData()];
        },
        characterId: "0",
        groups: [],
        groupId: null,
        getCharacterCardFields,
        getTokenCountAsync,
        getCharacters: async () => [profiles.getCharData()],
        get tags() {
          return profiles.getCharData()?.tags ?? [];
        },
        messageFormatting: (text, _name, _system, _user, index) => display.formatAsDisplayedMessage(text, { message_id: index }),
        updateMessageBlock: (index) => display.refreshOneMessage(index),
        addOneMessage: (row) => api.createChatMessages([{
          role: row.is_user ? "user" : row.is_system ? "system" : "assistant",
          name: row.name,
          message: row.mes,
          extra: row.extra
        }]),
        getTextTokens: (_tokenizer, text) => getTokenCountAsync(text),
        saveWorldInfo: helper.saveWorldInfo,
        loadWorldInfo: async (name) => profiles.worldInfo(name),
        get maxContext() {
          return rt.state.capacity ?? 0;
        },
        get onlineStatus() {
          return rt.state.model ?? "no_connection";
        },
        getChatCompletionModel: () => rt.state.model,
        getTokenizerModel: () => rt.state.model,
        get chatCompletionSettings() {
          return {
            openai_model: rt.state.model,
            openai_max_context: rt.state.capacity,
            openai_max_tokens: rt.state.maxOutput,
            preset_settings_openai: rt.state.preset
          };
        },
        get powerUserSettings() {
          return { persona_description: profiles.getPersona().description };
        },
        variables: { local: variableApi(false), global: variableApi(true) },
        registerMacro(key, value) {
          helper.macros.registerMacro(key, typeof value === "string" ? value : () => value(builtin.uuidv4()));
        },
        unregisterMacro: helper.macros.unregisterMacro,
        substituteParams: api.substitudeMacros,
        substituteParamsExtended: api.substitudeMacros,
        sendMessageAsUser: (text) => api.createChatMessages([{ role: "user", message: text }]),
        sendSystemMessage: (type, text, extra = {}) => api.createChatMessages([{ role: "system", message: text, extra: { type, ...extra } }]),
        deleteLastMessage: () => api.deleteChatMessages([api.getLastMessageId()]),
        executeSlashCommandsWithOptions: slash(id).execute,
        saveReply,
        generate: async (type = "normal", options = {}) => {
          if (type === "normal") return slash(id).api.triggerSlash("/trigger");
          if (type === "quiet") return model.generate({ user_input: options.quiet_prompt ?? "" });
          throw Error("\u4E0D\u652F\u6301\u6B64\u751F\u6210\u7C7B\u578B");
        },
        generateQuietPrompt: (prompt = "") => model.generate({ user_input: typeof prompt === "string" ? prompt : prompt.quietPrompt }),
        stopGeneration: model.stopAllGeneration,
        get extensionPrompts() {
          return prompts.extensionPrompts();
        },
        setExtensionPrompt: prompts.setExtensionPrompt,
        get extensionSettings() {
          sync();
          return settings;
        },
        set extensionSettings(value) {
          sync();
          settings = value || {};
        },
        async saveSettingsDebounced() {
          sync();
          const option = { type: "character" };
          api.replaceVariables({ ...api.getVariables(option), extensionSettings: settings }, option);
          await rt.eventEmit(rt.events.SETTINGS_UPDATED);
        },
        saveChat,
        updateChatMetadata,
        saveMetadata: async () => saveMetadata(),
        uuidv4: builtin.uuidv4,
        isMobile: () => typeof navigator !== "undefined" && /Android|Mobile/.test(navigator.userAgent),
        getCurrentLocale: () => typeof navigator === "undefined" ? "zh-CN" : navigator.language
      };
      return Object.defineProperties({ getContext: () => context }, Object.getOwnPropertyDescriptors(context));
    }
    const version = () => "4.13.1";
    const extensionType = (id) => ["JS-Slash-Runner", "regex"].includes(id.replace(/^third-party\//, "")) ? "system" : null;
    helper.extend({
      getMessageId(name) {
        const match = /^TH-message--(\d+)--\d+(?:_\d+)?$/.exec(name);
        if (!match) throw Error("\u8BF7\u4F20\u5165\u6D88\u606F iframe \u540D\u79F0");
        return Number(match[1]);
      },
      builtin,
      getTavernHelperVersion: version,
      getFrontendVersion: version,
      getTavernVersion: () => "1.21.2",
      getTavernHelperExtensionId: () => "JS-Slash-Runner",
      isAdmin: () => false,
      getExtensionType: extensionType,
      isInstalledExtension: (id) => extensionType(id) !== null,
      injectPrompts: prompts.injectPrompts,
      uninjectPrompts: prompts.uninjectPrompts
    });
    Object.assign(window, { SillyTavern: bind(api) });
    return bind;
  }

  // src/profiles.ts
  function createProfiles(rt, helper) {
    const { api } = helper;
    const profile = () => rt.state.profile ?? {};
    const avatar = () => rt.state.avatar ?? rt.state.character + ".png";
    const personaId = () => rt.state.personaId ?? null;
    const matches = (name) => ["current", rt.state.character, avatar()].includes(name);
    const rawRules = (scope) => profile().regexes?.[scope] ?? [];
    const positions = { user_input: 1, ai_output: 2, slash_command: 3, world_info: 5, reasoning: 6 };
    function regex(rule, scope) {
      return {
        id: rule.id,
        script_name: rule.scriptName,
        enabled: !rule.disabled,
        scope,
        find_regex: rule.findRegex,
        replace_string: rule.replaceString,
        trim_strings: [...rule.trimStrings],
        source: Object.fromEntries(Object.entries(positions).map(([key, n]) => [key, rule.placement.includes(n)])),
        destination: { display: !rule.promptOnly || rule.markdownOnly, prompt: !rule.markdownOnly || rule.promptOnly },
        run_on_edit: rule.runOnEdit,
        substitute_regex: rule.substituteRegex,
        min_depth: rule.minDepth ?? null,
        max_depth: rule.maxDepth ?? null
      };
    }
    function getTavernRegexes({ type, name, scope = "all", enable_state } = {}) {
      if (!type) return (scope === "all" ? ["global", "character"] : [scope]).flatMap((type2) => getTavernRegexes({ type: type2 })).filter((row) => !enable_state || enable_state === "all" || row.enabled === (enable_state === "enabled"));
      if (type === "character" && name && !matches(name)) throw Error("\u672A\u5173\u8054\u6B64\u89D2\u8272");
      if (type === "preset" && name && name !== "in_use" && name !== rt.state.preset) throw Error("\u672A\u542F\u7528\u6B64\u9884\u8BBE");
      return rawRules(type).map((rule) => regex(rule, type));
    }
    async function replaceTavernRegexes(rows, options = {}) {
      const target = options.type ?? options.scope;
      if (target !== "character" || rt.messageId != null || !rt.state.profile?.regexes) throw Error("\u4EC5\u5141\u8BB8\u4FEE\u6539\u5F53\u524D\u89D2\u8272\u7684\u6B63\u5219");
      getTavernRegexes({ type: target, name: options.name });
      const rules = rows.map((row) => ({
        id: row.id,
        scriptName: row.script_name,
        disabled: !row.enabled,
        findRegex: row.find_regex,
        replaceString: row.replace_string,
        trimStrings: row.trim_strings ?? [],
        placement: Object.entries(positions).filter(([key]) => row.source[key]).map(([, n]) => n),
        markdownOnly: row.destination.display,
        promptOnly: row.destination.prompt,
        runOnEdit: row.run_on_edit,
        minDepth: row.min_depth ?? void 0,
        maxDepth: row.max_depth ?? void 0,
        substituteRegex: row.substitute_regex ?? 0
      }));
      rt.action().characterRegexes = rt.state.profile.regexes.character = rules;
    }
    async function updateTavernRegexesWith(fn, options) {
      const chat = rt.state.chatId;
      const rows = await fn(getTavernRegexes(options));
      if (chat !== rt.state.chatId) throw Error("\u4F1A\u8BDD\u5DF2\u5207\u6362");
      await replaceTavernRegexes(rows, options);
      return getTavernRegexes(options);
    }
    function formatAsTavernRegexedString(text, source, destination, { depth, character_name } = {}) {
      const expand = (value) => api.substitudeMacros(value.replace(/\{\{char\}\}/gi, () => character_name ?? rt.state.character));
      for (const scope of ["global", "preset", "character"]) for (const r of rawRules(scope)) {
        const mapped = regex(r, scope);
        if (!mapped.enabled || !mapped.source[source] || !mapped.destination[destination]) continue;
        if (depth != null && (depth < (r.minDepth ?? 0) || r.maxDepth != null && r.maxDepth >= 0 && depth > r.maxDepth)) continue;
        const find = r.substituteRegex ? expand(r.findRegex) : r.findRegex;
        const literal = /^\/(.*)\/([a-z]*)$/s.exec(find);
        let pattern;
        try {
          pattern = literal ? new RegExp(literal[1], literal[2]) : new RegExp(find, "g");
        } catch {
          continue;
        }
        text = text.replace(pattern, (...args) => expand(r.replaceString.replace(/\{\{match\}\}|\$(&|\d+|\$)/gi, (_, key) => {
          if (key === "$") return "$";
          const value = args[!key || key === "&" ? 0 : Number(key)] ?? "";
          return r.trimStrings.reduce((s, trim) => s.split(expand(trim)).join(""), value);
        })));
      }
      return text;
    }
    function visit(nodes, fn) {
      for (const node of nodes) {
        if (node.type === "folder") visit(node.scripts ?? [], fn);
        else fn(node);
      }
    }
    const presetIds = /* @__PURE__ */ new Set();
    visit(profile().presetScriptTrees ?? [], (script) => presetIds.add(script.id));
    const scriptType = (id) => id && presetIds.has(id) ? "preset" : "character";
    function getScriptTrees({ type }) {
      if (type !== "character" && type !== "preset") return [];
      const trees = rt.clone(type === "preset" ? profile().presetScriptTrees ?? [] : profile().scriptTrees ?? (profile().scripts ?? []).map((script) => ({
        ...script,
        type: "script",
        enabled: true
      })));
      visit(trees, (script) => {
        script.button ?? (script.button = { enabled: true, buttons: [] });
        script.data ?? (script.data = {});
        if (rt.messageId == null && scriptType(script.id) !== type) return;
        if (script.button.enabled && script.id in helper.buttons) script.button.buttons = api.getScriptButtons(script.id);
        const data = rt.state.scopes?.["script:" + script.id];
        if (data) script.data = rt.clone(data);
      });
      return trees;
    }
    function replaceScriptTrees(trees, { type }) {
      const key = type === "preset" ? "presetScriptTrees" : "scriptTrees";
      if (!["character", "preset"].includes(type) || rt.messageId != null || !rt.state.profile?.[key])
        throw Error("\u4EC5\u5DF2\u6388\u6743\u7684\u89D2\u8272\u811A\u672C\u548C\u9884\u8BBE\u811A\u672C\u53EF\u4FEE\u6539\u5BF9\u5E94\u76EE\u5F55");
      const next = rt.clone(trees);
      visit(next, (script) => {
        if (typeof script.content !== "string") throw TypeError("\u7F3A\u5C11\u811A\u672C\u5185\u5BB9");
        if (scriptType(script.id) !== type) return;
        if (script.button?.enabled && script.id in helper.buttons && JSON.stringify(script.button.buttons) !== JSON.stringify(helper.buttons[script.id])) {
          api.replaceScriptButtons(script.button.buttons, script.id);
        }
        if (script.data && rt.state.scopes?.["script:" + script.id]) {
          api.replaceVariables(script.data, { type: "script", script_id: script.id });
        }
      });
      rt.state.profile[key] = next;
      rt.action()[key] = next;
    }
    function updateScriptTreesWith(fn, target) {
      const chat = rt.state.chatId;
      const save = (next) => {
        if (rt.state.chatId !== chat) throw Error("\u4F1A\u8BDD\u5DF2\u5207\u6362");
        replaceScriptTrees(next, target);
        return getScriptTrees(target);
      };
      const result = fn(getScriptTrees(target));
      return Array.isArray(result) ? save(result) : result.then(save);
    }
    function scriptInfo(id) {
      let info = "";
      visit(getScriptTrees({ type: scriptType(id) }), (script) => {
        if (script.id === id) info = script.info ?? "";
      });
      return info;
    }
    function replaceScriptInfo(info, id = window.getScriptId?.()) {
      const target = { type: scriptType(id) };
      const trees = getScriptTrees(target);
      visit(trees, (script) => {
        if (script.id === id) script.info = info;
      });
      replaceScriptTrees(trees, target);
    }
    function getAllEnabledScriptButtons() {
      return Object.fromEntries(Object.entries(helper.buttons).flatMap(([id, list]) => {
        if (rt.state.hiddenButtons?.includes(id)) return [];
        const visible = list.filter((b) => b.visible !== false).map((b) => ({
          button_id: "script_button_" + id + ":" + b.name,
          button_name: b.name
        }));
        return visible.length ? [[id, visible]] : [];
      }));
    }
    function getPersona(id = "current") {
      if (!["current", personaId(), rt.state.user].includes(id)) throw Error("\u672A\u5173\u8054\u6B64\u8EAB\u4EFD");
      return {
        avatar_id: personaId(),
        avatar: personaId(),
        name: rt.state.user,
        title: "",
        description: profile().personaDescription ?? "",
        is_default: !!profile().defaultPersona,
        lorebook: rt.state.books?.find((b) => b.sources.includes("Persona"))?.name ?? "",
        connections: [],
        position: 0,
        depth: 0,
        role: 0
      };
    }
    function getCharData(name = "current") {
      if (!matches(name)) return null;
      const p = profile();
      const data = {
        name: rt.state.character,
        description: p.description ?? "",
        personality: p.personality ?? "",
        scenario: p.scenario ?? "",
        mes_example: p.mes_example ?? "",
        first_mes: p.first_mes ?? "",
        alternate_greetings: [...p.alternate_greetings ?? []],
        creator: p.creator ?? "",
        character_version: p.character_version ?? "",
        creator_notes: p.creator_notes ?? "",
        tags: [...p.tags ?? []],
        system_prompt: p.system_prompt ?? "",
        post_history_instructions: p.post_history_instructions ?? "",
        extensions: {
          world: api.getCharWorldbookNames().primary ?? "",
          regex_scripts: rt.clone(rawRules("character")),
          tavern_helper: { scripts: getScriptTrees({ type: "character" }), variables: api.getVariables({ type: "character" }) }
        }
      };
      return { ...data, avatar: avatar(), chat: rt.state.chatId, data };
    }
    async function getCharacter(name = "current") {
      const raw = getCharData(name);
      if (!raw) throw Error("\u672A\u5173\u8054\u6B64\u89D2\u8272");
      return {
        avatar: raw.avatar,
        version: raw.character_version,
        creator: raw.creator,
        creator_notes: raw.creator_notes,
        worldbook: raw.extensions.world || null,
        description: raw.description,
        first_messages: [raw.first_mes, ...raw.alternate_greetings],
        extensions: { ...raw.extensions, regex_scripts: getTavernRegexes({ type: "character" }) }
      };
    }
    function getPreset(name = "in_use") {
      if (name !== "in_use" && name !== rt.state.preset) throw Error("\u672A\u542F\u7528\u6B64\u9884\u8BBE");
      return {
        ...rt.clone(rt.state.presetData ?? { prompts: [], prompts_unused: [] }),
        settings: { max_context: rt.state.capacity, max_completion_tokens: rt.state.maxOutput, should_stream: true, reply_count: 1 },
        extensions: { regex_scripts: getTavernRegexes({ type: "preset" }), tavern_helper: { scripts: getScriptTrees({ type: "preset" }), variables: api.getVariables({ type: "preset" }) } }
      };
    }
    const system = ({ id }) => ["main", "nsfw", "jailbreak", "enhanceDefinitions"].includes(id);
    const placeholder = ({ id }) => [
      "worldInfoBefore",
      "worldInfoAfter",
      "charDescription",
      "charPersonality",
      "personaDescription",
      "scenario",
      "dialogueExamples",
      "chatHistory"
    ].includes(id);
    const { worldInfo } = helper;
    class RawCharacter {
      constructor(card) {
        this.card = card;
      }
      static find({ name = "current" } = {}) {
        return getCharData(name);
      }
      static findIndex(name) {
        return matches(name) ? 0 : -1;
      }
      getCardData() {
        return this.card;
      }
      getAvatarId() {
        return this.card.avatar;
      }
      getWorldName() {
        return this.card.extensions.world;
      }
      getRegexScripts() {
        return this.card.extensions.regex_scripts;
      }
      getCharacterBook() {
        const name = this.getWorldName();
        const book = worldInfo(name);
        if (!book) return null;
        return { name, entries: Object.values(book.entries).map((row) => ({
          id: row.uid,
          keys: row.key,
          secondary_keys: row.keysecondary,
          content: row.content,
          comment: row.comment,
          enabled: !row.disable,
          constant: row.constant,
          insertion_order: row.order,
          position: row.position === 1 ? "after_char" : "before_char",
          extensions: row
        })) };
      }
    }
    return {
      scriptInfo,
      replaceScriptInfo,
      getCharData,
      getPersona,
      worldInfo,
      api: {
        getCurrentCharacterName: () => rt.state.character,
        getCurrentCharacterId: avatar,
        getCharacterIds: () => [avatar()],
        getCharacterNames: () => [rt.state.character],
        getCharacter,
        getCharData,
        getCurrentPersonaName: () => rt.state.user,
        getCurrentPersonaId: personaId,
        getPersona,
        getPersonaNames: () => personaId() ? [rt.state.user] : [],
        getPersonaIds: () => personaId() ? [personaId()] : [],
        getCurrentCharPrimaryLorebook: () => api.getCharWorldbookNames().primary,
        RawCharacter,
        getPreset,
        isPresetSystemPrompt: system,
        isPresetPlaceholderPrompt: placeholder,
        isPresetNormalPrompt: (row) => !system(row) && !placeholder(row),
        getLoadedPresetName: () => rt.state.preset,
        getPresetNames: () => rt.state.preset ? [rt.state.preset] : [],
        getTavernRegexes,
        replaceTavernRegexes,
        updateTavernRegexesWith,
        formatAsTavernRegexedString,
        isCharacterTavernRegexesEnabled: () => rawRules("character").some((r) => !r.disabled),
        getScriptTrees,
        replaceScriptTrees,
        updateScriptTreesWith,
        replaceScriptInfo,
        getAllEnabledScriptButtons,
        getScriptWorldbookName: () => null,
        getScriptInfo: () => scriptInfo(window.getScriptId?.())
      }
    };
  }

  // src/prompts.ts
  function createPrompts(rt) {
    const roles = ["system", "user", "assistant"];
    const prompts = /* @__PURE__ */ new Map();
    function uninjectPrompts(ids) {
      for (const id of ids) prompts.delete(id);
    }
    function validate(rows) {
      for (const row of rows) {
        if (row.should_scan) throw Error("\u6682\u4E0D\u652F\u6301\u4F7F\u7528\u6CE8\u5165\u63D0\u793A\u8BCD\u626B\u63CF\u4E16\u754C\u4E66");
        if (!roles.includes(row.role) || !Number.isInteger(row.depth) || row.depth < 0) throw Error("\u65E0\u6548\u7684\u6CE8\u5165\u4F4D\u7F6E\u6216\u89D2\u8272");
      }
    }
    function injectPrompts(rows, { once = false } = {}) {
      validate(rows);
      const inserted = rows.map((row) => ({ ...row, once }));
      for (const row of inserted) prompts.set(row.id, row);
      return { uninject() {
        for (const row of inserted) if (prompts.get(row.id) === row) prompts.delete(row.id);
      } };
    }
    async function setExtensionPrompt(id, content, position, depth, scan = false, role = 0, filter) {
      if (!content) return uninjectPrompts([id]);
      injectPrompts([{ id, content, position: position === 1 ? "in_chat" : "none", depth, role: roles[role], should_scan: scan, filter }]);
    }
    async function collect(extra = [], includeRegistered = true) {
      validate(extra);
      const selected = [];
      for (const row of includeRegistered ? [...prompts.values(), ...extra] : extra) {
        if (row.position !== "in_chat" || row.filter && !await row.filter()) continue;
        if ("id" in row && "once" in row && row.once) {
          if (prompts.get(row.id) !== row) continue;
          prompts.delete(row.id);
        }
        selected.push({ role: row.role, content: row.content, depth: row.depth, position: row.position });
      }
      return selected.sort((a, b) => b.depth - a.depth);
    }
    rt.onInternal(rt.events.CHAT_COMPLETION_SETTINGS_READY, async ({ messages }) => {
      for (const row of await collect()) {
        messages.splice(Math.max(0, messages.length - row.depth), 0, { role: row.role, content: row.content });
      }
    });
    function extensionPrompts() {
      return Object.fromEntries([...prompts.values()].map((p) => [p.id, {
        value: p.content,
        position: p.position === "in_chat" ? 1 : -1,
        depth: p.depth,
        role: roles.indexOf(p.role),
        scan: false,
        filter: p.filter
      }]));
    }
    return { injectPrompts, uninjectPrompts, setExtensionPrompt, extensionPrompts, collect, get active() {
      return prompts.size > 0;
    } };
  }

  // src/main.ts
  var scriptPanel = { id: "script-panel", render: renderPanel };
  host.registerRenderNode?.(scriptPanel);
  function installTavern(state, messageId, post) {
    const rt = createTavernRuntime(state, messageId, post, createEvents);
    const variables = createVariables(rt);
    const macros = createMacros(rt, variables.variable, (type) => type === "message" && rt.messageVariables ? rt.messageVariables({ type }) : variables.getVariables({ type }));
    const messages = createMessages(rt, variables, macros.expandMacros);
    const helper = createTavernHelper(rt, variables, macros, messages, createWorldbooks(rt));
    const prompts = createPrompts(rt);
    const generation = createGeneration(rt, createBridge(rt), prompts, messageId != null);
    const profiles = createProfiles(rt, helper);
    const slash = createSlash(rt, helper, generation);
    const display = createDisplay(rt, helper, profiles, scriptPanel);
    helper.extend({ ...display.api, ...createAudio(), ...slash().api, ...generation.api(), ...profiles.api, ...createLorebook(helper) });
    const bind = createContext(rt, helper, generation, profiles, prompts, slash, display.api);
    const update = rt.boot(helper, createTavernMvu(rt, helper, createMvuReplay), generation);
    update.scriptApi = (id, name) => {
      update.mountInput();
      const scoped = helper.scriptApi(id, name);
      return {
        ...scoped,
        ...slash(id).api,
        ...generation.api(id),
        SillyTavern: bind(scoped, id),
        getScriptInfo: () => profiles.scriptInfo(id),
        replaceScriptInfo: (info) => profiles.replaceScriptInfo(info, id)
      };
    };
    update.syncDisplay = display.sync;
    update.patchDisplay = display.patchDisplay;
    update.styleDisplay = display.styleDisplay;
    update.reply = generation.reply;
    return update;
  }
  function bundle(render) {
    return [
      "(state, messageId, post) => {",
      extractTavernPages,
      createDisplay,
      createAudio,
      createMessages,
      createVariables,
      createWorldbooks,
      createEvents,
      createMacros,
      createSlash,
      createMvuReplay,
      createTavernRuntime,
      createTavernHelper,
      createTavernMvu,
      createBridge,
      createGeneration,
      createLorebook,
      createProfiles,
      createPrompts,
      createContext,
      installTavern,
      `const scriptPanel = {id:${JSON.stringify(scriptPanel.id)}, render:${render}};`,
      "return installTavern(state, messageId, post);",
      "}"
    ].join("\n");
  }
  host.onTavernPages((text, nodes) => {
    const render = nodes ? nodes.get(scriptPanel.id) : scriptPanel.render;
    if (!render) throw Error("\u672A\u6CE8\u518C\u6D88\u606F\u9762\u677F\u8282\u70B9");
    return extractTavernPages(text, bundle(render));
  });
  host.onTavernRuntime?.(installTavern);
})();
