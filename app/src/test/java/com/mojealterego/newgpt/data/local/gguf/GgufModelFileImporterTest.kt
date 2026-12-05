package com.mojealterego.newgpt.data.local.gguf

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.io.ByteArrayInputStream
import java.io.File

@RunWith(RobolectricTestRunner::class)
class GgufModelFileImporterTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun validHeader(): ByteArray = ByteArray(24).apply {
        this[0] = 0x47
        this[1] = 0x47
        this[2] = 0x55
        this[3] = 0x46
        this[4] = 3
        this[8] = 1 // one tensor; little-endian uint64
    }

    @Test
    fun copiesSafDocumentIntoAppOwnedPathAndReusesSameUri() = kotlinx.coroutines.runBlocking {
        val uri = Uri.parse("content://test-provider/models/tiny.gguf")
        val bytes = validHeader() + byteArrayOf(1, 2, 3, 4)
        shadowOf(context.contentResolver).registerInputStream(uri, ByteArrayInputStream(bytes))
        File(context.filesDir, "models").deleteRecursively()

        val importer = GgufModelFileImporter(context)
        val importedPath = importer.importModel(uri.toString())
        val first = File(importedPath)
        assertTrue(first.isFile)
        assertFalse(importedPath.startsWith("content://"))
        assertTrue(first.isAbsolute)
        assertEquals(bytes.size.toLong(), first.length())
        assertTrue(first.readBytes().take(4).toByteArray().contentEquals(bytes.take(4).toByteArray()))

        val second = importer.import(uri)
        assertEquals(importedPath, second.absolutePath)
    }

    @Test
    fun rejectsNonGgufMagicAndNonGgufFilename() = kotlinx.coroutines.runBlocking {
        val invalidMagicUri = Uri.parse("content://test-provider/models/bad.gguf")
        shadowOf(context.contentResolver).registerInputStream(invalidMagicUri, ByteArrayInputStream(validHeader().also { it[0] = 0 }))
        val importer = GgufModelFileImporter(context)
        assertFalse(runCatching { importer.import(invalidMagicUri) }.isSuccess)

        val invalidNameUri = Uri.parse("content://test-provider/models/not-a-model.txt")
        shadowOf(context.contentResolver).registerInputStream(invalidNameUri, ByteArrayInputStream(validHeader()))
        assertFalse(runCatching { importer.import(invalidNameUri) }.isSuccess)
    }
}
