package io.github.kineks0_0.luminaweave.data.local.database

import androidx.compose.runtime.Composable
import androidx.room.Room

@Composable
internal actual fun chatStoreFactory(): (String) -> ChatStore = ::ChatStore

internal fun ChatStore(path: String): ChatStore =
    ChatStore(path, Room.databaseBuilder<ChatDatabase>(name = path))
