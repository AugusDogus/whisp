package whisp.chat.feature.camera.editor

import java.io.ByteArrayOutputStream

/** Generates a minimal valid multi-frame GIF89a with distinct frames for decode tests. */
internal fun syntheticGif(width: Int, height: Int, frames: Int): ByteArray {
    val out = ByteArrayOutputStream()
    // Header
    out.write("GIF89a".toByteArray())
    // Logical Screen Descriptor (2-color global color table: packed = 0x80)
    fun writeLE16(v: Int) {
        out.write(v and 0xFF)
        out.write((v shr 8) and 0xFF)
    }
    writeLE16(width)
    writeLE16(height)
    out.write(0x80) // Global color table flag=1, size=0 (2 colors)
    out.write(0)
    out.write(0)
    // Global Color Table (2 RGB entries)
    out.write(byteArrayOf(0x10, 0x20, 0x30, 0xE0.toByte(), 0x80.toByte(), 0x40))
    // NETSCAPE2.0 looping extension
    out.write(byteArrayOf(0x21, 0xFF.toByte(), 0x0B))
    out.write("NETSCAPE2.0".toByteArray())
    out.write(byteArrayOf(0x03, 0x01, 0x00, 0x00, 0x00))
    // Build LZW-compressed uncompressed-code stream for a solid frame of color index c
    fun writeFrame(colorIndex: Int) {
        // Graphics Control Extension (delay = 50ms = 5 centiseconds)
        out.write(byteArrayOf(0x21, 0xF9.toByte(), 0x04, 0x00, 0x05, 0x00, 0x00, 0x00))
        // Image Descriptor
        out.write(0x2C)
        writeLE16(0)
        writeLE16(0)
        writeLE16(width)
        writeLE16(height)
        out.write(0x00)
        // LZW minimum code size = 2 (clear=4, eoi=5, literals=0..1)
        out.write(0x02)
        // Emit 3-bit codes: CLEAR, pixel, CLEAR, pixel... (simple valid LZW with no table overflow)
        val sub = ByteArrayOutputStream()
        var bitBuf = 0
        var bitCount = 0
        fun emit(code: Int) {
            bitBuf = bitBuf or (code shl bitCount)
            bitCount += 3
            while (bitCount >= 8) {
                sub.write(bitBuf and 0xFF)
                bitBuf = bitBuf ushr 8
                bitCount -= 8
            }
        }
        emit(4) // CLEAR
        val pixels = width * height
        for (p in 0 until pixels) {
            emit((colorIndex + (p and 1)) and 1)
            if ((p and 1) == 1) emit(4) // keep code size at 3 bits
        }
        emit(5) // EOI
        if (bitCount > 0) sub.write(bitBuf and 0xFF)
        val data = sub.toByteArray()
        var offset = 0
        while (offset < data.size) {
            val chunk = minOf(255, data.size - offset)
            out.write(chunk)
            out.write(data, offset, chunk)
            offset += chunk
        }
        out.write(0x00) // Block terminator
    }
    for (f in 0 until frames) writeFrame(f and 1)
    out.write(0x3B) // Trailer
    return out.toByteArray()
}
