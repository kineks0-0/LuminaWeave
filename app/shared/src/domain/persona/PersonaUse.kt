package io.github.kineks0_0.luminaweave.domain.persona

/** chat 为 0 表示新会话默认身份，branch 为 0 表示会话初始身份，node 为 0 表示分支起点。 */
internal data class PersonaUse(val chat: Int, val branch: Int = 0, val node: Int = 0)
