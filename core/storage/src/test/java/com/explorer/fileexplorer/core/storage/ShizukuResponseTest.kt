package com.explorer.fileexplorer.core.storage

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ShizukuResponseTest {
    @Test
    fun `splits exit code from output`() {
        val result = parseShizukuResponse("0\nfile a\nfile b\n")
        assertTrue(result.isSuccess)
        assertEquals("file a\nfile b\n", result.output)
    }

    @Test
    fun `keeps non-zero exit codes and their output`() {
        val result = parseShizukuResponse("2\nls: Permission denied\n")
        assertFalse(result.isSuccess)
        assertEquals(2, result.exitCode)
        assertEquals("ls: Permission denied\n", result.output)
    }

    @Test
    fun `treats a payload without a leading exit code as a failure`() {
        assertEquals(1, parseShizukuResponse("no newline here").exitCode)
        assertEquals(1, parseShizukuResponse("\nleading newline").exitCode)
    }

    @Test
    fun `timeout exit code matches coreutils timeout`() {
        assertEquals(124, ShizukuShellService.TIMEOUT_EXIT_CODE)
    }
}
