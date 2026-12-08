package com.example.datapad.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SecureFolderTest {

    private val tree = "content://com.android.externalstorage.documents/tree/"
    private fun path(id: String) = SecureFolder.path(tree + id, "/storage/emulated/0")

    @Test
    fun pickedFoldersBecomePaths() {
        assertEquals("/storage/emulated/0/Secret", path("primary%3ASecret"))
        assertEquals("/storage/emulated/0/My Plans/a+b", path("primary%3AMy%20Plans%2Fa+b"))
        assertEquals("/storage/emulated/0/Documents/x", path("home%3Ax"))
        assertEquals("/storage/1A2B-3C4D/Secret", path("1A2B-3C4D%3ASecret"))
        assertEquals("/storage/emulated/0", path("primary%3A"))
    }

    @Test
    fun anythingElseIsNone() {
        assertNull(path("primary%3A..%2F..%2Fdata"))
        assertNull(path("..%2F..%3Ax"))
        assertNull(path("msf%3A12"))
        assertNull(path("nonsense"))
        assertNull(path("primary%3A%zz"))
        assertNull(SecureFolder.path("content://com.android.providers.downloads.documents/tree/primary%3Ax", "/s"))
        assertNull(SecureFolder.path("", "/s"))
    }
}
