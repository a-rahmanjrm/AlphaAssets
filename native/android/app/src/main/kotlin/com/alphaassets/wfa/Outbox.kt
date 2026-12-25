package com.alphaassets.wfa

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import com.alphaassets.core.Failure
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Files on their way to another app: a report, a list. Each lies in the phone's cache folder for half an hour, which is time enough for the other app to fetch it. */
class Outbox(private val context: Context, private val scope: CoroutineScope) {
    private val folder = File(context.cacheDir, "shared")

    /** Writes the file, and says where the app that the person picks can read it. */
    suspend fun put(name: String, bytes: ByteArray): Uri = withContext(Dispatchers.IO) {
        try {
            val file = File(File(folder, "${System.currentTimeMillis()}").apply { mkdirs() }, name).apply { writeBytes(bytes) }
            tidy()
            FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        } catch (_: IOException) { throw Failure.NoRoom() }
    }

    /** What has been here for half an hour goes, the rest when its time has come, and everything [at once][all] when the person signs out. */
    fun tidy(all: Boolean = false) {
        val now = System.currentTimeMillis()
        val (over, rest) = folder.listFiles().orEmpty().partition { all || now - (it.name.toLongOrNull() ?: 0) !in 0 until KEEP }
        over.forEach { it.deleteRecursively() }
        if (rest.isNotEmpty()) scope.launch(Dispatchers.IO) { delay(KEEP); tidy() }
    }

    private companion object { const val KEEP = 30 * 60_000L }
}

val Context.outbox: Outbox get() = (applicationContext as WalletApp).outbox

/** The phone asks which app gets it. That app may open this one file, and nothing else. */
fun Context.share(file: Uri, kind: String) = startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType(kind).putExtra(Intent.EXTRA_STREAM, file).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).apply { clipData = ClipData.newRawUri("", file) }, null))

/** The same for a few words, such as a link. */
fun Context.sendText(text: String) = startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null))
