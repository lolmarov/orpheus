package com.music.spotui.video

import okio.ByteString.Companion.toByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PoTokenCodecTest {

    @Test
    fun parseChallengeDataSupportsPlainAndScrambledPayloads() {
        val inner = """["msg1",["var a=1;"],["https://example.com"],"hash1","prog1","bgGlobal",null,"exp1"]"""
        val plain = "[$inner]"
        val parsedPlain = PoTokenCodec.parseChallengeData(plain)
        assertTrue(parsedPlain.contains(""""messageId":"msg1""""))
        assertTrue(parsedPlain.contains(""""program":"prog1""""))
        assertTrue(parsedPlain.contains(""""globalName":"bgGlobal""""))
        assertTrue(parsedPlain.contains(""""privateDoNotAccessOrElseSafeScriptWrappedValue":"var a=1;""""))

        val scrambledBytes = inner.toByteArray(Charsets.UTF_8).map { (it - 97).toByte() }.toByteArray()
        val scrambledB64 = scrambledBytes.toByteString().base64().replace('+', '-').replace('/', '_')
        val parsedScrambled = PoTokenCodec.parseChallengeData("""[null,"$scrambledB64"]""")
        assertEquals(parsedPlain, parsedScrambled)
    }

    @Test
    fun parseIntegrityTokenDataAndBase64Conversion() {
        val raw = byteArrayOf(1, 2, 3, 250.toByte()).toByteString().base64().replace('+', '-').replace('/', '_').replace('=', '.')
        val (u8, exp) = PoTokenCodec.parseIntegrityTokenData("""["$raw",43200]""")
        assertEquals("new Uint8Array([1,2,3,250])", u8)
        assertEquals(43200L, exp)

        assertEquals("new Uint8Array([97,98,99])", PoTokenCodec.stringToU8("abc"))
        assertEquals("YWJj", PoTokenCodec.u8ToBase64("97,98,99"))
    }

    @Test
    fun appendPotParamIsSafeAndIdempotent() {
        val base = "https://rr1.googlevideo.com/videoplayback?itag=251&c=WEB_REMIX"
        assertEquals(base, PoTokenCodec.appendPotParam(base, null))
        assertEquals(base, PoTokenCodec.appendPotParam(base, "   "))
        val withPot = PoTokenCodec.appendPotParam(base, "abc+def/123=")
        assertEquals("$base&pot=abc%2Bdef%2F123%3D", withPot)
        assertEquals(withPot, PoTokenCodec.appendPotParam(withPot, "other"))
    }
}
