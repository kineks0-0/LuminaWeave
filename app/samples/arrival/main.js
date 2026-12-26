host.onReplyCompleted(({ text }) => {
  if (text) host.decide({
    state: { text },
    questions: { arrived: { type: "noul", instructions: "一行人是否已抵达王城？" } }
  })
})
host.onDecisionResult(result => {
  if ("error" in result) console.warn(result.error)
  else if (result.answers.arrived) return { title: "抵达王城" }
})
