package tw.shield.home.net

import android.graphics.Bitmap
import android.graphics.Color

/**
 * Self-contained, zero-dependency ISO/IEC 18004 QR Code encoder (Byte mode, ECC Level L, Versions 1..9).
 * Supports up to 230 UTF-8 bytes — covering both LAN setup URLs and long Google Apps Script board URLs.
 */
object QrCodeGenerator {

    private data class VersionSpec(
        val version: Int,
        val totalCodewords: Int,
        val ecCodewordsPerBlock: Int,
        val numBlocks: Int,
        val alignCenters: IntArray
    )

    // Level L specs for Versions 1..9 (ISO 18004 Table 9; all uniform RS block lengths)
    private val SPECS = listOf(
        VersionSpec(1, 26, 7, 1, intArrayOf()),
        VersionSpec(2, 44, 10, 1, intArrayOf(6, 18)),
        VersionSpec(3, 70, 15, 1, intArrayOf(6, 22)),
        VersionSpec(4, 100, 20, 1, intArrayOf(6, 26)),
        VersionSpec(5, 134, 26, 1, intArrayOf(6, 30)),
        VersionSpec(6, 172, 18, 2, intArrayOf(6, 34)),
        VersionSpec(7, 196, 20, 2, intArrayOf(6, 22, 38)),
        VersionSpec(8, 242, 24, 2, intArrayOf(6, 24, 42)),
        VersionSpec(9, 292, 30, 2, intArrayOf(6, 26, 46))
    )

    fun encodeMatrix(text: String): Array<BooleanArray> {
        val dataBytes = text.toByteArray(Charsets.UTF_8)
        val spec = SPECS.firstOrNull { spec ->
            val dataCapacity = spec.totalCodewords - spec.ecCodewordsPerBlock * spec.numBlocks
            // 4-bit mode + 8-bit length + payload + 4-bit terminator
            (dataBytes.size + 2) <= dataCapacity
        } ?: throw IllegalArgumentException("QR payload too long: ${dataBytes.size} bytes")

        val dataCapacity = spec.totalCodewords - spec.ecCodewordsPerBlock * spec.numBlocks
        val bits = BitBuffer()
        bits.append(0b0100, 4) // Byte mode
        bits.append(dataBytes.size, 8)
        for (b in dataBytes) {
            bits.append(b.toInt() and 0xFF, 8)
        }
        // Terminator & byte padding
        val totalDataBits = dataCapacity * 8
        val termBits = (totalDataBits - bits.size).coerceAtMost(4)
        bits.append(0, termBits)
        while (bits.size % 8 != 0) bits.append(0, 1)
        var padToggle = true
        while (bits.size < totalDataBits) {
            bits.append(if (padToggle) 0xEC else 0x11, 8)
            padToggle = !padToggle
        }

        val dataCodewords = bits.toByteArray()
        val finalCodewords = addErrorCorrection(dataCodewords, spec)

        val size = spec.version * 4 + 17
        val modules = Array(size) { BooleanArray(size) }
        val isFunction = Array(size) { BooleanArray(size) }

        drawFunctionPatterns(spec, modules, isFunction)
        placeCodewords(finalCodewords, modules, isFunction)

        // Pick best mask (0..7) minimizing penalty
        var bestPenalty = Int.MAX_VALUE
        var bestModules = modules
        for (mask in 0..7) {
            val candidate = Array(size) { r -> modules[r].clone() }
            applyMask(mask, candidate, isFunction)
            drawFormatBits(mask, candidate)
            val penalty = computePenalty(candidate)
            if (penalty < bestPenalty) {
                bestPenalty = penalty
                bestModules = candidate
            }
        }
        return bestModules
    }

    fun renderBitmap(text: String, pixelSize: Int = 360, quietZone: Int = 3): Bitmap {
        val matrix = encodeMatrix(text)
        val count = matrix.size
        val totalModules = count + quietZone * 2
        val scale = (pixelSize / totalModules).coerceAtLeast(2)
        val actualSize = totalModules * scale
        val bmp = Bitmap.createBitmap(actualSize, actualSize, Bitmap.Config.ARGB_8888)
        val pixels = IntArray(actualSize * actualSize) { Color.WHITE }

        for (r in 0 until count) {
            for (c in 0 until count) {
                if (matrix[r][c]) {
                    val y0 = (r + quietZone) * scale
                    val x0 = (c + quietZone) * scale
                    for (dy in 0 until scale) {
                        val rowOffset = (y0 + dy) * actualSize + x0
                        for (dx in 0 until scale) {
                            pixels[rowOffset + dx] = Color.BLACK
                        }
                    }
                }
            }
        }
        bmp.setPixels(pixels, 0, actualSize, 0, 0, actualSize, actualSize)
        return bmp
    }

    private fun drawFunctionPatterns(
        spec: VersionSpec,
        modules: Array<BooleanArray>,
        isFunction: Array<BooleanArray>
    ) {
        val size = modules.size
        // Timing patterns
        for (i in 0 until size) {
            setFunc(modules, isFunction, 6, i, i % 2 == 0)
            setFunc(modules, isFunction, i, 6, i % 2 == 0)
        }
        // Finder patterns + separators
        drawFinder(modules, isFunction, 3, 3)
        drawFinder(modules, isFunction, 3, size - 4)
        drawFinder(modules, isFunction, size - 4, 3)

        // Alignment patterns
        val centers = spec.alignCenters
        for (i in centers.indices) {
            for (j in centers.indices) {
                if ((i == 0 && j == 0) || (i == 0 && j == centers.lastIndex) || (i == centers.lastIndex && j == 0)) {
                    continue
                }
                drawAlignment(modules, isFunction, centers[i], centers[j])
            }
        }

        // Reserve format info areas + dark module
        for (i in 0..8) {
            if (i != 6) {
                setFunc(modules, isFunction, 8, i, false)
                setFunc(modules, isFunction, i, 8, false)
            }
        }
        for (i in 0..7) {
            setFunc(modules, isFunction, 8, size - 1 - i, false)
            setFunc(modules, isFunction, size - 1 - i, 8, false)
        }
        setFunc(modules, isFunction, size - 8, 8, true) // Dark module

        // Version info blocks (required for Version >= 7)
        if (spec.version >= 7) {
            var rem = spec.version
            for (i in 0 until 12) {
                rem = (rem shl 1) xor ((rem ushr 11) * 0x1F25)
            }
            val bits = (spec.version shl 12) or rem
            for (i in 0 until 18) {
                val dark = getBit(bits, i)
                val a = size - 11 + (i % 3)
                val b = i / 3
                setFunc(modules, isFunction, a, b, dark)
                setFunc(modules, isFunction, b, a, dark)
            }
        }
    }

    private fun drawFinder(m: Array<BooleanArray>, f: Array<BooleanArray>, cr: Int, cc: Int) {
        val size = m.size
        for (dr in -4..4) {
            for (dc in -4..4) {
                val r = cr + dr
                val c = cc + dc
                if (r in 0 until size && c in 0 until size) {
                    val dist = maxOf(kotlin.math.abs(dr), kotlin.math.abs(dc))
                    setFunc(m, f, r, c, dist != 2 && dist != 4)
                }
            }
        }
    }

    private fun drawAlignment(m: Array<BooleanArray>, f: Array<BooleanArray>, cr: Int, cc: Int) {
        for (dr in -2..2) {
            for (dc in -2..2) {
                val dist = maxOf(kotlin.math.abs(dr), kotlin.math.abs(dc))
                setFunc(m, f, cr + dr, cc + dc, dist != 1)
            }
        }
    }

    private fun setFunc(m: Array<BooleanArray>, f: Array<BooleanArray>, r: Int, c: Int, dark: Boolean) {
        m[r][c] = dark
        f[r][c] = true
    }

    private fun placeCodewords(data: ByteArray, modules: Array<BooleanArray>, isFunction: Array<BooleanArray>) {
        val size = modules.size
        var bitIdx = 0
        var upward = true
        var col = size - 1
        while (col >= 1) {
            if (col == 6) col-- // Skip vertical timing column
            for (step in 0 until size) {
                val row = if (upward) size - 1 - step else step
                for (dx in 0..1) {
                    val c = col - dx
                    if (!isFunction[row][c]) {
                        val dark = if (bitIdx < data.size * 8) {
                            ((data[bitIdx ushr 3].toInt() ushr (7 - (bitIdx and 7))) and 1) != 0
                        } else {
                            false
                        }
                        modules[row][c] = dark
                        bitIdx++
                    }
                }
            }
            upward = !upward
            col -= 2
        }
    }

    private fun applyMask(mask: Int, modules: Array<BooleanArray>, isFunction: Array<BooleanArray>) {
        val size = modules.size
        for (r in 0 until size) {
            for (c in 0 until size) {
                if (isFunction[r][c]) continue
                val invert = when (mask) {
                    0 -> (r + c) % 2 == 0
                    1 -> r % 2 == 0
                    2 -> c % 3 == 0
                    3 -> (r + c) % 3 == 0
                    4 -> ((r / 2) + (c / 3)) % 2 == 0
                    5 -> (r * c) % 2 + (r * c) % 3 == 0
                    6 -> ((r * c) % 2 + (r * c) % 3) % 2 == 0
                    7 -> ((r + c) % 2 + (r * c) % 3) % 2 == 0
                    else -> false
                }
                if (invert) modules[r][c] = !modules[r][c]
            }
        }
    }

    private fun drawFormatBits(mask: Int, modules: Array<BooleanArray>) {
        // Error correction level L = 0b01
        val data = (0b01 shl 3) or mask
        var rem = data
        for (i in 0 until 10) {
            rem = (rem shl 1) xor ((rem ushr 9) * 0x537)
        }
        val bits = ((data shl 10) or rem) xor 0x5412
        val size = modules.size

        // First copy around top-left finder
        for (i in 0..5) modules[i][8] = getBit(bits, i)
        modules[7][8] = getBit(bits, 6)
        modules[8][8] = getBit(bits, 7)
        modules[8][7] = getBit(bits, 8)
        for (i in 9..14) modules[8][14 - i] = getBit(bits, i)

        // Second copy split across top-right & bottom-left
        for (i in 0..7) modules[8][size - 1 - i] = getBit(bits, i)
        for (i in 8..14) modules[size - 15 + i][8] = getBit(bits, i)
        modules[size - 8][8] = true
    }

    private fun getBit(value: Int, index: Int): Boolean = ((value ushr index) and 1) != 0

    private fun addErrorCorrection(data: ByteArray, spec: VersionSpec): ByteArray {
        val blocks = spec.numBlocks
        val ecLen = spec.ecCodewordsPerBlock
        val blockDataLen = data.size / blocks
        val gen = rsGenerator(ecLen)

        val dataBlocks = Array(blocks) { b ->
            data.copyOfRange(b * blockDataLen, (b + 1) * blockDataLen)
        }
        val ecBlocks = Array(blocks) { b ->
            rsRemainder(dataBlocks[b], gen)
        }

        val out = ByteArray(spec.totalCodewords)
        var idx = 0
        for (i in 0 until blockDataLen) {
            for (b in 0 until blocks) out[idx++] = dataBlocks[b][i]
        }
        for (i in 0 until ecLen) {
            for (b in 0 until blocks) out[idx++] = ecBlocks[b][i]
        }
        return out
    }

    private fun rsGenerator(degree: Int): ByteArray {
        var poly = ByteArray(degree)
        poly[degree - 1] = 1
        var root = 1
        for (i in 0 until degree) {
            for (j in 0 until degree) {
                poly[j] = gfMultiply(poly[j].toInt() and 0xFF, root).toByte()
                if (j + 1 < degree) {
                    poly[j] = (poly[j].toInt() xor (poly[j + 1].toInt() and 0xFF)).toByte()
                }
            }
            root = gfMultiply(root, 0x02)
        }
        return poly
    }

    private fun rsRemainder(data: ByteArray, gen: ByteArray): ByteArray {
        val rem = ByteArray(gen.size)
        for (b in data) {
            val factor = (b.toInt() xor rem[0].toInt()) and 0xFF
            System.arraycopy(rem, 1, rem, 0, rem.size - 1)
            rem[rem.lastIndex] = 0
            for (i in gen.indices) {
                rem[i] = (rem[i].toInt() xor gfMultiply(gen[i].toInt() and 0xFF, factor)).toByte()
            }
        }
        return rem
    }

    private fun gfMultiply(x: Int, y: Int): Int {
        var z = 0
        for (i in 7 downTo 0) {
            z = (z shl 1) xor ((z ushr 7) * 0x11D)
            z = z xor (((y ushr i) and 1) * x)
        }
        return z
    }

    private fun computePenalty(m: Array<BooleanArray>): Int {
        val n = m.size
        var penalty = 0
        // Adjacent modules in row/col
        for (r in 0 until n) {
            var run = 1
            for (c in 1 until n) {
                if (m[r][c] == m[r][c - 1]) run++ else {
                    if (run >= 5) penalty += run - 2
                    run = 1
                }
            }
            if (run >= 5) penalty += run - 2
        }
        for (c in 0 until n) {
            var run = 1
            for (r in 1 until n) {
                if (m[r][c] == m[r - 1][c]) run++ else {
                    if (run >= 5) penalty += run - 2
                    run = 1
                }
            }
            if (run >= 5) penalty += run - 2
        }
        // 2x2 blocks
        for (r in 0 until n - 1) {
            for (c in 0 until n - 1) {
                val color = m[r][c]
                if (color == m[r][c + 1] && color == m[r + 1][c] && color == m[r + 1][c + 1]) {
                    penalty += 3
                }
            }
        }
        return penalty
    }

    private class BitBuffer {
        private val bytes = mutableListOf<Byte>()
        var size: Int = 0
            private set

        fun append(value: Int, length: Int) {
            for (i in length - 1 downTo 0) {
                val bit = (value ushr i) and 1
                val byteIdx = size ushr 3
                if (byteIdx == bytes.size) bytes.add(0)
                if (bit == 1) {
                    bytes[byteIdx] = (bytes[byteIdx].toInt() or (1 shl (7 - (size and 7)))).toByte()
                }
                size++
            }
        }

        fun toByteArray(): ByteArray = bytes.toByteArray()
    }
}
