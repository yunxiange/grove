package dev.grove.reader

import android.app.Application
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import dev.grove.reader.data.GitHubClient
import dev.grove.reader.domain.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.FilterInputStream
import java.net.HttpURLConnection
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28])
class ReleaseNavigationTest {
    private lateinit var model:GroveViewModel
    private lateinit var app:Application
    private val gate=CountDownLatch(1)
    private val transfers=AtomicInteger()
    private val completed=AtomicInteger()
    private val metadata=AtomicInteger()
    private val repo=RepoId("owner","notes")
    private val markdown="[Read book](../../releases/download/books-v1/book.epub)"
    private var name="book.epub"
    @Before fun setup() {
        app=ApplicationProvider.getApplicationContext()
        app.getSharedPreferences("grove.account",0).edit().clear().commit()
        app.getSharedPreferences("grove.reading",0).edit().clear().commit()
        app.cacheDir.listFiles().orEmpty().forEach{it.deleteRecursively()}
        model=GroveViewModel(app)
        val api=GitHubClient(app.cacheDir.resolve("github"),token={"test-token"},connectionFactory={url->object:HttpURLConnection(url) {
            val cdn=url.host=="release-assets.githubusercontent.com"
            override fun connect()=Unit
            override fun disconnect(){if(cdn)completed.incrementAndGet()}
            override fun usingProxy()=false
            override fun getResponseCode():Int {
                assertFalse(instanceFollowRedirects)
                if(cdn){assertNull(getRequestProperty("Authorization"));transfers.incrementAndGet();return 200}
                assertEquals("Bearer test-token",getRequestProperty("Authorization"))
                return if(url.path.contains("/assets/"))302 else 200
            }
            override fun getHeaderField(key:String):String?=if(key=="Location")"https://release-assets.githubusercontent.com/book?signature=test"else null
            override fun getContentLengthLong()=128000L
            override fun getInputStream():java.io.InputStream {
                if(cdn)return object:FilterInputStream(ByteArray(128000).apply{
                    if(name.endsWith("pdf"))"%PDF-1.4".toByteArray().copyInto(this)else{this[0]=80;this[1]=75}
                }.inputStream()) {
                    override fun read(buffer:ByteArray,offset:Int,length:Int):Int {
                        check(gate.await(30,TimeUnit.SECONDS))
                        return super.read(buffer,offset,length)
                    }
                }
                if(url.path.contains("/releases/tags/")) {
                    metadata.incrementAndGet()
                    return JSONObject().put("assets",JSONArray().put(JSONObject().put("id",42).put("name",name)
                        .put("size",128000).put("updated_at","2026-12-01T00:00:00Z"))).toString().byteInputStream()
                }
                return JSONObject().put("path","notes/README.md").put("encoding","base64")
                    .put("content",Base64.getEncoder().encodeToString(markdown.toByteArray())).toString().byteInputStream()
            }
        }})
        GroveViewModel::class.java.getDeclaredField("api").apply{isAccessible=true}.set(model,api)
        model.openBookmark(Bookmark(repo,"main","notes/README.md"))
        await{model.state.value.document?.markdown==true}
    }
    @After fun cleanup(){gate.countDown();model.logout()}
    private fun await(condition:()->Boolean) {
        val end=System.nanoTime()+10_000_000_000L
        do{shadowOf(Looper.getMainLooper()).idle();if(condition())return;Thread.sleep(2)}while(System.nanoTime()<end)
        fail("Release navigation did not reach expected state: ${model.state.value}")
    }
    @Test fun clickingRelativeMarkdownReleaseLinkDownloadsInBackgroundAndOpensWithSavedProgressAndBookmarks() {
        val original=model.state.value.document!!
        assertTrue(original.content.contains(markdown))
        assertTrue(model.followLink("../../releases/download/books-v1/book.epub"))
        await{model.state.value.downloadProgress!=null&&transfers.get()==1}
        assertEquals("release:books-v1",model.state.value.openingDocument?.ref)
        assertEquals(PreviewKind.EPUB,model.state.value.downloadProgress?.kind)
        assertTrue(shadowOf(app).allStartedServices.any{it.component?.className==DocumentDownloadService::class.java.name})
        model.navigate(Destination.PROFILE);gate.countDown();await{completed.get()==1}
        assertNull(model.state.value.document)
        model.navigate(Destination.LIBRARY);await{model.state.value.document?.attachment!=null}
        val book=model.state.value.document!!
        await{!model.state.value.cacheBusy}
        assertEquals("Read book",model.state.value.downloadedBooks.single().displayName)
        assertEquals("https://github.com/owner/notes/releases/download/books-v1/book.epub",book.url)
        model.progress(book.key,.6f);model.flushProgress();model.toggleBookmark()
        val bookmark=model.state.value.bookmarks.single()
        assertEquals(book.key,bookmark.key)
        model.back();assertEquals(original,model.state.value.document)
        model.openBookmark(bookmark);await{model.state.value.document?.key==book.key}
        assertEquals(.6f,model.state.value.progress,.001f)
        assertEquals(1,transfers.get());assertEquals(2,metadata.get())
    }
    @Test fun crossRepositoryReleaseNavigationRestoresTheOriginalRepositoryOnBackAndSavesPdfProgress() {
        name="book.pdf"
        assertTrue(model.followLink("https://github.com/another/library/releases/download/books-v1/book.pdf"))
        await{model.state.value.downloadProgress!=null&&transfers.get()==1}
        gate.countDown();await{model.state.value.document?.attachment?.kind==PreviewKind.PDF}
        val doc=model.state.value.document!!
        assertEquals(RepoId("another","library"),doc.repo)
        assertEquals(doc.repo,model.state.value.project?.id)
        model.progress(doc.key,.75f);model.flushProgress();model.toggleBookmark()
        assertEquals(.75f,model.state.value.resume!!.progress,.001f)
        val bookmark=model.state.value.bookmarks.single()
        model.back();assertEquals(repo,model.state.value.project?.id)
        model.openBookmark(bookmark);await{model.state.value.document?.key==doc.key}
        assertEquals(.75f,model.state.value.progress,.001f)
    }
    @Test fun rendererResolvedRawLinksAreInterceptedBeforeContentsNavigation() {
        assertTrue(model.followLink("https://raw.githubusercontent.com/owner/notes/releases/download/books-v1/book.epub"))
        await{model.state.value.downloadProgress!=null&&transfers.get()==1}
        gate.countDown();await{model.state.value.document?.attachment?.kind==PreviewKind.EPUB}
        assertEquals(1,metadata.get())
    }
    @Test fun unsupportedReleaseLinksShowAnErrorWithoutDownloading() {
        val original=model.state.value.document
        assertTrue(model.followLink("https://github.com/owner/notes/releases/download/books-v1/books.zip"))
        assertTrue(model.state.value.error!!.contains("暂不支持预览"))
        assertEquals(original,model.state.value.document)
        assertEquals(0,metadata.get());assertEquals(0,transfers.get())
        assertFalse(model.followLink("https://example.com/book.epub"))
    }
}
