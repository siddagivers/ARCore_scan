package io.arcorescan

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.text.InputType
import android.widget.EditText
import org.json.JSONArray
import java.io.File
import java.net.URL
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection

internal data class UpdateAsset(val version: List<Int>, val id: Long, val name: String, val size: Long, val hash: String)
internal fun releaseVersion(name: String): List<Int>? =
    Regex("""ARCoreScan-(\d{1,6})\.(\d{1,6})\.(\d{1,6})-debug\.apk""").matchEntire(name)?.groupValues?.drop(1)?.map { it.toInt() }
internal fun newer(a: List<Int>, b: List<Int>): Boolean {
    for (i in 0..2) if (a[i]!=b[i]) return a[i]>b[i]
    return false
}

internal class ReleaseUpdate(private val activity: Activity, private val status: (String)->Unit) {
    private val api="https://api.github.com/repos/siddagivers/ARCore_scan/releases"
    private var running=false
    private var pending: File?=null
    fun saveState(state: android.os.Bundle) {
        pending?.let {
            state.putString("updateDir", it.parentFile?.name)
            state.putString("updateName", it.name)
        }
    }
    fun restore(state: android.os.Bundle?) {
        val dir = state?.getString("updateDir") ?: return
        val name = state.getString("updateName") ?: return
        if (runCatching { java.util.UUID.fromString(dir).toString() }.getOrNull() != dir || releaseVersion(name) == null) return
        pending = File(activity.cacheDir,"outgoing/$dir/$name").takeIf { it.isFile }
    }
    fun check() {
        if(running) return
        val input=EditText(activity).apply {
            inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            hint="GitHub contents-read token"; isSingleLine=true
            importantForAutofill=android.view.View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        }
        AlertDialog.Builder(activity).setTitle("Check GitHub for updates")
            .setMessage("For this private repository, enter a read-only token for ARCore_scan. It is used for this check and download only.")
            .setView(input).setNegativeButton("Cancel",null).setPositiveButton("Check") { _,_ ->
                val token=input.text.toString().trim(); input.text.clear()
                run("Checking GitHub releases…") {
                    val current=activity.packageManager.getPackageInfo(activity.packageName,0).versionName.orEmpty().split('.').map { it.toInt() }
                    var best: UpdateAsset?=null
                    var page=1
                    do {
                        val c=connection(URL("$api?per_page=100&page=$page"),token,"application/vnd.github+json")
                        val list=try { requireOk(c); JSONArray(c.inputStream.bufferedReader().use { it.readText() }) } finally { c.disconnect() }
                        for(i in 0 until list.length()) {
                            val release=list.getJSONObject(i)
                            if(release.optBoolean("draft")) continue
                            val assets=release.getJSONArray("assets")
                            for(j in 0 until assets.length()) {
                                val a=assets.getJSONObject(j); val name=a.getString("name")
                                val v=releaseVersion(name) ?: continue
                                if(a.optString("state")!="uploaded" || !newer(v,best?.version ?: current)) continue
                                val digest=a.optString("digest").removePrefix("sha256:")
                                require(digest.matches(Regex("[a-fA-F0-9]{64}"))) { "GitHub did not supply a valid SHA-256" }
                                best=UpdateAsset(v,a.getLong("id"),name,a.getLong("size"),digest)
                            }
                        }
                        page++
                    } while(list.length()==100)
                    val asset=best
                    activity.runOnUiThread {
                        if(activity.isDestroyed) return@runOnUiThread
                        if(asset==null) status("Up to date · ${current.joinToString(".")}")
                        else AlertDialog.Builder(activity).setTitle("Update to ${asset.version.joinToString(".")}?")
                            .setMessage("Download the signed APK and open the Android installer.")
                            .setNegativeButton("Later",null).setPositiveButton("Download") { _,_ ->
                                run("Downloading ${asset.name}…") { download(asset,token) }
                            }.show()
                    }
                }
            }.show()
    }
    private fun run(message: String, work: ()->Unit) {
        if(running) return
        running=true; status(message)
        Thread({
            try { work() } catch(e: Exception) { status("Update check: ${e.message}") }
            finally { activity.runOnUiThread { running=false } }
        },"release-update").start()
    }
    private fun connection(url: URL,token: String,accept: String): HttpsURLConnection =
        (url.openConnection() as HttpsURLConnection).apply {
            connectTimeout=15000; readTimeout=30000; instanceFollowRedirects=false
            setRequestProperty("Accept",accept); setRequestProperty("User-Agent","ARCore-scan-Android")
            if(url.host=="api.github.com" && token.isNotEmpty()) setRequestProperty("Authorization","Bearer $token")
        }
    private fun requireOk(c: HttpsURLConnection) {
        val code=c.responseCode
        require(code==200) { if(code in listOf(401,403,404)) "GitHub access denied ($code). Check the token's repository and Contents read permission." else "GitHub returned HTTP $code" }
    }
    @Suppress("DEPRECATION")
    private fun verifyPackage(f: File) {
        val pm=activity.packageManager
        val flags=if(Build.VERSION.SDK_INT>=28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val installed=pm.getPackageInfo(activity.packageName,flags)
        val candidate=requireNotNull(pm.getPackageArchiveInfo(f.path,flags)) { "Invalid APK" }
        require(candidate.packageName==activity.packageName && candidate.versionCode>installed.versionCode) { "Incorrect package or version" }
        fun signers(p: android.content.pm.PackageInfo) = (if(Build.VERSION.SDK_INT>=28) p.signingInfo?.apkContentsSigners else p.signatures)
            ?.map { it.toCharsString() }?.toSet().orEmpty()
        val trusted=signers(installed)
        require(trusted.isNotEmpty() && trusted==signers(candidate)) { "APK signing certificate differs from this installation" }
    }
    private fun download(a: UpdateAsset,token: String) {
        require(a.size in 1..100_000_000L)
        val f=OutgoingFiles.create(activity,a.name)
        try {
            var c=connection(URL("$api/assets/${a.id}"),token,"application/octet-stream")
            try {
                if(c.responseCode in listOf(301,302,303,307,308)) {
                    val target=URL(c.getHeaderField("Location"))
                    require(target.protocol=="https" && target.host.endsWith(".githubusercontent.com")) { "Unexpected download host" }
                    c.disconnect(); c=connection(target,"","application/octet-stream")
                }
                requireOk(c)
                val md=MessageDigest.getInstance("SHA-256"); var count=0L
                c.inputStream.use { input -> f.outputStream().use { out ->
                    val buf=ByteArray(65536)
                    while(true) { val n=input.read(buf); if(n<0) break
                        count+=n; require(count<=a.size); md.update(buf,0,n); out.write(buf,0,n) }
                } }
                require(count==a.size && md.digest().joinToString("") { "%02x".format(it) }.equals(a.hash,true)) { "APK verification failed" }
            } finally { c.disconnect() }
            verifyPackage(f)
            activity.runOnUiThread { if(!activity.isDestroyed) install(f) }
        } catch(e: Exception) { f.delete(); throw e }
    }
    private fun install(f: File) {
        try {
            if(!activity.packageManager.canRequestPackageInstalls()) {
                pending=f
                activity.startActivityForResult(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.parse("package:"+activity.packageName)),72)
            } else {
                val uri=OutgoingFiles.uri(activity,f)
                activity.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri,"application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).apply { clipData=ClipData.newRawUri("APK",uri) })
                status("Verified update opened in Android installer")
            }
        } catch(e: Exception) { status("Cannot open installer: ${e.message}") }
    }
    fun returned(request: Int) {
        if(request!=72) return
        val file=pending ?: return; pending=null
        if (activity.packageManager.canRequestPackageInstalls()) {
            run("Verifying downloaded update…") {
                verifyPackage(file)
                activity.runOnUiThread { if (!activity.isDestroyed) install(file) }
            }
        } else status("Install permission was not granted")
    }
}
