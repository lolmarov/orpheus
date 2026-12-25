package com.music.spotui.video

import android.app.Application
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.LoadErrorInfo
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class ClipTransferPolicyTest {
    private val request = DataSpec(Uri.parse("https://media.example/clip"))
    private fun failure(status: Int): LoadErrorInfo {
        val cause = InvalidResponseCodeException(status, null, null, emptyMap(), request, byteArrayOf())
        return LoadErrorInfo(LoadEventInfo(1L, request, 0L), MediaLoadData(C.DATA_TYPE_MEDIA), IOException(cause), 2)
    }

    @Test fun expiredClipLinkImmediatelyReachesSessionForOneRefresh() {
        for (code in listOf(401, 403, 410)) {
            assertEquals(C.TIME_UNSET, ClipLoadPolicy.getRetryDelayMsFor(failure(code)))
        }
    }

    @Test fun onlyTransientNetworkErrorsMayWaitForConnectivity() {
        assertEquals(true, ClipLoadPolicy.transientNetwork(IOException(java.net.SocketTimeoutException())))
        assertEquals(true, ClipLoadPolicy.transientNetwork(failure(503).exception))
        for (code in listOf(401, 403, 404, 410, 429)) {
            assertEquals(false, ClipLoadPolicy.transientNetwork(failure(code).exception))
        }
    }

    @Test fun transientHttpErrorsUseMedia3Policy() {
        for (code in listOf(429, 500, 503)) {
            val info = failure(code)
            assertEquals(DefaultLoadErrorHandlingPolicy().getRetryDelayMsFor(info), ClipLoadPolicy.getRetryDelayMsFor(info))
        }
    }
}
