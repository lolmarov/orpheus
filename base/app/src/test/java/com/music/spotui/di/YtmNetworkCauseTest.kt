package com.music.spotui.di

import org.junit.Assert.assertEquals
import org.junit.Test

class YtmNetworkCauseTest {
    @Test fun extractorWrappingTransportFailureIsNotAnUnavailableSong() {
        val wrapped = Exception("extraction", java.net.SocketTimeoutException("read"))
        assertEquals(ResolveFailureKind.TIMEOUT, YtmResolverEngine.defaultClassifyError(wrapped).first)
        val network = Exception("parser", java.net.UnknownHostException())
        assertEquals(ResolveFailureKind.IO, YtmResolverEngine.defaultClassifyError(network).first)
        assertEquals(ResolveFailureKind.UNKNOWN, YtmResolverEngine.defaultClassifyError(Exception()).first)
    }
}
