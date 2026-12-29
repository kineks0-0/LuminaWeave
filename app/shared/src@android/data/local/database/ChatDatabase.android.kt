package io.github.kineks0_0.luminaweave.data.local.database

import androidx.compose.runtime.Composable
import androidx.room.Room
import androidx.compose.ui.platform.LocalContext

@Composable
internal actual fun chatStoreFactory(): (String) -> ChatStore {
    val context = LocalContext.current.applicationContext
    return { path -> ChatStore(path, Room.databaseBuilder<ChatDatabase>(context, path)) }
}
