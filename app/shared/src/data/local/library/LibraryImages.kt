package io.github.kineks0_0.luminaweave.data.local.library

import coil3.ImageLoader
import coil3.PlatformContext
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.intercept.Interceptor
import coil3.key.Keyer
import io.github.kineks0_0.luminaweave.domain.library.LibraryImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withLock
import okio.buffer
import okio.source

internal fun libraryImageLoader(context: PlatformContext) = ImageLoader.Builder(context)
    .diskCache(null)
    .decoderCoroutineContext(Dispatchers.Default.limitedParallelism(3))
    .components {
        // 同图请求排队复用前一次解码结果，其他图片可以并行加载。
        add(Interceptor { chain ->
            val image = chain.request.data as? LibraryImage ?: return@Interceptor chain.proceed()
            image.loading.withLock { chain.proceed() }
        })
        add(Keyer<LibraryImage> { image, _ -> image.cacheKey })
        add(Fetcher.Factory<LibraryImage> { image, options, _ ->
            Fetcher {
                val bytes = image.read() ?: return@Fetcher null
                SourceFetchResult(
                    source = ImageSource(bytes.inputStream().source().buffer(), options.fileSystem),
                    mimeType = null,
                    dataSource = if (image is LibraryImage.Stored) DataSource.DISK else DataSource.MEMORY
                )
            }
        })
    }
    .build()
