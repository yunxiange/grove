package dev.grove.reader

import android.app.Application
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import dev.grove.reader.data.*
import dev.grove.reader.domain.*
import dev.grove.reader.ui.GroveApp
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],qualifiers="w393dp-h851dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DownloadedBooksUiTest {
    @get:Rule val compose=createAndroidComposeRule<ComponentActivity>()
    private lateinit var app:Application
    private lateinit var model:GroveViewModel
    private lateinit var first:DownloadedBook
    private lateinit var second:DownloadedBook
    private lateinit var store:ReadingStore
    private var requests=0
    @Before fun setup() {
        app=ApplicationProvider.getApplicationContext()
        app.getSharedPreferences("grove.account",0).edit().clear().putString("accountId","100").putString("login","reader").commit()
        app.getSharedPreferences("grove.reading.user.100",0).edit().clear().commit()
        app.cacheDir.deleteRecursively();app.filesDir.resolve("books").deleteRecursively()
        val api=GitHubClient(app.cacheDir.resolve("github"),account={"100"},filesDir=app.filesDir,connectionFactory={requests++;throw IOException("offline")})
        fun add(path:String,entries:Map<String,String>):DownloadedBook {
            val part=app.cacheDir.resolve("attachments/book.part").apply{parentFile!!.mkdirs();writeBytes(EpubFixture.bytes(entries))}
            return api.books.commit(part,RepoId("owner","repo"),"main",path,PreviewKind.EPUB,"application/epub+zip","revision",null){}
        }
        first=add("hashed-first.epub",EpubFixture.entries())
        second=add("hashed-second.epub",EpubFixture.entries().apply {
            this["OPS/book.opf"]=getValue("OPS/book.opf").replace("纸上漫游","另一册书")
            this["OPS/text/one.xhtml"]=getValue("OPS/text/one.xhtml").replace("</body>","<p>"+(0..5000).joinToString{it.toString()}+"</p></body>")
        })
        File(second.localPath+".meta.json").let{it.writeText(JSONObject(it.readText()).put("lastOpenedAt",1).toString())}
        model=GroveViewModel(app)
        GroveViewModel::class.java.getDeclaredField("api").apply{isAccessible=true}.set(model,api)
        store=ReadingStore(app,"100");store.saveProgress(Bookmark(first.repo,first.ref,first.path,.75f))
        store.saveBookmarks(listOf(Bookmark(first.repo,first.ref,first.path,.75f)))
        compose.setContent{GroveApp(model)}
        compose.onNodeWithText("我的").performClick()
        awaitStorage()
    }
    private fun awaitStorage()=compose.waitUntil(15_000){shadowOf(Looper.getMainLooper()).idle();!model.state.value.cacheBusy}
    private fun awaitText(text:String)=compose.waitUntil(15_000){shadowOf(Looper.getMainLooper()).idle();compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()}
    private fun openList(){compose.onNodeWithText("已下载书籍").performClick();awaitStorage()}
    private fun openCache(){compose.onNodeWithContentDescription("设置").performClick();compose.onNodeWithText("缓存管理").performClick();awaitStorage()}
    @Test fun profileListSortsOpensOfflineAndRestoresSavedChapterProgress() {
        compose.onNodeWithText("2 本 · ${size(first.size+second.size)}").assertExists()
        openList()
        assertTrue(compose.onNodeWithText("纸上漫游").fetchSemanticsNode().boundsInRoot.top<compose.onNodeWithText("另一册书").fetchSemanticsNode().boundsInRoot.top)
        compose.onNodeWithText("已读 75%").assertExists()
        compose.onNodeWithText("体积从大到小").performClick()
        assertTrue(compose.onNodeWithText("另一册书").fetchSemanticsNode().boundsInRoot.top<compose.onNodeWithText("纸上漫游").fetchSemanticsNode().boundsInRoot.top)
        compose.onNodeWithText("最近阅读").performClick()
        val before=requests
        compose.onNodeWithText("纸上漫游").performClick()
        awaitText("本章 50%")
        assertEquals(before,requests);assertEquals(first.key,model.state.value.document!!.key)
        assertEquals(first.localPath,model.state.value.document!!.attachment!!.localPath)
        assertEquals(.75f,model.state.value.progress,.001f)
        compose.runOnIdle{model.back()};awaitText("已下载书籍")
        assertTrue(model.state.value.downloadedBooksPage)
    }
    @Test fun deletingOneBookKeepsOtherTabsBooksBookmarksAndProgress() {
        compose.runOnIdle{model.navigate(Destination.LIBRARY);model.openDownloadedBook(first)}
        awaitStorage()
        compose.runOnIdle{model.navigate(Destination.SAVED);model.openDownloadedBook(second)}
        awaitStorage()
        compose.runOnIdle{model.navigate(Destination.PROFILE);model.openDownloadedBooks()};awaitStorage()
        compose.onNodeWithContentDescription("删除 纸上漫游").performClick()
        compose.onNodeWithText("仅删除「纸上漫游」的本机文件，保留书签与阅读进度。").assertExists()
        assertTrue(File(first.localPath).isFile)
        compose.onNodeWithText("删除",useUnmergedTree=true).performClick();awaitStorage()
        assertFalse(File(first.localPath).exists());assertTrue(File(second.localPath).isFile)
        assertEquals(first.key,store.bookmarks().single().key);assertEquals(.75f,store.progress(first.key),.001f)
        compose.runOnIdle{model.navigate(Destination.LIBRARY)}
        assertNull(model.state.value.document)
        compose.runOnIdle{model.navigate(Destination.SAVED)}
        assertEquals(second.localPath,model.state.value.document!!.attachment!!.localPath)
    }
    @Test fun cacheCategoriesClearIndependentlyAndBooksShortcutDismissesSheet() {
        app.cacheDir.resolve("attachments/100/pending.part").apply{parentFile!!.mkdirs();writeBytes(ByteArray(2048))}
        app.cacheDir.resolve("github/legacy").apply{parentFile!!.mkdirs();writeBytes(ByteArray(1024))}
        openCache()
        compose.onNodeWithText("未完成下载 · 1 份").assertExists()
        compose.onNodeWithText("2.0 KB").assertExists();compose.onNodeWithText("1.0 KB").assertExists()
        compose.onNodeWithText("清理临时缓存").performScrollTo().performClick();awaitStorage()
        assertEquals(0L,model.state.value.cacheUsage.temporary.bytes);assertEquals(2048L,model.state.value.cacheUsage.unfinished.bytes)
        assertTrue(File(first.localPath).isFile)
        compose.onNodeWithText("清理未完成").performScrollTo().performClick();awaitStorage()
        assertEquals(0,model.state.value.cacheUsage.unfinished.count);assertEquals(2,model.state.value.cacheUsage.books.count)
        compose.onAllNodesWithText("已下载书籍").onLast().performScrollTo().performClick();awaitText("纸上漫游")
        compose.onNodeWithContentDescription("关闭个人设置").assertDoesNotExist()
        assertTrue(model.state.value.downloadedBooksPage)
    }
    @Test fun clearAllRequiresConfirmationAndLogoutRemovesPersistedAccountBooks() {
        openCache()
        compose.onNodeWithText("全部清空").performScrollTo().performClick()
        assertTrue(File(first.localPath).isFile)
        compose.onNodeWithText("取消").performClick()
        assertTrue(File(first.localPath).isFile)
        compose.onNodeWithText("全部清空").performScrollTo().performClick()
        compose.onNodeWithText("确认清空").performClick();awaitStorage()
        assertEquals(0,model.state.value.cacheUsage.books.count)
        assertFalse(File(first.localPath).exists());assertEquals("reader",model.state.value.username)
        assertEquals(first.key,store.bookmarks().single().key);assertEquals(.75f,store.progress(first.key),.001f)
        // Seed another real persisted file and exercise the account exit path.
        val books=DownloadedBooks(app.filesDir){"100"}
        val file=books.target(first.repo,first.ref,first.path,"new").apply{writeBytes(EpubFixture.bytes())}
        books.index(file,first.repo,first.ref,first.path,first.kind,first.mimeType,"new")
        compose.runOnIdle{model.logout()};awaitStorage()
        assertFalse(file.exists());assertEquals("",model.state.value.username)
    }
    private fun size(bytes:Long)="%.1f KB".format(java.util.Locale.ROOT,bytes/1024.0)
}
