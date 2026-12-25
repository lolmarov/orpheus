package com.music.spotui.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppStorageBudgetTest {

    @Test
    fun legacyMigrationPreserves64MbWithoutDeletingOrForcingUnified() {
        val (mode, bytes) = AppStorage.resolveMigration(hasUnifiedKey = false, storedMode = null, legacyMediaMb = 64)
        assertEquals(AppStorage.CacheBudgetMode.LEGACY_SPLIT, mode)
        assertEquals(64L * AppStorage.MB_BYTES, bytes)

        val (freshMode, freshBytes) = AppStorage.resolveMigration(hasUnifiedKey = false, storedMode = null, legacyMediaMb = null)
        assertEquals(AppStorage.CacheBudgetMode.UNIFIED_FIXED, freshMode)
        assertEquals(256L * AppStorage.MB_BYTES, freshBytes)
    }

    @Test
    fun nonOverlappingQuotaSplitNeverExceedsBudget() {
        for (mb in listOf(16L, 64L, 220L, 256L, 512L, 1024L, 1536L)) {
            val total = mb * AppStorage.MB_BYTES
            val q = AppStorage.splitUnifiedQuotas(total)
            assertTrue("sum exceeded total for ${mb}MB", q.mediaBytes + q.glideBytes + q.automixBytes <= total)
            assertEquals("exact split must match total", total, q.totalBytes)
        }
    }

    @Test
    fun customBudgetParserSupportsBinaryMbDecimalGbAndRejectsInvalidInputs() {
        val mb1536 = AppStorage.parseCustomBudget("1536", AppStorage.BudgetUnit.MB) as AppStorage.ParsedBudget.Valid
        assertEquals(1536L, mb1536.mb)
        assertEquals("1,5 ГБ", AppStorage.formatBudgetMb(mb1536.mb))

        val gbComma = AppStorage.parseCustomBudget("1,5", AppStorage.BudgetUnit.GB) as AppStorage.ParsedBudget.Valid
        assertEquals(1536L, gbComma.mb)
        assertFalse(gbComma.roundedFromInput)

        val gbDot = AppStorage.parseCustomBudget("1.23", AppStorage.BudgetUnit.GB) as AppStorage.ParsedBudget.Valid
        assertTrue(gbDot.roundedFromInput)

        assertEquals("256", AppStorage.formatBudgetInputForUnit(256L, AppStorage.BudgetUnit.MB))
        assertEquals("1.5", AppStorage.formatBudgetInputForUnit(1536L, AppStorage.BudgetUnit.GB))

        for (bad in listOf("", " ", "0", "-5", "abc", "1.5")) {
            assertTrue("expected invalid MB for '$bad'", AppStorage.parseCustomBudget(bad, AppStorage.BudgetUnit.MB) is AppStorage.ParsedBudget.Invalid)
        }
        assertTrue(AppStorage.parseCustomBudget("9999999", AppStorage.BudgetUnit.GB) is AppStorage.ParsedBudget.Invalid)
    }

    @Test
    fun freeSpaceReserveClampsBetween256MiBAnd1GiB() {
        assertEquals(256L * AppStorage.MB_BYTES, AppStorage.computeFreeSpaceReserve(2L * AppStorage.GB_BYTES))
        assertEquals(AppStorage.GB_BYTES, AppStorage.computeFreeSpaceReserve(100L * AppStorage.GB_BYTES))
    }
}
