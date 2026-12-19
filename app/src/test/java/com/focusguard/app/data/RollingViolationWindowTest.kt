package com.focusguard.app.data

import org.junit.Assert.assertEquals
import org.junit.Test

class RollingViolationWindowTest {

    @Test fun twoHitsWithinWindowLock() {
        val w = RollingViolationWindow(5 * 60_000L)
        assertEquals(1.0, w.record("com.tiktok", 1_000), 0.0001)
        assertEquals(2.0, w.record("com.tiktok", 60_000), 0.0001)
        assertEquals(2.0, w.count("com.tiktok", 61_000), 0.0001)
    }

    @Test fun nonViolationDoesNotClear() {
        // 非违规不清零：只有时间窗过期才掉票
        val w = RollingViolationWindow(5 * 60_000L)
        assertEquals(1.0, w.record("com.tiktok", 0), 0.0001)
        // 中间没有任何 reset 调用；过 2 分钟后仍记着
        assertEquals(1.0, w.count("com.tiktok", 120_000), 0.0001)
        // 再命中 → 2 票
        assertEquals(2.0, w.record("com.tiktok", 130_000), 0.0001)
    }

    @Test fun windowExpires() {
        val w = RollingViolationWindow(5 * 60_000L)
        w.record("com.tiktok", 0)
        assertEquals(0.0, w.count("com.tiktok", 5 * 60_000L + 1), 0.0001)
    }

    @Test fun perPackageIsolation() {
        val w = RollingViolationWindow(5 * 60_000L)
        w.record("com.tiktok", 0)
        assertEquals(1.0, w.count("com.tiktok", 10_000), 0.0001)
        assertEquals(0.0, w.count("com.game", 10_000), 0.0001)
    }

    @Test fun clearPkgAfterEnforce() {
        val w = RollingViolationWindow(5 * 60_000L)
        w.record("com.tiktok", 0)
        w.clearPkg("com.tiktok")
        assertEquals(0.0, w.count("com.tiktok", 10_000), 0.0001)
    }

    @Test fun serializeRestoreSurvivesRestart() {
        val w = RollingViolationWindow(5 * 60_000L)
        w.record("com.tiktok", 1_000)
        val raw = w.serialize()
        val w2 = RollingViolationWindow(5 * 60_000L)
        w2.restore(raw)
        assertEquals(1.0, w2.count("com.tiktok", 2_000), 0.0001)
    }
}
