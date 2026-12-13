package dev.grove.reader

import dev.grove.reader.domain.*
import org.junit.Assert.*
import org.junit.Test

class ReleaseLinkTest {
    private val doc=Document(RepoId("owner","repo"),"main","notes/books/README.md","")
    @Test fun canonicalLinksSupportOtherRepositoriesAndDecodeEachSegmentOnce() {
        val link=parseReleaseLink("https://github.com/other/books/releases/download/books%2Fv1/%E4%B9%A6%20A%2BB%2520.epub?download=1#page",doc)!!
        assertEquals(RepoId("other","books"),link.repo)
        assertEquals("books/v1",link.tag);assertEquals("书 A+B%20.epub",link.assetName)
        assertEquals("https://github.com/other/books/releases/download/books%2Fv1/%E4%B9%A6%20A%2BB%2520.epub",link.url)
    }
    @Test fun relativeReleaseLinksUseTheCurrentRepository() {
        for(prefix in listOf("","./","../","../../","/")) {
            assertEquals(ReleaseLink(doc.repo,"v1","book.pdf"),parseReleaseLink("${prefix}releases/download/v1/book.pdf",doc))
        }
    }
    @Test fun rendererResolvedRawLinksStillOpenReleases() {
        for(prefix in listOf("","main/","main/notes/","main/notes/books/")) {
            assertEquals(ReleaseLink(doc.repo,"v1","book.mobi"),
                parseReleaseLink("https://raw.githubusercontent.com/owner/repo/${prefix}releases/download/v1/book.mobi",doc))
        }
        assertNull(parseReleaseLink("https://raw.githubusercontent.com/owner/repo/unrelated/releases/download/v1/book.pdf",doc))
        assertEquals(ReleaseLink(doc.repo,"v1","book.pdf"),
            parseReleaseLink("https://raw.githubusercontent.com/owner/releases/download/v1/book.pdf",doc.copy(path="README.md")))
        assertEquals(ReleaseLink(doc.repo,"v1","book.pdf"),
            parseReleaseLink("https://raw.githubusercontent.com/releases/download/v1/book.pdf",doc.copy(path="README.md")))
        assertEquals(ReleaseLink(RepoId("other","books"),"v1","book.pdf"),
            parseReleaseLink("/other/books/releases/download/v1/book.pdf",doc))
    }
    @Test fun rejectsUnsafeHostsCredentialsPortsAndAmbiguousPaths() {
        for(url in listOf(
            "http://github.com/owner/repo/releases/download/v1/a.pdf",
            "https://github.com.evil.test/owner/repo/releases/download/v1/a.pdf",
            "https://user@github.com/owner/repo/releases/download/v1/a.pdf",
            "https://github.com:444/owner/repo/releases/download/v1/a.pdf",
            "//evil.test/releases/download/v1/a.pdf",
            "https://github.com/owner/repo/releases/download/v1/a%2Fb.pdf",
            "https://github.com/owner/repo/releases/download/v1/a.pdf/extra",
            "releases/download//book.pdf","releases/download/v1/%00.pdf"
        ))assertNull(url,parseReleaseLink(url,doc))
    }
    @Test fun releaseBookmarksHaveAnIdentityDistinctFromGitFilesAndReconstructTheirSource() {
        val release=ReleaseLink(doc.repo,"v1","book.pdf")
        val target=release.target
        assertEquals("owner/repo:release:v1:book.pdf",target.key)
        assertNotEquals(DocumentTarget(doc.repo,"v1","book.pdf").key,target.key)
        assertEquals(release,releaseLink(target.repo,target.ref,target.path))
        assertNull(releaseLink(doc.repo,"main","book.pdf"))
    }
}
