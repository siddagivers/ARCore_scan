package io.arcorescan

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.widget.EditText
import java.io.File
import java.io.FileNotFoundException

internal class ScanExport(private val activity: Activity, private val status: (String) -> Unit) {
    private val prefs = activity.getSharedPreferences("export", Activity.MODE_PRIVATE)
    private val resolver get() = activity.contentResolver
    private val scans get() = File(activity.getExternalFilesDir(null), "scans")
    private val tree get() = prefs.getString("tree", null)?.let(Uri::parse)
    val folderLabel get() = tree?.let { DocumentsContract.getTreeDocumentId(it) }
    val receipt get() = prefs.getString("receipt", null)
    @Volatile var busy = false
        private set
    private var selected: File? = null

    fun saveState(state: Bundle) = state.putString("selectedScan", selected?.name)
    fun restore(state: Bundle?) {
        selected = state?.getString("selectedScan")?.let { File(scans, it) }?.takeIf { it.isDirectory }
    }

    fun setDestination(choice: Destination) {
        when (choice) {
            Destination.ASK -> remember(null)
            Destination.KEEP -> Unit
            Destination.CHOOSE -> activity.startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION), FOLDER)
        }
    }
    private fun remember(uri: Uri?) {
        val old = tree
        prefs.edit().putString("tree", uri?.toString()).apply()
        if (old != null && old != uri) {
            try { resolver.releasePersistableUriPermission(old, GRANTS) } catch (_: SecurityException) { }
        }
    }
    fun selectScan(share: Boolean = false) {
        val directories = scans.listFiles()?.filter { it.isDirectory && File(it, "metadata.json").isFile }
            ?.sortedByDescending { it.lastModified() }.orEmpty()
        if (directories.isEmpty()) { status("No scans stored"); return }
        AlertDialog.Builder(activity).setTitle(if (share) "Send stored scan" else "Export stored scan").setItems(directories.map { it.name }.toTypedArray()) { _, i ->
            val directory = directories[i]
            if (share) { shareScan(directory); return@setItems }
            val folder = tree
            if (folder == null) pickFile(directory) else askName(directory, folder)
        }.show()
    }
    private fun shareScan(directory: File) {
        if (busy) return
        busy=true
        status("Preparing ${directory.name}.zip for sharing…")
        Thread({
            try {
                val file=OutgoingFiles.create(activity,directory.name+".zip")
                try {
                    val sent=ScanArchive.write(directory,file.outputStream())
                    require(ScanArchive.fingerprint(file.inputStream())==sent) { "ZIP verification failed" }
                    prefs.edit().putString("receipt","Verified ${file.name}\n${sent.description()}").apply()
                } catch(e: Exception) { file.delete(); throw e }
                activity.runOnUiThread {
                    if (!activity.isDestroyed) try {
                        val uri=OutgoingFiles.uri(activity,file)
                        val intent=Intent(Intent.ACTION_SEND).setType("application/zip")
                            .putExtra(Intent.EXTRA_STREAM,uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            .apply { clipData=android.content.ClipData.newRawUri(file.name,uri) }
                        activity.startActivity(Intent.createChooser(intent,"Send scan to…"))
                        status("Verified ${file.name} · choose a receiving app")
                    } catch(e: Exception) { status("Cannot open Share menu: ${e.message}") }
                }
            } catch(e: Exception) { status("Could not share scan: ${e.message}") }
            finally { busy=false }
        },"share-scan").start()
    }
    private fun pickFile(directory: File) {
        selected = directory
        activity.startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/zip"
            putExtra(Intent.EXTRA_TITLE, directory.name + ".zip")
            addFlags(GRANTS)
        }, DOCUMENT)
    }
    private fun askName(directory: File, folder: Uri) {
        val field = EditText(activity).apply { setSingleLine(); setText(activity.getString(R.string.zip_filename, directory.name)) }
        val dialog = AlertDialog.Builder(activity).setTitle("Export ZIP to $folderLabel").setView(field)
            .setPositiveButton("Export", null).setNegativeButton("Cancel", null)
            .setNeutralButton("Save elsewhere") { _, _ -> pickFile(directory) }.create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val filename = try { ScanNames.zip(field.text.toString().trim()) }
                    catch (_: IllegalArgumentException) { field.error = "Enter a valid filename"; return@setOnClickListener }
                dialog.dismiss()
                export(directory, filename) {
                    val parent = DocumentsContract.buildDocumentUriUsingTree(folder, DocumentsContract.getTreeDocumentId(folder))
                    DocumentsContract.createDocument(resolver, parent, "application/zip", filename)
                        ?: error("Cannot create ZIP in the selected folder. Use Save elsewhere.")
                }
            }
        }
        dialog.show()
    }

    fun result(request: Int, result: Int, data: Intent?) {
        val uri = data?.data
        when (request) {
            FOLDER -> if (result == Activity.RESULT_OK && uri != null) {
                try {
                    val flags = data.flags and GRANTS
                    require(flags == GRANTS) { "Folder must allow reading and writing" }
                    resolver.takePersistableUriPermission(uri, GRANTS)
                    remember(uri)
                    status("Default ZIP folder: $folderLabel")
                } catch (e: Exception) { status("Could not save folder: ${e.message}") }
            }
            DOCUMENT -> {
                val directory = selected
                selected = null
                if (result == Activity.RESULT_OK && uri != null && directory != null)
                    export(directory, directory.name + ".zip") { uri }
            }
        }
    }

    private fun export(directory: File, suggestedName: String, destination: () -> Uri) {
        if (busy) return
        busy = true
        // If Android stops the process, the last attempt remains explicitly unverified.
        prefs.edit().putString("receipt", "Export started for ${directory.name}. Verification pending.").apply()
        Thread({
            var name = suggestedName
            var expected: Fingerprint? = null
            val message = try {
                status("Writing ZIP… Keep the app open and wait for Verified before copying.")
                val uri = destination()
                name = try {
                    resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                        if (it.moveToFirst()) it.getString(0) else null
                    } ?: suggestedName
                } catch (_: Exception) { suggestedName }
                val output = try { resolver.openOutputStream(uri, "wt") }
                    catch (_: FileNotFoundException) { resolver.openOutputStream(uri, "w") }
                var lastUpdate = 0L
                fun update(line: String) {
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastUpdate > 500) { status(line); lastUpdate = now }
                }
                val sent = ScanArchive.write(directory, requireNotNull(output) { "Destination cannot be opened" }) {
                    update("Writing $name · $it files")
                }
                expected = sent
                prefs.edit().putString("receipt", "Written, verification pending: $name\n${sent.description()}").apply()
                status("Verifying $name…")
                val read = ScanArchive.fingerprint(requireNotNull(resolver.openInputStream(uri)) { "Destination cannot be read back" }) {
                    update("Verifying $name · $it of ${sent.bytes} bytes")
                }
                if (read == sent) "Verified $name\n${sent.description()}"
                else "Incomplete or changed ZIP: $name. Re-export from the stored scan.\nExpected ${sent.description()}\nRead back ${read.description()}"
            } catch (e: Exception) {
                if (expected == null) "Export failed: $name · ${e.message}. Re-export from the stored scan."
                else "Written, verification unavailable: $name · ${e.message}\nExpected ${expected.description()}"
            }
            prefs.edit().putString("receipt", message).apply()
            busy = false
            status(message)
        }, "zip-export").start()
    }

    companion object {
        private const val DOCUMENT = 2
        private const val FOLDER = 3
        private const val GRANTS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    }
}
