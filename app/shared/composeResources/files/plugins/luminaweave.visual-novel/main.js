function actions(extension) {
  if (!extension || !host.hasPermission("draft.fill")) return []
  try {
    const { choices } = JSON.parse(extension)
    return Array.isArray(choices) && choices.length === 2 &&
      choices.every(choice => typeof choice === "string" && choice.trim()) ? choices : []
  } catch {
    return []
  }
}

host.onRender(({ slot, role, text, extension }) => {
  if (!text.trim()) return null
  const choices = actions(extension)
  const children = [{ type: "portrait", role }, { type: "text", text }]
  if (choices.length) children.push({
    type: "row",
    children: choices.map((text, action) => ({ type: "button", text, action }))
  })
  const page = {
    body: { type: "column", children },
    actions: choices.map(text => ({ type: "fillDraft", text }))
  }
  if (slot === "chat") page.html = scene(text, choices)
  return page
})

function escapeHtml(text) {
  return text.replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;")
}

function scene(text, choices) {
  const dialogue = escapeHtml(text)
  const links = choices.map((choice, i) => `<a href="lumina://action/${i}">${escapeHtml(choice)}</a>`)
  return `<style>
    html, body { height:100%; color:#fff9ed }
    button { position:absolute; top:14px; right:14px; border:0; border-radius:30px;
      padding:10px 15px; font-size:13px; color:inherit; background:rgba(21,22,30,.55) }
    section { position:absolute; bottom:0; width:100%; max-height:78%; overflow:auto;
      box-sizing:border-box; padding:74px 18px 22px;
      background:linear-gradient(transparent,rgba(17,21,32,.86) 72px,#111520) }
    p { font-size:19px; line-height:1.7; white-space:pre-wrap; overflow-wrap:break-word;
      margin:0 }
    nav { display:flex; margin:0 -5px }
    a { flex:1; margin:18px 5px 0; text-align:center; border:1px solid #e5ceb0;
      border-radius:30px; color:#ffe8cc; padding:12px 3px; text-decoration:none; font-size:15px }
    a:first-child { background:#f9e6cc; color:#392f2c }
  </style>
  <button id="toggle">隐藏对白</button>
  <section id="story"><p>${dialogue}</p><nav>${links.join("")}</nav></section>
  <script>
    document.getElementById("toggle").onclick = function () {
      var story = document.getElementById("story")
      story.hidden = !story.hidden
      this.textContent = story.hidden ? "显示对白" : "隐藏对白"
    }
  </script>`
}
