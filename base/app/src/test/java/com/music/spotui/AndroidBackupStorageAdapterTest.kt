package com.music.spotui

import androidx.test.core.app.ApplicationProvider
import android.content.Context
import com.music.spotui.ai.TasteMemory
import com.music.spotui.ai.TasteMemoryStore
import com.music.spotui.data.local.ListenHistory
import com.music.spotui.data.preferences.AndroidBackupStorageAdapter
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AndroidBackupStorageAdapterTest {
    @Test
    fun restoredSignalsReloadAnAlreadyOpenedMemory() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        ListenHistory.init(context)
        ListenHistory.claim("reload-test-profile")
        val temporary = File(context.filesDir, "taste-restore-test.json")
        val profile = File(context.filesDir, "taste_memory_reload-test-profile.json")
        profile.delete()
        try {
            val incoming = TasteMemory(storageFile = temporary)
            incoming.dismissIdeaTopic("restored-topic")
            val opened = TasteMemoryStore.forProfile("reload-test-profile", context)
            AndroidBackupStorageAdapter(context).writeDjSignalsJson(temporary.readText())
            assertEquals(true, opened.isTopicDismissed("restored-topic"))
        } finally {
            temporary.delete()
            profile.delete()
        }
    }
    @Test
    fun djSignalsUseCurrentProfileFileWithoutTouchingDefault() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        ListenHistory.init(context)
        ListenHistory.claim("transfer-test-profile")
        val defaultFile = File(context.filesDir, "taste_memory.json")
        val profileFile = File(context.filesDir, "taste_memory_transfer-test-profile.json")
        defaultFile.writeText("default")
        profileFile.writeText("profile")
        try {
            val storage = AndroidBackupStorageAdapter(context)
            assertEquals("profile", storage.readDjSignalsJson())
            storage.writeDjSignalsJson("restored")
            assertEquals("restored", profileFile.readText())
            assertEquals("default", defaultFile.readText())
        } finally {
            defaultFile.delete()
            profileFile.delete()
        }
    }
}
