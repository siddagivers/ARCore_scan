package io.arcorescan

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.util.UUID

/** Grants read access only to individual ZIPs and verified APKs staged by this app. */
class OutgoingFiles : ContentProvider() {
    companion object {
        fun create(ctx: Context, name: String): File {
            val root = File(ctx.cacheDir,"outgoing")
            root.listFiles()?.filter { it.lastModified() < System.currentTimeMillis()-7L*86400000 }
                ?.forEach { it.deleteRecursively() }
            val dir = File(root,UUID.randomUUID().toString())
            check(dir.mkdirs()) { "Cannot stage file" }
            require(File(name).name == name)
            return File(dir,name)
        }
        fun uri(ctx: Context,file: File): Uri = Uri.Builder().scheme("content")
            .authority(ctx.packageName+".outgoing").appendPath(file.parentFile!!.name).appendPath(file.name).build()
    }
    private fun file(uri: Uri): File {
        val parts = uri.pathSegments
        require(parts.size==2 && UUID.fromString(parts[0]).toString()==parts[0])
        val dir=File(requireNotNull(context).cacheDir,"outgoing/"+parts[0]).canonicalFile
        val file=File(dir,parts[1]).canonicalFile
        require(file.parentFile==dir && file.isFile && file.extension in setOf("zip","apk"))
        return file
    }
    override fun onCreate() = true
    override fun getType(uri: Uri) = if (file(uri).extension=="apk") "application/vnd.android.package-archive" else "application/zip"
    override fun openFile(uri: Uri,mode: String): ParcelFileDescriptor {
        require(mode=="r"); return ParcelFileDescriptor.open(file(uri),ParcelFileDescriptor.MODE_READ_ONLY)
    }
    override fun query(uri: Uri,projection: Array<out String>?,selection: String?,args: Array<out String>?,order: String?): MatrixCursor {
        val f=file(uri); val cols=projection ?: arrayOf(OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE)
        return MatrixCursor(cols).apply { addRow(cols.map { when(it) {
            OpenableColumns.DISPLAY_NAME -> f.name; OpenableColumns.SIZE -> f.length(); else -> null
        } }) }
    }
    override fun insert(uri: Uri,values: ContentValues?): Uri? = throw UnsupportedOperationException()
    override fun update(uri: Uri,values: ContentValues?,where: String?,args: Array<out String>?) = throw UnsupportedOperationException()
    override fun delete(uri: Uri,where: String?,args: Array<out String>?) = throw UnsupportedOperationException()
}
