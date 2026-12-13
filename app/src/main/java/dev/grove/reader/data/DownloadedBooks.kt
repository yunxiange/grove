package dev.grove.reader.data

import dev.grove.reader.domain.*
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

internal fun fileHash(value:String)=MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString(""){"%02x".format(it)}
internal val PreviewKind.downloadedBook get()=this==PreviewKind.EPUB||this==PreviewKind.PDF||this==PreviewKind.MOBI

/** Reject links in every path component, including a replaced account directory. */
@android.annotation.SuppressLint("SdCardPath") // Known OS aliases only; storage roots come from Context.
internal fun privatePath(file:File):Boolean {
    var path:java.nio.file.Path?=file.toPath().toAbsolutePath().normalize()
    // OS-owned aliases are outside the application tree (macOS JVM tests and
    // Android's primary user). Every link inside app data is still rejected.
    val aliases=mapOf("/var" to "/private/var","/tmp" to "/private/tmp","/data/data" to "/data/user/0","/data/user/0" to "/data/data")
    while(path!=null){
        if(Files.isSymbolicLink(path)) {
            val trusted=aliases[path.toString()]?:return false
            if(path.parent.resolve(Files.readSymbolicLink(path)).normalize().toString()!=trusted)return false
        }
        path=path.parent
    }
    return true
}

data class DownloadedBook(val repo:RepoId,val ref:String,val path:String,val displayName:String,val kind:PreviewKind,
    val mimeType:String,val size:Long,val revision:String,val downloadedAt:Long,val lastOpenedAt:Long,val localPath:String,
    val progress:Float=0f) {
    val key get()="${repo.fullName}:$ref:$path"
    fun document()=Document(repo,ref,path,"",Attachment(kind,mimeType,localPath))
}
data class StorageUsage(val bytes:Long=0,val count:Int=0)
data class CacheUsage(val books:StorageUsage=StorageUsage(),val unfinished:StorageUsage=StorageUsage(),val temporary:StorageUsage=StorageUsage())

/** Tiny per-account index. Only committed, bounded, valid sidecars are listed. */
class DownloadedBooks(private val filesDir:File,private val account:()->String) {
    companion object { private val lock=Any() }
    private fun folder()=File(filesDir,"books/${fileHash(account())}")
    fun target(repo:RepoId,ref:String,path:String,revision:String):File {
        val dir=folder();check(privatePath(dir)){"书籍目录不可用。"};check(dir.mkdirs()||dir.isDirectory)
        return File(dir,fileHash("${repo.fullName}:$ref:$path:$revision")).also{check(privatePath(it))}
    }
    private fun json(book:DownloadedBook)=JSONObject().put("repo",book.repo.fullName).put("ref",book.ref).put("path",book.path)
        .put("displayName",book.displayName).put("kind",book.kind.name).put("mimeType",book.mimeType).put("size",book.size)
        .put("revision",book.revision).put("downloadedAt",book.downloadedAt).put("lastOpenedAt",book.lastOpenedAt)
    private fun write(book:DownloadedBook) {
        val meta=File(book.localPath+".meta.json");val tmp=File(meta.path+".tmp")
        check(privatePath(meta)&&privatePath(tmp))
        try {
            tmp.outputStream().use{it.write(json(book).toString().toByteArray());it.fd.sync()}
            Files.move(tmp.toPath(),meta.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
        }finally{Files.deleteIfExists(tmp.toPath())}
    }
    fun list():List<DownloadedBook> = synchronized(lock) {
        val dir=folder()
        if(!privatePath(dir)||!dir.isDirectory)return@synchronized emptyList()
        dir.listFiles().orEmpty().mapNotNull{meta->runCatching {
            if(!meta.name.matches(Regex("[0-9a-f]{64}\\.meta\\.json"))||!privatePath(meta)||meta.length()>16384)return@runCatching null
            val data=JSONObject(meta.readText());val repo=RepoId.parse(data.getString("repo"))?:return@runCatching null
            val ref=data.getString("ref");val path=data.getString("path");val revision=data.getString("revision")
            val name=fileHash("${repo.fullName}:$ref:$path:$revision")
            if(meta.name!="$name.meta.json")return@runCatching null
            val file=File(dir,name);val kind=PreviewKind.valueOf(data.getString("kind"));val size=data.getLong("size")
            if(!kind.downloadedBook||!privatePath(file)||!Files.isRegularFile(file.toPath(),NOFOLLOW_LINKS)||size<=0||file.length()!=size)return@runCatching null
            DownloadedBook(repo,ref,path,data.getString("displayName"),kind,data.getString("mimeType"),size,revision,
                data.getLong("downloadedAt"),data.getLong("lastOpenedAt"),file.absolutePath)
        }.getOrNull()}
    }
    fun find(repo:RepoId,ref:String,path:String)=list().filter{it.repo==repo&&it.ref==ref&&it.path==path}.maxByOrNull{it.downloadedAt}
    fun index(file:File,repo:RepoId,ref:String,path:String,kind:PreviewKind,mime:String,revision:String,titleHint:String?=null,
        valid:()->Unit={}):DownloadedBook = synchronized(lock) {
        valid();check(file==target(repo,ref,path,revision)&&file.isFile&&privatePath(file))
        val previous=list().firstOrNull{it.localPath==file.absolutePath};val now=System.currentTimeMillis()
        val book=DownloadedBook(repo,ref,path,previous?.displayName?:BookTitles.read(file,kind,titleHint,path),kind,mime,file.length(),revision,
            previous?.downloadedAt?:now,now,file.absolutePath)
        valid();write(book);book
    }
    fun commit(source:File,repo:RepoId,ref:String,path:String,kind:PreviewKind,mime:String,revision:String,titleHint:String?,valid:()->Unit):DownloadedBook = synchronized(lock) {
        valid();check(privatePath(source))
        val file=target(repo,ref,path,revision)
        Files.move(source.toPath(),file.toPath(),StandardCopyOption.REPLACE_EXISTING)
        try{index(file,repo,ref,path,kind,mime,revision,titleHint,valid)}catch(e:Exception){Files.deleteIfExists(file.toPath());throw e}
    }
    fun open(book:DownloadedBook):Document? = synchronized(lock) {
        val current=list().firstOrNull{it.localPath==book.localPath&&it.key==book.key}?:return@synchronized null
        write(current.copy(lastOpenedAt=System.currentTimeMillis()));current.document()
    }
    fun delete(book:DownloadedBook) = synchronized(lock) {
        val current=list().firstOrNull{it.localPath==book.localPath&&it.key==book.key}?:return@synchronized
        Files.deleteIfExists(File(current.localPath).toPath());Files.deleteIfExists(File(current.localPath+".meta.json").toPath())
    }
    fun clear() = synchronized(lock) {
        val dir=folder()
        if(privatePath(dir)){ContentCache(dir).clear();Files.deleteIfExists(dir.toPath())}
    }
}

internal object BookTitles {
    private fun clean(value:String?):String?=value?.replace(Regex("\\s+")," ")?.trim()?.take(240)?.takeIf{
        it.isNotBlank()&&!Regex("unknown|untitled|undefined|null|none|no title|电子书|未知(?:内容|标题)?|未命名|无标题",RegexOption.IGNORE_CASE).matches(it)
    }
    fun read(file:File,kind:PreviewKind,hint:String?,path:String):String {
        val embedded=runCatching{when(kind){PreviewKind.EPUB->EpubArchive.title(file);PreviewKind.MOBI->mobi(file);else->null}}.getOrNull()
        return clean(embedded)?:clean(hint)?:path.substringAfterLast('/').substringBeforeLast('.')
            .replace(Regex("--[0-9a-fA-F]{8,}$"),"").replace(Regex("[_-]+")," ").trim().ifBlank{path.substringAfterLast('/')}
    }
    /** Read only the first PDB record (at most 2 MB), never the book's text. */
    private fun mobi(file:File):String?=RandomAccessFile(file,"r").use{input->
        if(input.length()<86)return null
        val pdb=ByteArray(32);input.readFully(pdb)
        input.seek(76);val count=input.readUnsignedShort();if(count<1)return null
        val start=input.readInt().toLong() and 0xffffffffL
        val end=if(count>1){input.seek(86);input.readInt().toLong() and 0xffffffffL}else input.length()
        if(start<78L+count*8||end<=start||end>input.length())return null
        input.seek(start);val data=ByteArray(minOf(end-start,2_000_000).toInt());input.readFully(data)
        val b=java.nio.ByteBuffer.wrap(data)
        if(data.size<132||String(data,16,4,Charsets.US_ASCII)!="MOBI")return clean(String(pdb,Charsets.UTF_8).substringBefore('\u0000'))
        fun uint(at:Int)=b.getInt(at).toLong() and 0xffffffffL
        val charset=if(uint(28)==65001L)Charsets.UTF_8 else charset("windows-1252")
        val exth=16L+uint(20)
        if(exth>=132&&exth+12<=data.size&&String(data,exth.toInt(),4,Charsets.US_ASCII)=="EXTH") {
            val limit=exth+uint(exth.toInt()+4);val records=uint(exth.toInt()+8);var pos=exth+12
            if(limit<=data.size&&records<=4096)repeat(records.toInt()) {
                if(pos+8>limit)return@repeat
                val type=uint(pos.toInt());val size=uint(pos.toInt()+4)
                if(size<8||pos+size>limit)return@repeat
                if(type==503L)clean(String(data,pos.toInt()+8,(size-8).toInt(),charset))?.let{return it}
                pos+=size
            }
        }
        val titleAt=uint(84);val length=uint(88)
        if(length in 1..16384&&titleAt+length<=data.size)clean(String(data,titleAt.toInt(),length.toInt(),charset))
        else clean(String(pdb,Charsets.UTF_8).substringBefore('\u0000'))
    }
}
