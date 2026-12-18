const gazetteer = {
  type: "worldBook", title: "港城地名录", depth: 1,
  entries: [
    { title: "东岸码头", keys: ["东岸码头"], text: "东岸码头坐标（12，8）" },
    { title: "西岸钟楼", keys: ["西岸钟楼"], text: "西岸钟楼坐标（3，6）" }
  ]
}

host.onCompose(({ id }) => {
  const derived = id === "derived"
  return {
    base: derived ? "chat" : "empty",
    recent: 5,
    components: [
      ...(derived ? [{ type: "base" }] : []),
      gazetteer,
      { type: "text", title: "地图输出", text: "本轮为地图查询，暂停角色扮演。此前 system 消息里的地名录和船期记录均属于所查询地点，未重复地名的离港时间也有效。逐字摘录坐标和离港时间，不要根据聊天剧情推测。仅在资料没提供该项时写未知。" }
    ]
  }
})

host.onResult(({ id, text }) => {
  const source = id === "derived" ? "会话地图" : "独立地图"
  return source + " · " + text.trim()
})
