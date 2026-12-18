// 只整理角色会话。启用或手动刷新时，补齐曾经编辑过的消息。
host.onSession(session => {
  if (session.isAssistant) return
  for (const item of session.pendingEdits()) {
    session.requestUpdate(item.messageId)
  }
})

host.onMessageEdited(async event => {
  if (event.isAssistant) return false
  const text = await event.readText()
  const firstLine = Array.from(text.trim().split("\n")[0]).slice(0, 60).join("")
  await event.saveExtension({ title: "第" + event.contentRevision + "版 · " + firstLine })
})
