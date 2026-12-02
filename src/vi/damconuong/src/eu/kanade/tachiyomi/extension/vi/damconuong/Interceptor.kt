package eu.kanade.tachiyomi.extension.vi.damconuong

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import keiyoushi.lib.imagedecoder.ImageDecoder
import keiyoushi.utils.readIntBigEndian
import keiyoushi.utils.writeIntBigEndian
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.Buffer
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

// ================================= Scramble ================================

object Scramble {
    private const val PREFIX = "x1."
    private const val KEY_LENGTH = 46
    private const val SEED_LENGTH = 32

    fun shouldDescramble(urlFragment: String?): String? {
        if (urlFragment.isNullOrEmpty()) return null
        if (!urlFragment.startsWith(PREFIX) || urlFragment.length != KEY_LENGTH) return null
        return urlFragment
    }

    fun descramble(bitmap: Bitmap, key: String): Bitmap {
        val seed = decodeBase64Url(key.removePrefix(PREFIX)) ?: return bitmap
        if (seed.size != SEED_LENGTH) return bitmap

        val width = bitmap.width
        val height = bitmap.height
        if (width <= 0 || height <= 0) return bitmap

        val layout = buildLayout(seed, height) ?: return bitmap
        val out = Bitmap.createBitmap(width, height, bitmap.config ?: Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        for ((dstY, srcY, tileH) in layout) {
            canvas.drawBitmap(
                bitmap,
                Rect(0, srcY, width, srcY + tileH),
                Rect(0, dstY, width, dstY + tileH),
                null,
            )
        }
        return out
    }

    private fun buildLayout(seed: ByteArray, height: Int): List<Triple<Int, Int, Int>>? {
        val rng = HmacPrng(seed)
        val rows = 8 + rng.nextInt(13)
        val tileH = 16 * (height / (16 * rows))
        if (tileH < 16) return null

        val perm = IntArray(rows) { it }
        for (i in rows - 1 downTo 1) {
            val j = rng.nextInt(i + 1)
            val tmp = perm[i]
            perm[i] = perm[j]
            perm[j] = tmp
        }

        val total = rows * tileH
        if (total > height) return null

        val layout = ArrayList<Triple<Int, Int, Int>>(rows + 1)
        for (i in 0 until rows) {
            layout.add(Triple(perm[i] * tileH, i * tileH, tileH))
        }
        if (height > total) {
            layout.add(Triple(total, total, height - total))
        }
        return layout
    }

    private fun decodeBase64Url(input: String): ByteArray? {
        val out = java.io.ByteArrayOutputStream(input.length)
        var bits = 0
        var value = 0
        for (ch in input) {
            val digit = ALPHABET.indexOf(ch)
            if (digit < 0) return null
            value = (value shl 6) or digit
            bits += 6
            if (bits >= 8) {
                bits -= 8
                out.write((value shr bits) and 0xff)
            }
        }
        return out.toByteArray()
    }

    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
}

private class HmacPrng(seed: ByteArray) {
    private val mac = Mac.getInstance("HmacSHA256").apply {
        init(SecretKeySpec(seed, "HmacSHA256"))
    }
    private var counter = 0
    private var buf = ByteArray(0)
    private var pos = 0

    private fun nextUint32(): Int {
        if (pos >= buf.size) {
            val msg = ByteArray(4)
            msg.writeIntBigEndian(0, counter++)
            buf = mac.doFinal(msg)
            pos = 0
        }
        val v = buf.readIntBigEndian(pos)
        pos += 4
        return v
    }

    fun nextInt(n: Int): Int {
        val limit = 0x100000000L / n * n
        var r = nextUint32().toLong() and 0xffffffffL
        while (r >= limit) {
            r = nextUint32().toLong() and 0xffffffffL
        }
        return (r % n).toInt()
    }
}

// ============================ Image interceptor ============================

class ScrambleInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val key = Scramble.shouldDescramble(request.url.fragment) ?: return chain.proceed(request)

        val cleanUrl = request.url.newBuilder().fragment(null).build()
        val response = chain.proceed(request.newBuilder().url(cleanUrl).build())
        if (!response.isSuccessful) return response

        val decoded = response.body.byteStream().use { ImageDecoder.decode(it.readBytes()) }
        val out = try {
            Scramble.descramble(decoded, key)
        } finally {
            decoded.recycle()
        }

        val buffer = Buffer()
        out.compress(Bitmap.CompressFormat.PNG, 100, buffer.outputStream())
        out.recycle()
        return response.newBuilder()
            .body(buffer.asResponseBody("image/png".toMediaType()))
            .build()
    }
}
