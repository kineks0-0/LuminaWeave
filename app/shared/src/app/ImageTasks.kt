package io.github.kineks0_0.luminaweave.app

import io.github.kineks0_0.luminaweave.data.remote.*
import io.github.kineks0_0.luminaweave.domain.library.LibraryImage
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

internal class ImageTasks(private val state: AppState, private val api: ImageClient = ImageApi) {
    private val queue = Semaphore(1)

    private inner class Target {
        private val model = state.library.imageModel
        private val service = model?.let { state.library.services[it.serviceId] }

        fun endpoint(withImages: Boolean): ImageEndpoint {
            checkNotNull(model) { "请先在模型服务中配置生图模型" }
            checkNotNull(service) { "请重新选择生图模型" }
            check(state.library.imageModel == model && state.library.services[model.serviceId] === service) {
                "生图配置已更改，请重新生成"
            }
            check(model.modalities.supportsImage(withImages)) {
                if (withImages) "生图模型不支持图片输入，请更换模型或移除图片" else "当前模型仅支持编辑，请添加图片或更换模型"
            }
            check(!service.needsKey) { "请在模型服务中填写密钥" }
            return ImageEndpoint(service, model.modelId)
        }

        suspend fun generate(prompt: String, refs: List<LibraryImage>) = queue.withPermit {
            val pictures = refs.map { checkNotNull(it.read()) { "无法读取参考图，请重新选择" } }
            api.generate(endpoint(pictures.isNotEmpty()), prompt, pictures)
        }
    }

    suspend fun generate(prompt: String, refs: List<LibraryImage>) = Target().generate(prompt, refs)
}
