package com.alyssis.meshfiles.data.pairing

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

/** A QR code as a square grid of modules, without any quiet zone: the renderer adds it. */
class QrMatrix(val size: Int, private val dark: BooleanArray) {
    fun isDark(x: Int, y: Int): Boolean = x in 0 until size && y in 0 until size && dark[y * size + x]

    companion object {
        /** Error correction level M: a good balance between size and how forgiving a phone camera can be. */
        fun encode(text: String): QrMatrix {
            val hints = mapOf<EncodeHintType, Any>(
                EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
                EncodeHintType.CHARACTER_SET to "UTF-8",
                EncodeHintType.MARGIN to 0,
            )
            // Requested size 0x0 with margin 0 makes ZXing return exactly one pixel per module.
            val bits = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, hints)
            val n = bits.width
            val dark = BooleanArray(n * bits.height)
            for (y in 0 until bits.height) for (x in 0 until n) dark[y * n + x] = bits.get(x, y)
            return QrMatrix(n, dark)
        }
    }
}
