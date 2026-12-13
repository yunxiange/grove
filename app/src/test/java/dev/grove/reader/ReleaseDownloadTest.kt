package dev.grove.reader

import dev.grove.reader.data.*
import dev.grove.reader.domain.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.security.MessageDigest

class ReleaseDownloadTest {
    private data class Request(val url:URL,val authorization:String?,val accept:String?,val range:String?,val follows:Boolean)
    private class Fixture {
        val root=Files.createTempDirectory("grove-release-test").toFile()
        val cache=root.resolve("cache")
        val source=PdfFixture.write(root.resolve("source.pdf"),200_000)
        var link=ReleaseLink(RepoId("owner","repo"),"books/v1","书 + guide.pdf")
        var account="account-one"
        var updated="2026-12-01T00:00:00Z"
        var assetId=42L
        var digest:String?=null
        var size:Long?=null
        var metadataStatus=200
        var releaseId=99L
        var includeAsset=true
        var paginatedAssetPage:Int?=null
        var assetStatus=302
        var cdnStatus:Int?=null
        var signedHost="release-assets.githubusercontent.com"
        var location:String?=null
        var ignoreRange=false
        var badRange=false
        var failAt:Int?=null
        var readAction:(()->Unit)?=null
        val requests=mutableListOf<Request>()
        var transfers=0
        var authorizations=0
        fun client()=GitHubClient(cache,token={"private-token"},account={account},connectionFactory={url->object:HttpURLConnection(url) {
            val metadata=url.host=="api.github.com"&&url.path.contains("/releases/tags/")
            val assetsPage=url.host=="api.github.com"&&url.path.endsWith("/releases/$releaseId/assets")
            val api=url.host=="api.github.com"
            var offset=0L
            var number=0
            override fun connect()=Unit
            override fun disconnect()=Unit
            override fun usingProxy()=false
            override fun getResponseCode():Int {
                requests.add(Request(url,getRequestProperty("Authorization"),getRequestProperty("Accept"),getRequestProperty("Range"),instanceFollowRedirects))
                if(metadata)return metadataStatus
                if(assetsPage)return 200
                if(api&&assetStatus==302){authorizations++;return 302}
                number=++transfers
                offset=if(ignoreRange)0 else getRequestProperty("Range")?.substringAfter("bytes=")?.substringBefore('-')?.toLong()?:0
                return if(api)assetStatus else cdnStatus?:if(offset>0)206 else 200
            }
            override fun getHeaderField(name:String):String?=when(name) {
                "Location"->location?:"https://$signedHost/asset?signature=fresh-$authorizations"
                "Content-Range"->if(offset>0)"bytes ${if(badRange)offset+1 else offset}-${source.length()-1}/${source.length()}"else null
                else->null
            }
            override fun getContentLengthLong()=source.length()-offset
            override fun getInputStream():InputStream {
                if(metadata) {
                    val asset=JSONObject().put("id",assetId).put("name",link.assetName).put("size",size?:source.length())
                        .put("updated_at",updated).put("digest",digest?:JSONObject.NULL)
                        .put("url","https://attacker.invalid/never-trust-metadata-url")
                    val list=JSONArray()
                    if(paginatedAssetPage!=null){repeat(30){i->list.put(JSONObject().put("id",1000L+i).put("name","other-$i.pdf"))}}
                    else if(includeAsset)list.put(asset)
                    return JSONObject().put("id",releaseId).put("assets",list).toString().byteInputStream()
                }
                if(assetsPage) {
                    val page=url.query?.split('&')?.firstOrNull{it.startsWith("page=")}?.substringAfter("page=")?.toIntOrNull()?:1
                    val list=JSONArray()
                    if(page==paginatedAssetPage) {
                        list.put(JSONObject().put("id",assetId).put("name",link.assetName).put("size",size?:source.length())
                            .put("updated_at",updated).put("digest",digest?:JSONObject.NULL))
                    } else if(page<(paginatedAssetPage?:0)) {
                        repeat(100){i->list.put(JSONObject().put("id",2000L+page*100+i).put("name","p$page-$i.pdf"))}
                    }
                    return list.toString().byteInputStream()
                }
                return object:FilterInputStream(source.inputStream().apply{skip(offset)}) {
                    var position=offset
                    override fun read(buffer:ByteArray,start:Int,length:Int):Int {
                        readAction?.invoke()
                        val cutoff=failAt?.takeIf{number==1}
                        if(cutoff!=null&&position>=cutoff)throw IOException("network interrupted")
                        val count=super.read(buffer,start,if(cutoff!=null)minOf(length,(cutoff-position).toInt())else length)
                        if(count>0)position+=count
                        return count
                    }
                }
            }
        }})
        suspend fun read(progress:suspend (FileDownloadProgress)->Unit={}):Document =
            client().document(link.repo,link.ref,link.assetName,progress)
        fun files()=cache.walkTopDown().filter{it.isFile}.toList()
        fun sha256()="sha256:"+MessageDigest.getInstance("SHA-256").digest(source.readBytes()).joinToString(""){"%02x".format(it)}
        suspend fun failure(block:suspend ()->Unit={read()}):GitHubException {
            try{block();fail("Expected download failure")}catch(e:GitHubException){return e}
            throw AssertionError("unreachable")
        }
    }
    private fun fixture(block:suspend Fixture.()->Unit)=runBlocking {
        val fixture=Fixture()
        try{fixture.block()}finally{fixture.root.deleteRecursively()}
    }
    @Test fun privateAssetsUseAuthenticatedMetadataAndApiRedirectWithoutLeakingCredentials()=fixture {
        digest=sha256()
        val progress=mutableListOf<FileDownloadProgress>()
        val doc=read{progress.add(it)}
        assertArrayEquals(source.readBytes(),File(doc.attachment!!.localPath).readBytes())
        assertEquals(link.url,doc.url);assertEquals(link.target.key,doc.key)
        assertEquals(listOf("api.github.com","api.github.com",signedHost),requests.map{it.url.host})
        assertTrue(requests[0].url.toString().contains("/releases/tags/books%2Fv1"))
        assertEquals("/repos/owner/repo/releases/assets/42",requests[1].url.path)
        assertEquals("application/octet-stream",requests[1].accept)
        assertTrue(requests.take(2).all{it.authorization=="Bearer private-token"})
        assertNull(requests.last().authorization);assertTrue(requests.all{!it.follows})
        assertEquals(0L,progress.first().downloadedBytes)
        assertEquals(source.length(),progress.last().downloadedBytes)
        assertEquals(source.length(),progress.last().totalBytes)
    }
    @Test fun apiCanStreamDirectlyWithoutRedirecting()=fixture {
        assetStatus=200
        assertEquals(source.length(),File(read().attachment!!.localPath).length())
        assertEquals(2,requests.size);assertEquals("Bearer private-token",requests.last().authorization)
    }
    @Test fun interruptedTransfersResumeWith206UsingAFreshSignatureAndCacheHitsStillReauthorizeMetadata()=fixture {
        digest=sha256();failAt=65536
        failure()
        assertEquals(65536L,files().single{it.extension=="part"}.length())
        val progress=mutableListOf<FileDownloadProgress>()
        val doc=read{progress.add(it)}
        assertEquals(65536L,progress.first().downloadedBytes)
        assertArrayEquals(source.readBytes(),File(doc.attachment!!.localPath).readBytes())
        val cdn=requests.filter{it.url.host==signedHost}
        assertEquals(listOf(null,"bytes=65536-"),cdn.map{it.range})
        assertNotEquals(cdn.first().url,cdn.last().url)
        assertTrue(cdn.all{it.authorization==null})
        assertTrue(requests.filter{it.url.host=="api.github.com"}.all{it.range==null})
        assertFalse(files().any{it.extension=="part"})
        val count=requests.size
        assertEquals(doc.attachment,read().attachment)
        assertEquals(count+1,requests.size);assertTrue(requests.last().url.path.contains("/tags/"))
        metadataStatus=404
        assertEquals(404,failure().status)
    }
    @Test fun ignoredRangesAndInvalid206ResponsesRestartWithoutAppending()=fixture {
        for(invalid in listOf(false,true)) {
            cache.deleteRecursively();requests.clear();transfers=0
            failAt=65536;ignoreRange=false;badRange=false;failure()
            ignoreRange=!invalid;badRange=invalid
            val doc=read()
            assertArrayEquals(source.readBytes(),File(doc.attachment!!.localPath).readBytes())
        }
    }
    @Test fun changedAssetIdTimestampOrDigestDoesNotReuseOldCacheOrPartialBytes()=fixture {
        failAt=65536;failure();updated="2026-12-02T00:00:00Z"
        val first=read()
        assertNull(requests.last().range);assertFalse(files().any{it.extension=="part"})
        assetId++
        val second=read();assertNotEquals(first.attachment!!.localPath,second.attachment!!.localPath)
        digest=sha256()
        assertNotEquals(second.attachment!!.localPath,read().attachment!!.localPath)
    }
    @Test fun expiredSignedUrlsKeepPartialsAndRetryReauthorizes()=fixture {
        failAt=65536;failure();cdnStatus=403
        assertEquals(403,failure().status)
        assertEquals(65536L,files().single{it.extension=="part"}.length())
        cdnStatus=null;read()
        assertEquals("bytes=65536-",requests.last().range)
        assertEquals(3,authorizations)
    }
    @Test fun signedUrl401DoesNotInvalidateTheGitHubAccount()=fixture {
        failAt=65536;failure();cdnStatus=401
        val error=failure()
        assertNotEquals(401,error.status);assertTrue(error.message!!.contains("下载地址已过期"))
        assertEquals(65536L,files().single{it.extension=="part"}.length())
        cdnStatus=null;read()
        assertEquals("bytes=65536-",requests.last().range)
    }
    @Test fun badSignaturesAndChecksumsAreNeverCommittedOrRetained()=fixture {
        source.writeText("<html>sign in</html>")
        assertTrue(failure().message!!.contains("不是有效的 PDF"));assertTrue(files().isEmpty())
        PdfFixture.write(source);digest="sha256:"+"0".repeat(64)
        assertTrue(failure().message!!.contains("下载校验失败"));assertTrue(files().isEmpty())
    }
    @Test fun metadataSizeIsAuthoritativeEvenWhenContentLengthDisagrees()=fixture {
        size=source.length()-1
        assertTrue(failure().message!!.contains("大小校验失败"));assertTrue(files().isEmpty())
        size=source.length()+1
        assertTrue(failure().message!!.contains("大小校验失败"))
        assertFalse(files().any{it.extension!="part"})
    }
    @Test fun missingReleasesAssetsAndUnsupportedTypesGiveUsefulErrors()=fixture {
        metadataStatus=404
        assertTrue(failure().message!!.contains("未找到 Release"))
        metadataStatus=200;includeAsset=false
        assertTrue(failure().message!!.contains("未找到附件"))
        includeAsset=true;assetStatus=404
        assertTrue(failure().message!!.contains("未找到 Release 附件"))
        link=link.copy(assetName="archive.zip")
        assertTrue(failure().message!!.contains("暂不支持预览"))
    }
    @Test fun unsafeRedirectsAreRejectedBeforeOpeningAnotherConnection()=fixture {
        for(url in listOf("https://evil.test/asset","http://objects.githubusercontent.com/asset",
            "https://user@objects.githubusercontent.com/asset","https://objects.githubusercontent.com:444/asset",
            "https://objects.githubusercontent.com.evil.test/asset")) {
            requests.clear();location=url
            assertTrue(failure().message!!.contains("下载地址无效"))
            assertEquals(2,requests.size);assertTrue(requests.all{it.url.host=="api.github.com"})
        }
    }
    @Test fun accountSwitchesAbortTransfersAndSeparateCaches()=fixture {
        val first=read()
        account="account-two"
        val second=read();assertNotEquals(first.attachment!!.localPath,second.attachment!!.localPath)
        account="account-three";readAction={account="account-four"}
        try{read();fail("Account changes must cancel")}catch(_:CancellationException){}
        assertFalse(files().any{it.extension=="part"})
    }
    @Test fun systemPauseRetainsPartialButExplicitCancellationDiscardsIt()=fixture {
        for(paused in listOf(true,false)) {
            cache.deleteRecursively();var calls=0
            readAction={if(++calls==2)throw if(paused)DownloadPausedException()else CancellationException("cancel")}
            try{read();fail("Must cancel")}catch(_:CancellationException){}
            assertEquals(paused,files().any{it.extension=="part"})
            readAction=null
            read()
            assertEquals(if(paused)"bytes=65536-"else null,requests.last().range)
        }
    }
    @Test fun epubMobiAndAzw3UseTheirMagicBytesAndReleaseStreaming()=fixture {
        for(extension in listOf("epub","mobi","azw3")) {
            link=link.copy(assetName="book.$extension")
            source.writeBytes(if(extension=="epub")byteArrayOf(80,75,3,4)else ByteArray(100).apply{"BOOKMOBI".toByteArray().copyInto(this,60)})
            assertEquals(streamedPreviewType(link.assetName)!!.kind,read().attachment!!.kind)
        }
    }
    @Test fun assetsOverOneHundredMbStreamWithoutContentsApiLimits()=fixture {
        PdfFixture.write(source,105_000_000)
        val doc=read()
        assertTrue(File(doc.attachment!!.localPath).length()>100_000_000L)
        assertEquals(source.length(),File(doc.attachment!!.localPath).length())
        assertTrue(requests.none{it.url.path.contains("/contents/")})
    }
    @Test fun largeReleasesFallbackToPaginatedAssetsApi()=fixture {
        paginatedAssetPage=2
        val doc=read()
        assertEquals(source.length(),File(doc.attachment!!.localPath).length())
        assertTrue(requests.any{it.url.path.endsWith("/releases/$releaseId/assets")&&it.url.query=="per_page=100&page=2"})
    }
}
