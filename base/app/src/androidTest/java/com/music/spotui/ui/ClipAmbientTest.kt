package com.music.spotui.ui

import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.music.spotui.ui.components.ClipAmbientSampler
import java.util.concurrent.atomic.AtomicReference
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ClipAmbientTest {
    @get:Rule val rule = createComposeRule()

    @Test fun samplesOnlyTheVideoRectangleAndFollowsItsColor() {
        val frame = mutableStateOf(android.graphics.Color.RED)
        val sampled = AtomicReference(Color.Transparent)
        rule.setContent {
            var target by remember { mutableStateOf<View?>(null) }
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                AndroidView(
                    factory = { View(it).also { v -> target = v } },
                    modifier = Modifier.size(144.dp, 80.dp),
                    update = { it.setBackgroundColor(frame.value) },
                )
            }
            ClipAmbientSampler(target) { sampled.set(it) }
        }
        rule.waitUntil(timeoutMillis = 8_000L) { sampled.get().red > .9f && sampled.get().blue < .1f }
        rule.runOnIdle { frame.value = android.graphics.Color.BLUE }
        rule.waitUntil(timeoutMillis = 8_000L) { sampled.get().blue > .9f && sampled.get().red < .1f }
    }
}
