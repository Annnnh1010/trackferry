package com.trackferry.nativeapp.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class DiagLogRedactTest {
    @Test
    fun hidesTokensAndPasswords() {
        val out = DiagLog.redact("GET /api/stream?id=7&token=abc123&x=1 Authorization: Bearer eyJ.fake.sig password=hunter2")
        assertFalse(out.contains("abc123"))
        assertFalse(out.contains("eyJ.fake.sig"))
        assertFalse(out.contains("hunter2"))
        assertEquals(true, out.contains("id=7"))
        assertEquals(true, out.contains("token=***"))
    }

    @Test
    fun leavesPlainTextAlone() {
        val text = "播放失败：ERROR_CODE_IO_NETWORK_CONNECTION_FAILED（输出 local）"
        assertEquals(text, DiagLog.redact(text))
    }
}
