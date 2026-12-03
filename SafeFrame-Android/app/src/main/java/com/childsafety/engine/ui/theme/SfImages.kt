package com.childsafety.engine.ui.theme

import android.content.Context
import android.graphics.BitmapFactory
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import com.childsafety.engine.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.lang.ref.SoftReference

/**
 * The website's own images (SafeFrame-Backend/web/static/img), decoded once per process off the
 * main thread and kept as soft references, so the system can take them back under memory
 * pressure. Each is decoded at a fixed sample size: the arch and the sand are soft photographs and
 * the branch shadow is drawn blurred and dark, so half resolution is invisible and costs a quarter
 * of the memory (arch 450×633, sand 650×308, branch 450×349, feed 450×251; ≈ 3.2 MB in all).
 */
object SfImages {
    enum class Img(val res: Int, val sample: Int) {
        ARCH(R.drawable.sf_arch, 2),
        SAND(R.drawable.sf_sand, 2),
        BRANCH(R.drawable.sf_branch, 2),
        GRAIN(R.drawable.sf_grain, 1),
        FEED(R.drawable.sf_feed, 2)
    }

    private val cache = HashMap<Img, SoftReference<ImageBitmap>>()

    fun cached(img: Img): ImageBitmap? = synchronized(cache) { cache[img]?.get() }

    fun load(context: Context, img: Img): ImageBitmap? {
        cached(img)?.let { return it }
        val options = BitmapFactory.Options().apply { inSampleSize = img.sample }
        val bitmap = runCatching { BitmapFactory.decodeResource(context.resources, img.res, options) }.getOrNull() ?: return null
        val image = bitmap.asImageBitmap()
        synchronized(cache) { cache[img] = SoftReference(image) }
        return image
    }
}

/** The image, or null while it is being decoded (callers fade it in as it arrives). */
@Composable
fun rememberSfImage(img: SfImages.Img): State<ImageBitmap?> {
    val context = LocalContext.current.applicationContext
    return produceState(SfImages.cached(img), img) {
        if (value == null) value = withContext(Dispatchers.IO) { SfImages.load(context, img) }
    }
}
