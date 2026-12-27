package io.github.kineks0_0.luminaweave.app.navigation

internal enum class Tab(val label: String) {
    Chat("聊天"), Sessions("会话列表"), Library("资料库"), Settings("设置")
}

internal enum class Panel {
    Welcome, Model, Services, Service, Options, Wallpaper, Plugins, Inventory, Overview, Preview, Role, Persona, Books, Regex, Opening, Preset,
    SummaryModel, OrganizationModel, Prediction, PredictionModel, Memory, Usage, Display, Colors, ChatStyle, Storage, DataTransfer, DeveloperOptions, About, DesignSystem, PluginLog, ModelRequests, SendPreview, StreamingPreview
}
