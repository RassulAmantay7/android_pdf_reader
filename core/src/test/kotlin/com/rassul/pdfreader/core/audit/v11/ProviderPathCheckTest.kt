package com.rassul.pdfreader.core.audit.v11

import com.rassul.pdfreader.core.provider.ProviderPathCheck
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assume
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** FR-59: путь провайдера — только внутри своей папки (канонический вид). */
class ProviderPathCheckTest {
    private fun tmpRoot(): File = Files.createTempDirectory("ppc").toFile().apply { deleteOnExit() }

    @Test fun insideIsAccepted() {
        val root = tmpRoot()
        val base = File(root, "share").apply { mkdirs() }
        File(base, "x1").mkdirs(); File(base, "x1/a.png").writeText("1")
        assertEquals(File(base, "x1/a.png").canonicalFile, ProviderPathCheck.resolve(base, listOf("x1", "a.png")))
        // несуществующий файл внутри — тоже допустим (решает вызывающий)
        assertEquals(File(base, "new.jpg").canonicalFile, ProviderPathCheck.resolve(base, listOf("new.jpg")))
    }

    @Test fun traversalRejected() {
        val root = tmpRoot()
        val base = File(root, "share").apply { mkdirs() }
        File(root, "databases").mkdirs(); File(root, "databases/x").writeText("secret")
        for (segs in listOf(
            listOf("..", "..", "databases", "x"), listOf("..", "databases", "x"), listOf("."), listOf(""),
            listOf("a/../../databases"), listOf("a\\..\\x"), listOf("x\u0000.png"), emptyList(),
        )) assertNull("$segs", ProviderPathCheck.resolve(base, segs))
        // «сосед с тем же префиксом» не считается вложенным
        val sib = File(root, "share2").apply { mkdirs() }
        File(sib, "f").writeText("1")
        assertNull(ProviderPathCheck.resolve(base, listOf("..", "share2", "f")))
    }

    @Test fun symlinkOutRejected() {
        val root = tmpRoot()
        val base = File(root, "share").apply { mkdirs() }
        val outside = File(root, "databases").apply { mkdirs() }
        File(outside, "x").writeText("secret")
        try { Files.createSymbolicLink(File(base, "ln").toPath(), outside.toPath()) } catch (e: Exception) {
            Assume.assumeNoException("символические ссылки недоступны", e)
        }
        assertNull(ProviderPathCheck.resolve(base, listOf("ln", "x")))
    }

    @Test fun mime() {
        assertEquals("application/pdf", ProviderPathCheck.mimeOf("a.PDF"))
        assertEquals("image/png", ProviderPathCheck.mimeOf("doc_стр-01.png"))
        assertEquals("image/jpeg", ProviderPathCheck.mimeOf("x.jpeg"))
        assertEquals("image/jpeg", ProviderPathCheck.mimeOf("x.JPG"))
        assertEquals("application/octet-stream", ProviderPathCheck.mimeOf("noext"))
    }
}
