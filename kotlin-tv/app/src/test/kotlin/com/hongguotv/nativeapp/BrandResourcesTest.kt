package com.hongguotv.nativeapp

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.zip.InflaterInputStream
import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21, 26, 33], qualifiers = "mdpi")
class BrandResourcesTest {
    @Test fun manifestIconKeepsTransparentBackgroundAroundTvBody() {
        val app = RuntimeEnvironment.getApplication()
        val info = app.packageManager.getApplicationInfo(app.packageName, 0)
        val icon = app.resources.getDrawable(info.icon, app.theme)
        assertTrue("Expected transparent RGBA BitmapDrawable without opaque AdaptiveIconDrawable backdrop", icon is BitmapDrawable)
        assertEquals(80, icon.intrinsicWidth)
        assertEquals(80, icon.intrinsicHeight)
        val banner = app.resources.getDrawable(info.banner, app.theme)
        assertTrue(banner is BitmapDrawable)
        assertEquals(160, banner.intrinsicWidth)
        assertEquals(90, banner.intrinsicHeight)
        for (size in listOf(24, 48, 160)) {
            val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            icon.setBounds(0, 0, size, size)
            icon.draw(Canvas(bitmap))
            bitmap.recycle()
        }
        for (resId in listOf(info.icon, R.drawable.app_icon)) {
            val (w, h, rgba) = decodeRgbaPng(app.resources.openRawResource(resId).use { it.readBytes() })
            fun pixel(x: Int, y: Int): IntArray = IntArray(4) { rgba[(y * w + x) * 4 + it].toInt() and 0xFF }
            // 图标取自用户提供的去水印原图，仅做背景透明化与等比缩放：四角必须全透明，
            // 主体保持不透明，这样应用内深色背景上不会再出现白色方块。
            for ((x, y) in listOf(0 to 0, w - 1 to 0, 0 to h - 1, w - 1 to h - 1)) {
                val corner = pixel(x, y)
                assertEquals("Expected fully transparent corner at ($x,$y), got ${corner.joinToString(",")}", 0, corner[3])
            }
            val center = pixel(w / 2, h / 2)
            assertTrue("Expected opaque TV body at center, got ${center.joinToString(",")}", center[3] >= 240)
            // 原图果梗触及画布上沿，故按“上沿中段之外必须透明”校验外轮廓，避免整幅图铺满画布。
            assertEquals("Expected transparent background at bottom center edge", 0, pixel(w / 2, h - 1)[3])
            assertEquals("Expected transparent background at left center edge", 0, pixel(0, h / 2)[3])
            assertEquals("Expected transparent background at right center edge", 0, pixel(w - 1, h / 2)[3])
        }
    }

    private fun decodeRgbaPng(bytes: ByteArray): Triple<Int, Int, ByteArray> {
        val sig = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        assertArrayEquals(sig, bytes.copyOfRange(0, 8))
        val buf = ByteBuffer.wrap(bytes, 8, bytes.size - 8)
        var width = 0
        var height = 0
        var channels = 4
        val idat = ByteArrayOutputStream()
        while (buf.hasRemaining()) {
            val len = buf.int
            val typeBytes = ByteArray(4).also { buf.get(it) }
            val type = String(typeBytes, Charsets.US_ASCII)
            val data = ByteArray(len).also { buf.get(it) }
            buf.int // CRC
            when (type) {
                "IHDR" -> {
                    val hdr = ByteBuffer.wrap(data)
                    width = hdr.int
                    height = hdr.int
                    assertEquals(8, hdr.get().toInt() and 0xFF)
                    // aapt2 打包时会把全不透明的 RGBA 优化成 RGB，两种 colorType 都接受，统一展开为 RGBA。
                    val colorType = hdr.get().toInt() and 0xFF
                    assertTrue("Expected 8-bit RGB(A) PNG (colorType 2/6), got $colorType", colorType == 2 || colorType == 6)
                    channels = if (colorType == 6) 4 else 3
                }
                "IDAT" -> idat.write(data)
                "IEND" -> break
            }
        }
        val raw = InflaterInputStream(ByteArrayInputStream(idat.toByteArray())).use { it.readBytes() }
        val stride = width * channels
        assertEquals(height * (1 + stride), raw.size)
        val scanline = ByteArray(height * stride)
        for (y in 0 until height) {
            val filter = raw[y * (1 + stride)].toInt() and 0xFF
            val rowIn = y * (1 + stride) + 1
            val rowOut = y * stride
            for (i in 0 until stride) {
                val xByte = raw[rowIn + i].toInt() and 0xFF
                val a = if (i >= channels) scanline[rowOut + i - channels].toInt() and 0xFF else 0
                val b = if (y > 0) scanline[rowOut - stride + i].toInt() and 0xFF else 0
                val c = if (i >= channels && y > 0) scanline[rowOut - stride + i - channels].toInt() and 0xFF else 0
                val recon = when (filter) {
                    0 -> xByte
                    1 -> xByte + a
                    2 -> xByte + b
                    3 -> xByte + ((a + b) ushr 1)
                    4 -> {
                        val p = a + b - c
                        val pa = abs(p - a)
                        val pb = abs(p - b)
                        val pc = abs(p - c)
                        val pr = if (pa <= pb && pa <= pc) a else if (pb <= pc) b else c
                        xByte + pr
                    }
                    else -> fail("Unsupported PNG filter $filter") as Nothing
                }
                scanline[rowOut + i] = (recon and 0xFF).toByte()
            }
        }
        val out = ByteArray(height * width * 4)
        for (i in 0 until width * height) {
            out[i * 4] = scanline[i * channels]
            out[i * 4 + 1] = scanline[i * channels + 1]
            out[i * 4 + 2] = scanline[i * channels + 2]
            out[i * 4 + 3] = if (channels == 4) scanline[i * channels + 3] else 0xFF.toByte()
        }
        return Triple(width, height, out)
    }
}
