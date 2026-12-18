host.onRender(({ roles }) => {
  const books = roles.filter(role => role.id !== "Assistant")
  if (!books.length) return null
  return {
    body: {
      type: "grid",
      children: books.map(({ id, name }, action) => ({
        type: "column", action, children: [
          { type: "portrait", role: id },
          { type: "title", text: name }
        ]
      }))
    },
    actions: books.map(({ id }) => ({ type: "openRole", role: id }))
  }
})
