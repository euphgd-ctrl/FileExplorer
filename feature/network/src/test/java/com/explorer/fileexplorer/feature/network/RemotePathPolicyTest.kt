package com.explorer.fileexplorer.feature.network

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class RemotePathPolicyTest {
    @Test
    fun `goes up one level at a time`() {
        assertEquals("/share", remoteParentPath("/share/photos"))
        assertEquals("/share/photos", remoteParentPath("/share/photos/2024/"))
        assertEquals("/", remoteParentPath("/share"))
    }

    @Test
    fun `has no parent at the connection root`() {
        assertNull(remoteParentPath("/"))
        assertNull(remoteParentPath(""))
    }
}
