package com.music.spotui.ui.viewmodel

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class LyricsViewModelTest {

    @Test
    fun configKeyIncludesActiveAiProviderAndModelIdentity() {
        val vm = LyricsViewModel()
        val deepseek = vm.configKey(humanEnabled = true, aiEnabled = true, aiIdentity = "deepseek:deepseek-chat")
        val gemini = vm.configKey(humanEnabled = true, aiEnabled = true, aiIdentity = "gemini:gemini-2.5-flash")
        val aiOffA = vm.configKey(humanEnabled = true, aiEnabled = false, aiIdentity = "deepseek:deepseek-chat")
        val aiOffB = vm.configKey(humanEnabled = true, aiEnabled = false, aiIdentity = "gemini:gemini-2.5-flash")

        assertNotEquals(deepseek, gemini)
        assertEquals(aiOffA, aiOffB)
        assertEquals("1|off", aiOffA)
    }
}
