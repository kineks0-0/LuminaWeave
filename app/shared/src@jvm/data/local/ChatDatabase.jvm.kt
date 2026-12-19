package io.github.kineks0_0.luminaweave.data.local

import androidx.compose.runtime.Composable
import androidx.room.Room

@Composable
internal actual fun chatStoreFactory(): (String) -> ChatStore = ::ChatStore

internal fun ChatStore(path: String): ChatStore =
    ChatStore(Room.databaseBuilder<ChatDatabase>(name = path))
