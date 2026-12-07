package com.callator.ui.components

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.callator.ui.screens.extractInitials
import com.callator.ui.screens.oneUiAvatarColor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private object ContactPhotoCache {
    private val cache = object : LruCache<String, ImageBitmap>(96) {}

    fun get(uri: String, maxDimPx: Int): ImageBitmap? = cache.get("$uri|$maxDimPx")

    fun put(uri: String, maxDimPx: Int, bitmap: ImageBitmap) {
        cache.put("$uri|$maxDimPx", bitmap)
    }

    fun decodeFromUri(context: Context, uriString: String, maxDimPx: Int): ImageBitmap? {
        return runCatching {
            val uri = Uri.parse(uriString)
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, bounds)
            }
            var sampleSize = 1
            val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
            if (maxDim > maxDimPx && maxDimPx > 0) {
                while (maxDim / (sampleSize * 2) >= maxDimPx) {
                    sampleSize *= 2
                }
            }
            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, decodeOpts)?.asImageBitmap()
            }
        }.getOrNull()
    }
}

@Composable
fun rememberContactPhotoBitmap(
    photoUri: String?,
    maxDimPx: Int = 256
): ImageBitmap? {
    val context = LocalContext.current
    var bitmap by remember(photoUri, maxDimPx) {
        mutableStateOf(
            if (!photoUri.isNullOrBlank()) ContactPhotoCache.get(photoUri, maxDimPx) else null
        )
    }

    LaunchedEffect(photoUri, maxDimPx) {
        if (photoUri.isNullOrBlank()) {
            bitmap = null
            return@LaunchedEffect
        }
        val cached = ContactPhotoCache.get(photoUri, maxDimPx)
        if (cached != null) {
            bitmap = cached
            return@LaunchedEffect
        }
        val decoded = withContext(Dispatchers.IO) {
            ContactPhotoCache.decodeFromUri(context, photoUri, maxDimPx)
        }
        if (decoded != null) {
            ContactPhotoCache.put(photoUri, maxDimPx, decoded)
        }
        bitmap = decoded
    }

    return bitmap
}

@Composable
fun ContactPhotoAvatar(
    name: String,
    photoUri: String?,
    size: Dp = 38.dp,
    fontSize: TextUnit? = null,
    modifier: Modifier = Modifier
) {
    val maxDimPx = remember(size) { (size.value * 3).toInt().coerceIn(96, 512) }
    val bitmap = rememberContactPhotoBitmap(photoUri = photoUri, maxDimPx = maxDimPx)
    val initials = remember(name) { extractInitials(name) }
    val avatarColor = remember(name) { oneUiAvatarColor(name) }
    val resolvedFontSize = fontSize ?: if (initials.length > 1) 14.sp else 16.sp

    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(avatarColor),
        contentAlignment = Alignment.Center
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap,
                contentDescription = name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Text(
                text = initials,
                fontSize = resolvedFontSize,
                fontWeight = FontWeight.Medium,
                color = Color.White
            )
        }
    }
}
