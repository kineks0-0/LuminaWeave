package io.github.kineks0_0.luminaweave.ui.chat

import io.github.kineks0_0.luminaweave.app.Artwork
import io.github.kineks0_0.luminaweave.app.Illustration
import io.github.kineks0_0.luminaweave.domain.llm.ImageRatio
import io.github.kineks0_0.luminaweave.ui.art.displayAspect
import kotlin.test.*

class ChatLayoutTest {
    @Test fun illustrationReservesRequestedThenMeasuredRatio() {
        val art = Artwork(null)
        val item = Illustration(1, 2, 0, "山水", ratio = ImageRatio.Portrait)
        assertEquals(2f / 3, item.displayAspect(ImageRatio.Auto))
        val saved = art.update(item.copy(image = "a"))
        art.rememberAspect(saved, 800, 600)
        val restored = Illustration.read(art.list(1, 2).single().record())
        assertEquals(4f / 3, restored.displayAspect(ImageRatio.Auto))
        assertEquals(1f, restored.displayAspect(ImageRatio.Square))
        art.update(item.copy(image = "b"))
        art.rememberAspect(saved, 400, 200)
        assertNull(art.list(1, 2).single().aspect)
    }
}
