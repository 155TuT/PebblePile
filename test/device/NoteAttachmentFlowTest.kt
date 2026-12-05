package com.pebblepile.android

import android.app.Activity
import android.content.ClipData
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.provider.MediaStore
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 29)
class NoteAttachmentFlowTest {
    @get:Rule val ui = createEmptyComposeRule()
    private val app get() = ApplicationProvider.getApplicationContext<PebblePileApplication>()

    @Test fun selectedFilesSurviveClosingTheDraftAndCanBeSentWithoutText() {
        val originals = mutableListOf<Uri>()
        fun fixture(name: String, type: String, write: (OutputStream) -> Unit): Uri {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, type)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = requireNotNull(app.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values))
            originals += uri
            requireNotNull(app.contentResolver.openOutputStream(uri)).use(write)
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            app.contentResolver.update(uri, values, null, null)
            return uri
        }
        val key = UUID.randomUUID().toString().take(8)
        val image = "画稿-$key.png"
        val doc = "讲义-$key.docx"
        val pdf = "书单-$key.pdf"
        val removed = "草图-$key.txt"
        val wordType = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        val documentBytes = ByteArrayOutputStream().also { bytes ->
            ZipOutputStream(bytes).use { zip ->
                fun entry(path: String, xml: String) {
                    zip.putNextEntry(ZipEntry(path))
                    zip.write(xml.toByteArray())
                    zip.closeEntry()
                }
                val packages = "http://schemas.openxmlformats.org/package/2006"
                val office = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
                entry("[Content_Types].xml", """<Types xmlns="$packages/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/></Types>""")
                entry("_rels/.rels", """<Relationships xmlns="$packages/relationships"><Relationship Id="rId1" Type="$office/officeDocument" Target="word/document.xml"/></Relationships>""")
                entry("word/document.xml", """<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body><w:p><w:r><w:t>读书记录</w:t></w:r></w:p></w:body></w:document>""")
            }
        }.toByteArray()
        val pdfBytes = ByteArrayOutputStream().also { bytes ->
            val document = PdfDocument()
            try {
                val page = document.startPage(PdfDocument.PageInfo.Builder(160, 160, 1).create())
                page.canvas.drawText("Reading list", 12f, 28f, Paint())
                document.finishPage(page)
                document.writeTo(bytes)
            } finally {
                document.close()
            }
        }.toByteArray()
        val drafts = CaptureDraftStore(app)
        val before = drafts.load()
        drafts.save(CaptureDraft())
        try {
            val pic = fixture(image, "image/png") {
                val bitmap = Bitmap.createBitmap(32, 20, Bitmap.Config.ARGB_8888)
                bitmap.eraseColor(android.graphics.Color.GREEN)
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
                bitmap.recycle()
            }
            val file = fixture(doc, wordType) { it.write(documentBytes) }
            val book = fixture(pdf, "application/pdf") { it.write(pdfBytes) }
            val extra = fixture(removed, "text/plain") { it.write("待移除".toByteArray()) }
            val owner = object : ActivityResultRegistryOwner {
                override val activityResultRegistry = object : ActivityResultRegistry() {
                    override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
                                                 input: I, options: ActivityOptionsCompat?) {
                        assertTrue(contract is ActivityResultContracts.OpenMultipleDocuments)
                        val clip = ClipData.newRawUri("本地测试资料", pic).apply {
                            addItem(ClipData.Item(file))
                            addItem(ClipData.Item(book))
                            addItem(ClipData.Item(extra))
                        }
                        dispatchResult(requestCode, Activity.RESULT_OK, Intent().also { it.clipData = clip })
                    }
                }
            }
            var saved: String? = null
            fun launch() = ActivityScenario.launch(MainActivity::class.java).also { activity ->
                activity.onActivity {
                    it.setContent {
                        CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                            PebbleComponentTheme {
                                var conversation by remember { mutableStateOf<String?>(null) }
                                key(conversation) {
                                    val draft = rememberCaptureDraft(drafts, conversation)
                                    HomeEntryScreen(app.coreApi, draft, { drafts.save(it, conversation) }, {}, { _, _ -> },
                                        { thread, record -> saved = record; conversation = thread }, conversation)
                                }
                            }
                        }
                    }
                }
            }
            launch().use {
                ui.onNodeWithContentDescription("添加材料").performClick()
                ui.waitUntil(15_000) { drafts.load().attachments.size == 4 }
                ui.onNode(hasTestTag("draft_attachments") and hasAnyAncestor(hasTestTag("note_composer"))).assertExists()
                val id = drafts.load().attachments.single { it.name == removed }.id
                ui.onNodeWithTag("draft_attachments").performScrollToNode(hasTestTag("attachment_$id"))
                ui.onNodeWithContentDescription("移除 $removed").performClick()
                ui.waitUntil(5_000) { drafts.load().attachments.size == 3 }
            }
            // The next launch must only need PebblePile's own copies.
            originals.forEach { app.contentResolver.delete(it, null, null) }
            originals.clear()
            launch().use {
                ui.onNodeWithContentDescription("预览 $image").performClick()
                ui.onNodeWithContentDescription("关闭").performClick()
                ui.onNodeWithContentDescription("发送").performClick()
                ui.waitUntil(10_000) { saved != null }
                val record = requireNotNull(app.coreApi.getRecordDetail(requireNotNull(saved))).record
                assertTrue(record.rawText.isBlank())
                assertEquals(listOf(image, doc, pdf), record.noteAttachments.map { it.name })
                assertTrue(drafts.load().attachments.isEmpty())
                ui.onNodeWithContentDescription("预览 $image").performClick()
                ui.onNodeWithContentDescription("关闭").performClick()
                fun assertDocument(name: String, mime: String, expected: ByteArray) {
                    val intent = NoteAttachmentFiles(app).intent(record.noteAttachments.single { it.name == name })
                    val uri = requireNotNull(intent.data)
                    assertEquals(Intent.ACTION_VIEW, intent.action)
                    assertEquals("content", uri.scheme)
                    assertEquals(mime, intent.type)
                    assertEquals(mime, app.contentResolver.getType(uri))
                    assertTrue(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
                    assertEquals(0, intent.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                    assertEquals(uri, requireNotNull(intent.clipData).getItemAt(0).uri)
                    assertArrayEquals(expected, app.contentResolver.openInputStream(uri)!!.use { it.readBytes() })
                }
                assertDocument(doc, wordType, documentBytes)
                assertDocument(pdf, "application/pdf", pdfBytes)
            }
        } finally {
            originals.forEach { app.contentResolver.delete(it, null, null) }
            drafts.save(before)
        }
    }
}
