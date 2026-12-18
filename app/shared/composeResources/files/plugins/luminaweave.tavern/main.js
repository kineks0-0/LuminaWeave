// 装配顺序：运行时底座 -> 酒馆助手 -> MVU 变量引擎。
function installTavern(state, messageId, post) {
    const rt = createTavernRuntime(state, messageId, post);
    const helper = createTavernHelper(rt);
    const mvu = createTavernMvu(rt, helper);
    return rt.boot(helper, mvu);
}

// 网页在独立 WebView 中运行，将三层工厂函数组装成自包含的引导函数。
const helperBundle = [
    "(state, messageId, post) => {",
    createTavernRuntime.toString(),
    createTavernHelper.toString(),
    createTavernMvu.toString(),
    installTavern.toString(),
    "return installTavern(state, messageId, post);",
    "}"
].join("\n");

host.onTavernPages(text => {
    const pages = extractTavernPages(text, helperBundle);
    return pages;
});

if (host.onTavernRuntime) host.onTavernRuntime(installTavern);
