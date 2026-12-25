package de.mm20.launcher2.ui.starship.relay

import android.app.Instrumentation
import android.app.Presentation
import android.content.Context
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.media.ImageReader
import android.os.Bundle
import android.view.Display
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
import androidx.lifecycle.*
import androidx.savedstate.*
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Debug-only offscreen benchmark. No Inbox, database or transport entry points. */
class RelayRenderTest : Instrumentation() {
    override fun onCreate(arguments: Bundle?) { super.onCreate(arguments); start() }
    private class Host(context: Context, display: Display) : Presentation(context, display),
        LifecycleOwner, SavedStateRegistryOwner {
        val events = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = events
        val controller = SavedStateRegistryController.create(this)
        override val savedStateRegistry get() = controller.savedStateRegistry
        override fun onCreate(state: Bundle?) {
            super.onCreate(state)
            controller.performRestore(null)
            window!!.decorView.setViewTreeLifecycleOwner(this)
            window!!.decorView.setViewTreeSavedStateRegistryOwner(this)
            events.currentState = Lifecycle.State.RESUMED
        }
    }

    override fun onStart() {
        val output = Bundle()
        val reader = ImageReader.newInstance(960, 720, PixelFormat.RGBA_8888, 3)
        val dm = targetContext.getSystemService(DisplayManager::class.java)
        val display = dm.createVirtualDisplay("RelayTest", 960, 720, 320, reader.surface, 0)
        var host: Host? = null
        try {
            val frames = LinkedBlockingQueue<Triple<Int, Long, Int>>()
            val frame = mutableIntStateOf(0)
            runOnMainSync {
                reader.setOnImageAvailableListener({ it.acquireLatestImage()?.close() }, null)
                val screen = Host(targetContext, display.display)
                host = screen
                screen.show()
                screen.setContentView(ComposeView(screen.context).apply {
                    setContent {
                        val index = frame.intValue
                        val palette = relayPalette(index % 4 < 2)
                        val message = RelayMessage(index.toLong(), 1, RelayChannel.TELEGRAM, "fake", "Test",
                            "Synthetic instant send", System.currentTimeMillis(), true, true, true,
                            state = if (index % 2 == 0) RelayAttachments.State.SENDING else RelayAttachments.State.FINAL,
                            clientId = "test-${index / 2}")
                        Box(Modifier.fillMaxSize().background(palette.bg)) {
                            Column(Modifier.wrapContentSize().drawWithContent {
                                drawContent()
                                frames.offer(Triple(index, System.nanoTime(), size.height.toInt()))
                            }.background(palette.outgoingBubble).padding(10.dp)) {
                                RelayMessageBubbleContent(message, palette) {}
                                Row {
                                    MessageTimestampMeta("12:30", false, false, palette)
                                    DeliveryMark(message, palette) {}
                                }
                            }
                        }
                    }
                })
            }
            val samples = mutableListOf<Long>()
            val heights = mutableSetOf<Int>()
            for (i in 0..44) {
                val start = System.nanoTime()
                frame.intValue = i
                var event = frames.poll(4, TimeUnit.SECONDS) ?: error("No draw at $i")
                while (event.first != i) event = frames.poll(4, TimeUnit.SECONDS) ?: error("Stale draw")
                if (i > 4) samples.add((event.second - start) / 1000)
                heights.add(event.third)
            }
            samples.sort()
            check(heights.size == 1)
            output.putString("result", "40 frames median_us=${samples[19]} p95_us=${samples[37]} height_px=$heights")
        } catch (e: Throwable) {
            output.putString("error", e.toString())
        } finally {
            runOnMainSync {
                host?.events?.currentState = Lifecycle.State.DESTROYED
                host?.dismiss()
                display.release()
                reader.close()
            }
            finish(if (output.containsKey("error")) 0 else -1, output)
        }
    }
}
