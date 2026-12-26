package app.aetherfiles.core.pdf

import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File

class PdfTrailerInspectorTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `classic xref trailer without Encrypt is unencrypted`() {
        val pdf = writePdf("plain.pdf", classicPdf(trailerExtras = "/ID [<ab12><cd34>]"))
        assertEquals(false, PdfTrailerInspector.isEncrypted(pdf))
    }

    @Test
    fun `classic xref trailer with Encrypt is encrypted`() {
        val pdf = writePdf("locked.pdf", classicPdf(trailerExtras = "/ID [<ab12><cd34>] /Encrypt 3 0 R"))
        assertEquals(true, PdfTrailerInspector.isEncrypted(pdf))
    }

    @Test
    fun `comment mentioning Encrypt bails out safely and adjacent delimiter is detected`() {
        val commented = writePdf("comment.pdf", classicPdf(trailerExtras = "% /Encrypt 3 0 R\n/ID [<ab12><cd34>]"))
        assertNull(PdfTrailerInspector.isEncrypted(commented))

        val hexEscaped = writePdf("hex.pdf", classicPdf(trailerExtras = "/#45ncrypt 3 0 R"))
        assertNull(PdfTrailerInspector.isEncrypted(hexEscaped))

        val adjacent = writePdf("adjacent.pdf", classicPdf(trailerExtras = "/Encrypt<< /Filter /Standard /V 4 >>"))
        assertEquals(true, PdfTrailerInspector.isEncrypted(adjacent))
    }

    @Test
    fun `multiple xref subsections and nested dictionaries are walked`() {
        val pdf = writePdf(
            "sections.pdf",
            classicPdf(
                trailerExtras = "/Info << /Title (Not /Encrypt >> here) >> /Encrypt << /Filter /Standard /V 5 >>",
                splitSubsections = true,
            ),
        )
        assertEquals(true, PdfTrailerInspector.isEncrypted(pdf))
    }

    @Test
    fun `xref stream dictionary is inspected`() {
        assertEquals(true, PdfTrailerInspector.isEncrypted(writePdf("xs_locked.pdf", xrefStreamPdf(encrypted = true))))
        assertEquals(false, PdfTrailerInspector.isEncrypted(writePdf("xs_plain.pdf", xrefStreamPdf(encrypted = false))))
    }

    @Test
    fun `malformed files return null instead of guessing`() {
        assertNull(PdfTrailerInspector.isEncrypted(writePdf("junk.pdf", "not a pdf at all, just some bytes".toByteArray())))
        val badOffset = String(classicPdf(trailerExtras = ""), Charsets.ISO_8859_1)
            .replace(Regex("startxref\\s+\\d+"), "startxref\n999999")
        assertNull(PdfTrailerInspector.isEncrypted(writePdf("bad_offset.pdf", badOffset.toByteArray(Charsets.ISO_8859_1))))
        assertNull(PdfTrailerInspector.isEncrypted(File(tempFolder.root, "missing.pdf")))
    }

    @Test
    fun `pdfbox generated documents are classified correctly`() {
        val plain = tempFolder.newFile("pdfbox_plain.pdf")
        PDDocument().use { doc ->
            doc.addPage(PDPage())
            doc.save(plain)
        }
        assertEquals(false, PdfTrailerInspector.isEncrypted(plain))

        val locked = tempFolder.newFile("pdfbox_locked.pdf")
        PDDocument().use { doc ->
            doc.addPage(PDPage())
            doc.protect(StandardProtectionPolicy("owner", "user", AccessPermission()).apply { encryptionKeyLength = 128 })
            doc.save(locked)
        }
        assertEquals(true, PdfTrailerInspector.isEncrypted(locked))
    }

    private fun writePdf(name: String, bytes: ByteArray): File =
        File(tempFolder.root, name).apply { writeBytes(bytes) }

    private fun classicPdf(trailerExtras: String, splitSubsections: Boolean = false): ByteArray {
        val out = ByteArrayOutputStream()
        fun emit(text: String) = out.write(text.toByteArray(Charsets.ISO_8859_1))
        emit("%PDF-1.4\n")
        val catalog = out.size()
        emit("1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n")
        val pages = out.size()
        emit("2 0 obj\n<< /Type /Pages /Kids [] /Count 0 >>\nendobj\n")
        val xref = out.size()
        emit("xref\n")
        if (splitSubsections) {
            emit("0 1\n0000000000 65535 f\r\n")
            emit("1 2 \n")
        } else {
            emit("0 3\n0000000000 65535 f\r\n")
        }
        emit("%010d 00000 n\r\n".format(catalog))
        emit("%010d 00000 n\r\n".format(pages))
        emit("trailer\n<< /Size 3 /Root 1 0 R $trailerExtras >>\nstartxref\n$xref\n%%EOF\n")
        return out.toByteArray()
    }

    private fun xrefStreamPdf(encrypted: Boolean): ByteArray {
        val out = ByteArrayOutputStream()
        fun emit(text: String) = out.write(text.toByteArray(Charsets.ISO_8859_1))
        emit("%PDF-1.5\n")
        emit("1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n")
        emit("2 0 obj\n<< /Type /Pages /Kids [] /Count 0 >>\nendobj\n")
        val xref = out.size()
        val encrypt = if (encrypted) "/Encrypt 4 0 R " else ""
        emit("3 0 obj\n<< /Type /XRef /Size 4 /W [1 2 1] /Root 1 0 R ${encrypt}/Length 4 >>\nstream\n")
        out.write(byteArrayOf(0x01, 0x00, 0x09, 0x00))
        emit("\nendstream\nendobj\nstartxref\n$xref\n%%EOF\n")
        return out.toByteArray()
    }
}
