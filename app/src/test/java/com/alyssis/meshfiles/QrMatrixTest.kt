package com.alyssis.meshfiles

import com.alyssis.meshfiles.data.pairing.PairingLink
import com.alyssis.meshfiles.data.pairing.QrMatrix
import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QrMatrixTest {
    private val uri = PairingLink.create(
        "Moto E7 Plus", "e7.tail1234.ts.net", "100.101.102.103", 8440, "s3cr3tTok3nAbCdEfGhJkMnPqRsTuVwX",
    ).toUri()

    /** Draws the matrix like the app does (black on white, 4-module quiet zone) and decodes it with ZXing. */
    private fun decode(m: QrMatrix, scale: Int = 6, quiet: Int = 4): String {
        val total = m.size + 2 * quiet
        val side = total * scale
        val white = -1
        val black = 0xFF000000.toInt()
        val pixels = IntArray(side * side) { white }
        for (y in 0 until m.size) for (x in 0 until m.size) {
            if (!m.isDark(x, y)) continue
            for (dy in 0 until scale) for (dx in 0 until scale) {
                pixels[((y + quiet) * scale + dy) * side + (x + quiet) * scale + dx] = black
            }
        }
        val bitmap = BinaryBitmap(HybridBinarizer(RGBLuminanceSource(side, side, pixels)))
        return QRCodeReader().decode(bitmap).text
    }

    @Test
    fun matrixHasAValidQrSize() {
        val m = QrMatrix.encode(uri)
        assertTrue(m.size >= 21)
        assertEquals(0, (m.size - 17) % 4)
    }

    @Test
    fun theRenderedCodeDecodesBackToTheExactLink() {
        assertEquals(uri, decode(QrMatrix.encode(uri)))
    }

    @Test
    fun nonAsciiAliasSurvives() {
        val link = PairingLink.create("Tel\u00E9fono de Jos\u00E9", null, "100.64.0.9", 8440, "tok").toUri()
        assertEquals(link, decode(QrMatrix.encode(link)))
    }

    @Test
    fun outOfRangeModulesAreLight() {
        val m = QrMatrix.encode(uri)
        assertEquals(false, m.isDark(-1, 0))
        assertEquals(false, m.isDark(m.size, m.size))
    }
}
