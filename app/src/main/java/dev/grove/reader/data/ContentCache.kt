package dev.grove.reader.data

import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.FileVisitResult
import java.nio.file.attribute.BasicFileAttributes

/** Operates only inside Android's temporary cache directory, without following links. */
class ContentCache(private val root:File) {
    private fun partial(file:Path)=file.fileName.toString().endsWith(".part")&&root.toPath().relativize(file).any{it.toString()=="attachments"}
    fun usage():Pair<StorageUsage,StorageUsage> {
        var unfinished=StorageUsage();var temporary=StorageUsage()
        if(!privatePath(root)||!root.exists())return unfinished to temporary
        Files.walkFileTree(root.toPath(),object:SimpleFileVisitor<Path>() {
            override fun visitFile(file:Path,attrs:BasicFileAttributes):FileVisitResult {
                if(attrs.isRegularFile) {
                    if(partial(file))unfinished=StorageUsage(unfinished.bytes+attrs.size(),unfinished.count+1)
                    else temporary=StorageUsage(temporary.bytes+attrs.size(),temporary.count+1)
                };return FileVisitResult.CONTINUE
            }
        });return unfinished to temporary
    }
    fun clearUnfinished()=clearCategory(true)
    fun clearTemporary()=clearCategory(false)
    private fun clearCategory(unfinished:Boolean) {
        if(!privatePath(root)||!root.exists())return
        Files.walkFileTree(root.toPath(),object:SimpleFileVisitor<Path>() {
            override fun visitFile(file:Path,attrs:BasicFileAttributes):FileVisitResult {
                if(partial(file)==unfinished)Files.deleteIfExists(file)
                return FileVisitResult.CONTINUE
            }
        })
    }
    fun size():Long {
        if(!privatePath(root)||!root.exists())return 0
        var bytes=0L
        Files.walkFileTree(root.toPath(),object:SimpleFileVisitor<Path>() {
            override fun visitFile(file:Path,attrs:BasicFileAttributes):FileVisitResult {
                if(attrs.isRegularFile)bytes+=attrs.size()
                return FileVisitResult.CONTINUE
            }
        })
        return bytes
    }
    fun clear() {
        if(!privatePath(root)||!root.exists())return
        val base=root.toPath()
        Files.walkFileTree(base,object:SimpleFileVisitor<Path>() {
            override fun visitFile(file:Path,attrs:BasicFileAttributes):FileVisitResult {Files.deleteIfExists(file);return FileVisitResult.CONTINUE}
            override fun postVisitDirectory(dir:Path,error:java.io.IOException?):FileVisitResult {
                if(error!=null)throw error
                if(dir!=base)Files.deleteIfExists(dir)
                return FileVisitResult.CONTINUE
            }
        })
    }
}
