package dev.grove.reader

import dev.grove.reader.data.*
import dev.grove.reader.domain.*
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.nio.file.Files
import java.util.Base64

class DownloadedBooksTest {
    private val repo=RepoId("owner","private")
    private fun fixture(block:(File,DownloadedBooks)->Unit) {
        val root=Files.createTempDirectory("grove-books-test").toFile()
        try{block(root,DownloadedBooks(root.resolve("files")){"100"})}finally{root.deleteRecursively()}
    }
    private fun add(root:File,books:DownloadedBooks,path:String="hashed--09402eb30984.epub",bytes:ByteArray=EpubFixture.bytes(),kind:PreviewKind=PreviewKind.EPUB,hint:String?=null):DownloadedBook {
        val source=root.resolve("cache/attachments/staging.part").apply{parentFile!!.mkdirs();writeBytes(bytes)}
        return books.commit(source,repo,"main",path,kind,"application/epub+zip","revision",hint){}
    }
    @Test fun threeCategoriesUseRealFilesAndCategoryClearsKeepBooksAndOtherPartials()=fixture {root,books->
        val book=add(root,books)
        val cache=root.resolve("cache")
        cache.resolve("attachments/100/incomplete.part").apply{parentFile!!.mkdirs();writeBytes(ByteArray(23))}
        cache.resolve("github/attachments/100/legacy").apply{parentFile!!.mkdirs();writeBytes(ByteArray(31))}
        cache.resolve("github/response.json").writeBytes(ByteArray(7))
        cache.resolve("attachments/image").writeBytes(ByteArray(11))
        val manager=ContentCache(cache)
        assertEquals(StorageUsage(23,1),manager.usage().first)
        assertEquals(StorageUsage(49,3),manager.usage().second)
        assertEquals(book.size,books.list().sumOf{it.size})
        manager.clearTemporary()
        assertEquals(StorageUsage(23,1),manager.usage().first);assertEquals(StorageUsage(),manager.usage().second)
        assertNotNull(books.open(book));assertTrue(File(book.localPath).exists())
        cache.resolve("github/new.json").writeText("keep")
        manager.clearUnfinished()
        assertEquals(StorageUsage(),manager.usage().first);assertEquals(4L,manager.usage().second.bytes)
        assertNotNull(books.open(book))
    }
    @Test fun sidecarIsAtomicBoundedAndCorruptionDoesNotHideOtherBooks()=fixture {root,books->
        val first=add(root,books);val second=add(root,books,"second.epub")
        val meta=File(first.localPath+".meta.json")
        val json=JSONObject(meta.readText())
        assertEquals(repo.fullName,json.getString("repo"));assertEquals(first.size,json.getLong("size"))
        assertEquals("纸上漫游",first.displayName);assertFalse(File(meta.path+".tmp").exists())
        meta.writeText("{corrupted")
        assertEquals(listOf(second.localPath),books.list().map{it.localPath})
        assertNull(books.open(first))
        File(second.localPath+".meta.json").writeText(" ".repeat(17000))
        assertTrue(books.list().isEmpty())
    }
    @Test fun titleFallbacksUseLinkHintThenCleanFileNameAndMobiMetadata()=fixture {root,books->
        val epub=EpubFixture.bytes().let{bytes->
            // Rebuild the small fixture with a placeholder OPF title.
            val output=java.io.ByteArrayOutputStream()
            java.util.zip.ZipInputStream(bytes.inputStream()).use{input->java.util.zip.ZipOutputStream(output).use{zip->
                while(true){val entry=input.nextEntry?:break;var content=input.readBytes()
                    if(entry.name.endsWith(".opf"))content=content.toString(Charsets.UTF_8).replace("纸上漫游","untitled").toByteArray()
                    zip.putNextEntry(java.util.zip.ZipEntry(entry.name));zip.write(content);zip.closeEntry()
                }
            }};output.toByteArray()
        }
        assertEquals("链接中的书名",add(root,books,"one.epub",epub,hint="链接中的书名").displayName)
        assertEquals("stock essentials",add(root,books,"stock-essentials--09402eb30984.pdf","%PDF-1.7".toByteArray(),PreviewKind.PDF).displayName)
        val mobi=listOf(File("../reader/fixtures/mobi/alice.mobi"),File("reader/fixtures/mobi/alice.mobi")).first{it.isFile}
        assertTrue(add(root,books,"unreadable.azw3",mobi.readBytes(),PreviewKind.MOBI).displayName.contains("Alice",ignoreCase=true))
    }
    @Test fun openingUpdatesOnlyLastOpenedAndDeletionKeepsOtherBooks()=fixture {root,books->
        val first=add(root,books);val second=add(root,books,"second.epub")
        val meta=File(first.localPath+".meta.json");val data=JSONObject(meta.readText()).put("lastOpenedAt",1)
        meta.writeText(data.toString())
        assertEquals(first.key,books.open(first)!!.key)
        val opened=books.find(repo,"main",first.path)!!
        assertTrue(opened.lastOpenedAt>1);assertEquals(first.downloadedAt,opened.downloadedAt)
        books.delete(first)
        assertFalse(File(first.localPath).exists());assertFalse(meta.exists());assertNotNull(books.open(second))
    }
    @Test fun accountCleanupRemovesCurrentBooksAndBothAttachmentLayoutsOnly()=fixture {root,_->
        var account="100"
        val cache=root.resolve("cache/github")
        val api=GitHubClient(cache,account={account},filesDir=root.resolve("files"))
        val first=add(root,api.books);account="200";val second=add(root,api.books)
        val hash=fileHash(account)
        root.resolve("cache/attachments/$hash/partial.part").apply{parentFile!!.mkdirs();writeText("partial")}
        root.resolve("cache/github/attachments/$hash/legacy").apply{parentFile!!.mkdirs();writeText("legacy")}
        api.clearAccountFiles()
        assertTrue(File(first.localPath).exists());assertFalse(File(second.localPath).exists())
        assertFalse(root.resolve("cache").walkTopDown().any{it.isFile})
        assertTrue(api.books.list().isEmpty());account="100";assertNotNull(api.books.open(first))
    }
    @Test fun symlinkedBooksAndCacheDirectoriesNeverReadOrDeleteOutsideData()=fixture {root,books->
        val book=add(root,books)
        val outside=root.resolve("outside").apply{mkdirs()};val secret=outside.resolve("secret").apply{writeText("private")}
        File(book.localPath).delete();Files.createSymbolicLink(File(book.localPath).toPath(),secret.toPath())
        assertNull(books.open(book));books.clear();assertEquals("private",secret.readText())
        val dir=root.resolve("files/books/${fileHash("100")}");dir.deleteRecursively()
        Files.createSymbolicLink(dir.toPath(),outside.toPath())
        assertTrue(books.list().isEmpty());books.clear();assertEquals("private",secret.readText())
        val cacheLink=root.resolve("cache-link");Files.createSymbolicLink(cacheLink.toPath(),outside.toPath())
        ContentCache(cacheLink).clear();assertEquals(0L,ContentCache(cacheLink).size());assertTrue(secret.exists())
    }
    @Test fun failedMetadataRequestFallsBackToCurrentAccountLocalBookButPermissionFailureDoesNot()=fixture {root,_->runBlocking {
        var account="100";var online=true;var status=200
        val api=GitHubClient(root.resolve("cache/github"),account={account},filesDir=root.resolve("files"),connectionFactory={url->
            if(!online)throw IOException("offline")
            object:HttpURLConnection(url){
                override fun connect()=Unit
                override fun disconnect()=Unit
                override fun usingProxy()=false
                override fun getResponseCode()=status
                override fun getInputStream()=JSONObject().put("path","book.epub").put("size",EpubFixture.bytes().size)
                    .put("sha","revision").put("encoding","base64").put("content",Base64.getEncoder().encodeToString(EpubFixture.bytes())).toString().byteInputStream()
            }
        })
        val first=api.document(repo,"main","book.epub");online=false
        assertEquals(first,api.document(repo,"main","book.epub"))
        account="200"
        try{api.document(repo,"main","book.epub");fail("Other account must not open private book")}catch(_:IOException){}
        account="100";online=true;status=403
        try{api.document(repo,"main","book.epub");fail("Permission failure must be respected")}catch(e:GitHubException){assertEquals(403,e.status)}
    }}
    @Test fun anotherClientClearingAccountWhileMetadataIsInFlightPreventsALateCommit()=fixture {root,_->runBlocking {
        val cache=root.resolve("cache/github");val files=root.resolve("files")
        val clearer=GitHubClient(cache,account={"100"},filesDir=files)
        val api=GitHubClient(cache,token={"private"},account={"100"},filesDir=files,connectionFactory={url->object:HttpURLConnection(url){
            override fun connect()=Unit
            override fun disconnect()=Unit
            override fun usingProxy()=false
            override fun getResponseCode()=200
            override fun getInputStream():java.io.InputStream {
                clearer.clearAccountFiles()
                return JSONObject().put("path","book.epub").put("sha","revision").put("encoding","base64")
                    .put("content",Base64.getEncoder().encodeToString(EpubFixture.bytes())).toString().byteInputStream()
            }
        }})
        try{api.document(repo,"main","book.epub");fail("A cleared account must reject its old in-flight work")}
        catch(_:kotlinx.coroutines.CancellationException){}
        assertTrue(api.books.list().isEmpty());assertFalse(files.walkTopDown().any{it.isFile})
    }}
}
