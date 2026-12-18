host.onMessageEdited(async event => {
  const text = await event.readText()
  const title = Array.from(text.trim().split("\n")[0]).slice(0, 60).join("")
  await event.saveExtension({ title })
})
