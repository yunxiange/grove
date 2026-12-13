package dev.grove.reader.domain

import java.net.URI
import java.net.URLDecoder

/** A colon cannot occur in a Git ref, so saved Release bookmarks cannot alias repository files. */
data class ReleaseLink(val repo:RepoId,val tag:String,val assetName:String) {
    val ref get()="release:$tag"
    val target get()=DocumentTarget(repo,ref,assetName)
    val url get()="https://github.com/${repo.fullName}/releases/download/${encode(tag)}/${encode(assetName)}"
}

fun releaseLink(repo:RepoId,ref:String,path:String):ReleaseLink? =
    if(ref.startsWith("release:")&&ref.length>8)ReleaseLink(repo,ref.removePrefix("release:"),path)else null

/** Also accepts raw URLs produced by the Markdown renderer when resolving relative hrefs. */
fun parseReleaseLink(link:String,document:Document):ReleaseLink? {
    val uri=runCatching{URI(link)}.getOrNull()?:return null
    fun decode(value:String)=URLDecoder.decode(value.replace("+","%2B"),"UTF-8")
    fun asset(repo:RepoId,parts:List<String>):ReleaseLink? {
        if(parts.size!=4||parts.take(2)!=listOf("releases","download"))return null
        val tag=runCatching{decode(parts[2])}.getOrNull()?.takeIf{it.isNotBlank()&&it!="."&&it!=".."}?:return null
        val name=runCatching{decode(parts[3])}.getOrNull()?.takeIf{it.isNotBlank()&&'/' !in it&&'\\' !in it}?:return null
        if((tag+name).any{it.isISOControl()})return null
        return ReleaseLink(repo,tag,name)
    }
    val parts=uri.rawPath.orEmpty().removePrefix("/").split('/')
    if(!uri.isAbsolute&&uri.rawAuthority==null) {
        if(uri.rawPath.startsWith("/")&&parts.size==6) {
            val repo=RepoId.parse(parts.take(2).joinToString("/"))?:return null
            return asset(repo,parts.drop(2))
        }
        val relative=parts.dropWhile{it=="."||it==".."}
        return asset(document.repo,relative)
    }
    if(uri.scheme!="https"||uri.userInfo!=null||uri.port !in listOf(-1,443))return null
    if(uri.host.equals("github.com",true)) {
        if(parts.size!=6)return null
        val repo=RepoId.parse(parts.take(2).joinToString("/"))?:return null
        return asset(repo,parts.drop(2))
    }
    if(uri.host.equals("raw.githubusercontent.com",true)&&document.originUrl==null&&document.markdown) {
        // The renderer normalizes ../../ against rawRoot/ref/document.path before calling us.
        // Only prefixes along that document's directory can be a resolved relative link.
        val prefix=parts.dropLast(4)
        val directory=URI(document.url).rawPath.removePrefix("/").split('/').dropLast(1)
        if(prefix==directory.take(prefix.size))return asset(document.repo,parts.takeLast(4))
    }
    return null
}
