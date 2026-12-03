package com.mok.buylist.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mok.buylist.R
import com.mok.buylist.ui.theme.LocalPalette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.ByteArrayOutputStream
import java.io.File

/** Local files are independent from purchases; API errors never prevent adding a product. */
internal object CustomProductPreviews {
    private val revisions = mutableStateMapOf<String, Int>()
    private val previewLoads = Semaphore(2)
    private val previewAttempts = LinkedHashMap<String, Long>()
    fun version(id: String): Int = revisions[id] ?: 0
    private fun file(context: Context, id: String,
        namespace: String = (context.applicationContext as com.mok.buylist.ShoppingApp).workspaceNamespace): File {
        require(id.matches(Regex("[0-9a-fA-F-]{36}")))
        return File(File(context.filesDir, "custom_previews" + namespace).apply { mkdirs() }, id + ".jpg")
    }
    fun image(context: Context, id: String): Bitmap? =
        runCatching { BitmapFactory.decodeFile(file(context, id).path) }.getOrNull()
    private fun save(context: Context, id: String, bytes: ByteArray,
        namespace: String = (context.applicationContext as com.mok.buylist.ShoppingApp).workspaceNamespace,
        onlyIfMissing: Boolean = false): Boolean {
        if (bytes.size > 4_000_000) return false
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth !in 1..10000 || bounds.outHeight !in 1..10000) return false
        var sample = 1
        while (bounds.outWidth / sample > 1024 || bounds.outHeight / sample > 1024) sample *= 2
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size,
            BitmapFactory.Options().apply { inSampleSize = sample }) ?: return false
        val destination = file(context, id, namespace)
        if (onlyIfMissing && destination.exists()) { bitmap.recycle(); return false }
        val tmp = File.createTempFile(id, ".tmp", destination.parentFile)
        val success = runCatching {
            tmp.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it) }
            if (!tmp.renameTo(destination)) { tmp.copyTo(destination, overwrite = true); tmp.delete() }
        }.isSuccess
        bitmap.recycle()
        if (!success) tmp.delete()
        return success
    }
    /** A local preview is optional and must not overwrite a user-selected image. */
    suspend fun setFromMagnit(context: Context, id: String, url: String, namespace: String) {
        val app = context.applicationContext as com.mok.buylist.ShoppingApp
        if (!com.mok.buylist.data.isMagnitImage(url) || app.workspaceNamespace != namespace) return
        val saved = withContext(Dispatchers.IO) {
            try {
                if (file(context, id, namespace).exists()) return@withContext false
                val c = java.net.URL(url).openConnection() as java.net.HttpURLConnection
                try {
                    c.connectTimeout = 8_000
                    c.readTimeout = 8_000
                    c.instanceFollowRedirects = false
                    if (c.responseCode != 200 || c.contentLength > 4_000_000) return@withContext false
                    val output = ByteArrayOutputStream()
                    c.inputStream.use { input ->
                        val buffer = ByteArray(8192)
                        while (true) {
                            kotlinx.coroutines.currentCoroutineContext().ensureActive()
                            val n = input.read(buffer)
                            if (n < 0) break
                            if (output.size() + n > 4_000_000) return@withContext false
                            output.write(buffer, 0, n)
                        }
                    }
                    if (app.workspaceNamespace != namespace) return@withContext false
                    save(context, id, output.toByteArray(), namespace, onlyIfMissing = true)
                } finally { c.disconnect() }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { false }
        }
        if (saved && app.workspaceNamespace == namespace) withContext(Dispatchers.Main) {
            revisions[id] = version(id) + 1
        }
    }

    /** Fetch a missing catalogue image only for a verified provider article.
     * User-selected photos are never replaced. Requests are bounded and
     * independent from prices, and a failed lookup is throttled. */
    suspend fun ensureMagnitPreview(context: Context, id: String, article: String, name: String, namespace: String) {
        val app = context.applicationContext as com.mok.buylist.ShoppingApp
        val attempt = "$namespace:$id:$article"
        previewLoads.withPermit {
            if (app.workspaceNamespace != namespace || withContext(Dispatchers.IO) { file(context, id, namespace).exists() })
                return@withPermit
            val now = android.os.SystemClock.elapsedRealtime()
            synchronized(previewAttempts) {
                val last = previewAttempts[attempt]
                if (last != null && now - last < 300_000L) return@withPermit
                previewAttempts[attempt] = now
                while (previewAttempts.size > 512) previewAttempts.remove(previewAttempts.keys.first())
            }
            try {
                withTimeoutOrNull(30_000L) {
                    val remote = app.magnitCatalog.preview(article, name)
                    if (remote != null && remote.externalId == article)
                        setFromMagnit(context, id, remote.image, namespace)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                synchronized(previewAttempts) { previewAttempts.remove(attempt) }
                throw e
            } catch (_: Exception) { /* Keep the placeholder; image failure must not block the card. */ }
        }
    }

    suspend fun setFromUri(context: Context, id: String, uri: Uri): Boolean = withContext(Dispatchers.IO) {
        val bytes = runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    if (output.size() + n > 4_000_000) return@use null
                    output.write(buffer, 0, n)
                }
                output.toByteArray()
            }
        }.getOrNull() ?: return@withContext false
        val saved = save(context, id, bytes)
        if (saved) withContext(Dispatchers.Main) { revisions[id] = version(id) + 1 }
        saved
    }
}

@Composable
internal fun CustomProductImage(productId: String, modifier: Modifier = Modifier,
    magnitArticle: String? = null, productName: String = "") {
    val context = LocalContext.current
    val p = LocalPalette.current
    val namespace = (context.applicationContext as com.mok.buylist.ShoppingApp).workspaceNamespace
    val version = CustomProductPreviews.version(productId)
    val bitmap = remember(productId, version, namespace) { CustomProductPreviews.image(context, productId) }
    LaunchedEffect(productId, namespace, magnitArticle, bitmap == null) {
        if (bitmap == null && magnitArticle != null &&
            productId.matches(Regex("[0-9a-fA-F-]{36}"))) {
            CustomProductPreviews.ensureMagnitPreview(context, productId, magnitArticle, productName, namespace)
        }
    }
    Box(modifier.clip(RoundedCornerShape(14.dp)).background(p.field), contentAlignment = Alignment.Center) {
        if (bitmap != null) Image(bitmap.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
        else Icon(painterResource(R.drawable.ic_product_placeholder), null, tint = p.iconMuted,
            modifier = Modifier.fillMaxSize(0.5f))
    }
}

/** Shared identity artwork for catalogue cards, administration and family selection. */
@Composable
internal fun CatalogIdentityArtwork(key: String, name: String, imageUrl: String, magnitArticle: String?,
    modifier: Modifier = Modifier) {
    if (key.startsWith("custom:")) {
        val id = key.removePrefix("custom:")
        CustomProductImage(id, modifier, magnitArticle ?: com.mok.buylist.data.magnitExternalId(id), name)
    } else LentaImage(imageUrl, modifier)
}

@Composable
internal fun CustomProductImageActions(productId: String) {
    val context = LocalContext.current
    val p = LocalPalette.current
    val scope = rememberCoroutineScope()
    var loading by remember(productId) { mutableStateOf(false) }
    var message by remember(productId) { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) scope.launch {
            loading = true
            val ok = CustomProductPreviews.setFromUri(context, productId, uri)
            loading = false
            message = if (ok) null else "Не удалось открыть фото"
        }
    }
    Column {
        Column(horizontalAlignment = Alignment.Start) {
            TextButton(onClick = { picker.launch("image/*") }, enabled = !loading) {
                Text("Выбрать фото", color = p.accent)
            }
        }
        message?.let { Text(it, color = p.textSecondary, fontSize = 12.sp) }
    }
}
