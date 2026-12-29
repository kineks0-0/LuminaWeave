package io.github.kineks0_0.luminaweave.app

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import io.github.kineks0_0.luminaweave.data.local.database.ChatStore
import io.github.kineks0_0.luminaweave.data.local.conversation.insert
import io.github.kineks0_0.luminaweave.data.local.library.saveCharacter
import io.github.kineks0_0.luminaweave.domain.character.CharacterDraft
import io.github.kineks0_0.luminaweave.domain.character.Role
import io.github.kineks0_0.luminaweave.domain.chat.Branch
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.chat.Conversation
import io.github.kineks0_0.luminaweave.domain.library.Kind
import io.github.kineks0_0.luminaweave.domain.library.LibraryItem
import io.github.kineks0_0.luminaweave.domain.persona.Persona
import io.github.kineks0_0.luminaweave.domain.persona.PersonaUse

internal val Role.Companion.Lan get() = Role("Lan", "阿岚", "港城的信使，随身带着一封没有署名的信。", listOf("船票拿到了。你在哪儿？"))
internal val Role.Companion.Nan get() = Role("Nan", "南星", "守在山顶天文台，喜欢把星轨画进日记。", listOf("今晚的星空很清晰。"))
internal val Role.Companion.Xia get() = Role("Xia", "知夏", "巷子口花店的店主，最喜欢雨后的向日葵。", listOf("进来躲躲雨吧。"))
internal val Role.Companion.Yuan get() = Role("Yuan", "远山", "旧书修复师，常从书页间找到陌生人的故事。", listOf("这页纸藏着一行小字。"))

internal fun sampleState() = AppState(false).apply {
    for (role in listOf(Role.Lan, Role.Nan, Role.Xia, Role.Yuan)) library.saveRole(role)
    library.pinned.add(Role.Lan)
    for (profile in listOf(Persona("rain", "小雨"), Persona("boat", "林舟"), Persona("ink", "沈墨"))) {
        library.items.add(profile.item)
        library.profiles[profile.id] = profile
    }
    library.personas[PersonaUse(0)] = "rain"
    library.personas[PersonaUse(current.id)] = "rain"
    library.items.add(LibraryItem("port", Kind.Book, "港城设定"))
    library.items.add(LibraryItem("guild", Kind.Book, "信使行会"))
    library.books.addAll(listOf(Role.Lan to "port", Role.Nan to "port", Role.Lan to "guild"))

    fun sample(role: Role, title: String, time: String, vararg history: String, alternate: String? = null) {
        val path = if (history.isEmpty()) listOf(ChatMessage(1, 0, false, role.opening))
        else history.mapIndexed { index, text ->
            ChatMessage(index + 1, index, index % 2 == 0, text, senderId = if (index % 2 == 0) "rain" else null)
        }
        val paths = mutableListOf(Branch(1, path, opening = if (history.isEmpty()) 0 else -1))
        if (alternate != null) paths.add(Branch(2, path.dropLast(1) + path.last().copy(id = path.size + 1, text = alternate)))
        chats.add(createChat(role, title, time, paths))
    }
    sample(Role.Nan, "星轨观测", "00:21")
    sample(Role.Lan, "东岸来信", "昨天", "那寄信的人是谁？", "寄信的人，是你自己。",
        alternate = "西岸钟楼的守钟人。他说，等你到了再拆信。")
    sample(Role.Xia, "花店的雨天", "昨天", "还有花吗？", "向日葵还剩最后一束。")
    sample(Role.Lan, "末班渡船", "周日", "我上船了。", "船缓缓离了岸。")
    sample(Role.Assistant, "周末计划", "周六", "周末去哪儿？", "沿海岸走到旧灯塔。")
    sample(Role.Yuan, "旧书修复", "12/10")
}

internal fun AppState.harbor(): Conversation {
    fun row(n: Int, id: Int = n, parent: Int = id - 1) = ChatMessage(id, parent, n % 2 == 0, when (n) {
        20 -> "周五见。"
        40 -> "明天到东码头来好吗？"
        41 -> "好，我会去的。"
        62 -> "你还带着银钥匙吗？"
        63 -> "在东码头把银钥匙还给了阿遥。<状态>仅展示</状态>\n```openui-lang\nroot = Text(\"已归还\")\n```\n<UpdateVariable>_.set('keys',0)</UpdateVariable>"
        64 -> "收到了，谢谢。"
        110 -> if (id == n) "改到周日。" else "还是周五。"
        else -> "对话 $n"
    })
    val shared = (1..100).map { row(it) }
    val a = Branch(1, shared + (101..140).map { row(it) })
    val b = Branch(2, shared + (101..140).map { row(it, it + 40, if (it == 101) 100 else it + 39) })
    return createChat(Role.Assistant, "东码头", "", listOf(a, b))
}

internal suspend fun installSampleData(path: String) {
    val sample = sampleState()
    val store = ChatStore(path)
    for (role in sample.library.roles) {
        if (role != Role.Assistant) check(store.saveCharacter(CharacterDraft(role)))
    }
    store.insert(sample.chats)
    store.close().join()
    check(!store.failed)
    BundledSQLiteDriver().open(path).use { db ->
        for (item in sample.library.items.filter { it.kind != Kind.Character }) {
            db.prepare("INSERT INTO library VALUES(?,?,?)").use {
                it.bindText(1, item.id)
                it.bindText(2, item.kind.name)
                it.bindText(3, item.title)
                it.step()
            }
        }
        db.execSQL("INSERT INTO pinned_role VALUES('Lan')")
        db.execSQL("INSERT INTO persona_use VALUES(0,0,0,'rain')")
        db.execSQL("INSERT INTO role_book VALUES('Lan','port'),('Nan','port'),('Lan','guild')")
    }
}
