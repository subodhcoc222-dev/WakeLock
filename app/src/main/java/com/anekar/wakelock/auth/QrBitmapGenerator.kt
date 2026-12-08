package com.anekar.wakelock.auth

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint

/**
 * Pure Kotlin ISO/IEC 18004 QR Code Generator (Version 6, Error Correction Level M, 41x41 modules).
 * - Capacity: up to 106 UTF-8 bytes (our WakeLock otpauth URI is 86 bytes).
 * - Zero external dependencies (no Gradle changes required).
 * - Renders crisp high-contrast ARGB_8888 bitmap with 4-module white quiet zone.
 */
object QrBitmapGenerator {

    private const val VERSION = 6
    private const val SIZE = 41 // 21 + 4 * (6 - 1)
    private const val DATA_CODEWORDS = 108
    private const val BLOCK_COUNT = 4
    private const val DATA_PER_BLOCK = 27
    private const val ECC_PER_BLOCK = 16
    private const val EC_LEVEL_M_BITS = 0 // ISO/IEC 18004: L=01, M=00, Q=11, H=10

    fun generateQrBitmap(content: String, bitmapSizePx: Int = 640): Bitmap {
        val matrix = encodeVersion6M(content.toByteArray(Charsets.UTF_8))
        val quietZone = 4
        val totalModules = SIZE + (quietZone * 2)
        val cellPx = (bitmapSizePx / totalModules).coerceAtLeast(4)
        val finalSize = cellPx * totalModules

        val bitmap = Bitmap.createBitmap(finalSize, finalSize, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)

        val darkPaint = Paint().apply {
            color = Color.BLACK
            style = Paint.Style.FILL
            isAntiAlias = false
        }

        for (r in 0 until SIZE) {
            for (c in 0 until SIZE) {
                if (matrix[r][c]) {
                    val left = ((c + quietZone) * cellPx).toFloat()
                    val top = ((r + quietZone) * cellPx).toFloat()
                    canvas.drawRect(left, top, left + cellPx, top + cellPx, darkPaint)
                }
            }
        }
        return bitmap
    }

    private fun encodeVersion6M(data: ByteArray): Array<BooleanArray> {
        require(data.size <= 106) { "QR payload exceeds Version 6-M byte capacity (${data.size} > 106)" }

        // 1. Build Byte-Mode Data Codewords (108 bytes)
        val bits = ArrayList<Boolean>(DATA_CODEWORDS * 8)
        fun appendBits(value: Int, bitCount: Int) {
            for (i in (bitCount - 1) downTo 0) {
                bits.add(((value ushr i) and 1) != 0)
            }
        }

        appendBits(0b0100, 4) // Byte mode indicator
        appendBits(data.size, 8) // 8-bit character count (Versions 1-9)
        for (b in data) {
            appendBits(b.toInt() and 0xFF, 8)
        }

        val maxBits = DATA_CODEWORDS * 8
        val terminatorLen = minOf(4, maxBits - bits.size)
        repeat(terminatorLen) { bits.add(false) }
        while (bits.size % 8 != 0) {
            bits.add(false)
        }

        val dataCodewords = ByteArray(DATA_CODEWORDS)
        var byteIdx = 0
        var bitPos = 0
        while (bitPos < bits.size) {
            var v = 0
            for (k in 0 until 8) {
                v = (v shl 1) or (if (bits[bitPos + k]) 1 else 0)
            }
            dataCodewords[byteIdx++] = v.toByte()
            bitPos += 8
        }

        var padToggle = true
        while (byteIdx < DATA_CODEWORDS) {
            dataCodewords[byteIdx++] = if (padToggle) 0xEC.toByte() else 0x11.toByte()
            padToggle = !padToggle
        }

        // 2. Split into 4 Blocks of 27 Data + 16 Reed-Solomon ECC & Interleave (172 total codewords)
        val genPoly = buildRsGenerator(ECC_PER_BLOCK)
        val dataBlocks = Array(BLOCK_COUNT) { b ->
            dataCodewords.copyOfRange(b * DATA_PER_BLOCK, (b + 1) * DATA_PER_BLOCK)
        }
        val eccBlocks = Array(BLOCK_COUNT) { b ->
            computeRsRemainder(dataBlocks[b], genPoly, ECC_PER_BLOCK)
        }

        val interleaved = ByteArray(BLOCK_COUNT * (DATA_PER_BLOCK + ECC_PER_BLOCK))
        var outIdx = 0
        for (i in 0 until DATA_PER_BLOCK) {
            for (b in 0 until BLOCK_COUNT) {
                interleaved[outIdx++] = dataBlocks[b][i]
            }
        }
        for (i in 0 until ECC_PER_BLOCK) {
            for (b in 0 until BLOCK_COUNT) {
                interleaved[outIdx++] = eccBlocks[b][i]
            }
        }

        // 3. Place Function Patterns
        val baseModules = Array(SIZE) { BooleanArray(SIZE) }
        val isFunction = Array(SIZE) { BooleanArray(SIZE) }
        drawFunctionPatterns(baseModules, isFunction)

        // 4. Place Data + ECC Bits in Zig-Zag Pattern
        placeDataBits(baseModules, isFunction, interleaved)

        // 5. Evaluate All 8 ISO Masks and Select Lowest Penalty Score
        var bestMask = 0
        var bestPenalty = Int.MAX_VALUE
        var bestMatrix = baseModules

        for (mask in 0 until 8) {
            val candidate = Array(SIZE) { r -> baseModules[r].copyOf() }
            applyMask(candidate, isFunction, mask)
            drawFormatBits(candidate, mask)
            val penalty = computePenaltyScore(candidate)
            if (penalty < bestPenalty) {
                bestPenalty = penalty
                bestMask = mask
                bestMatrix = candidate
            }
        }

        // Ensure format bits match selected bestMask
        drawFormatBits(bestMatrix, bestMask)
        return bestMatrix
    }

    private fun drawFunctionPatterns(modules: Array<BooleanArray>, isFunction: Array<BooleanArray>) {
        fun setFunc(r: Int, c: Int, dark: Boolean) {
            if (r in 0 until SIZE && c in 0 until SIZE) {
                modules[r][c] = dark
                isFunction[r][c] = true
            }
        }

        // 3 Finder Patterns + 1-module White Separators
        fun drawFinder(top: Int, left: Int) {
            for (dr in -1..7) {
                for (dc in -1..7) {
                    val r = top + dr
                    val c = left + dc
                    if (r !in 0 until SIZE || c !in 0 until SIZE) continue
                    val dark = if (dr in 0..6 && dc in 0..6) {
                        (dr == 0 || dr == 6 || dc == 0 || dc == 6 || (dr in 2..4 && dc in 2..4))
                    } else {
                        false
                    }
                    setFunc(r, c, dark)
                }
            }
        }
        drawFinder(0, 0)
        drawFinder(0, SIZE - 7)
        drawFinder(SIZE - 7, 0)

        // Single Alignment Pattern for Version 6 at (34, 34)
        val alignCenter = 34
        for (dr in -2..2) {
            for (dc in -2..2) {
                val dist = maxOf(kotlin.math.abs(dr), kotlin.math.abs(dc))
                setFunc(alignCenter + dr, alignCenter + dc, dist != 1)
            }
        }

        // Timing Patterns (Row 6 and Col 6)
        for (i in 8 until (SIZE - 8)) {
            val dark = (i % 2 == 0)
            setFunc(6, i, dark)
            setFunc(i, 6, dark)
        }

        // Reserve Format Information Areas + Mandatory Dark Module at (4*V + 9 = 33, 8)
        for (i in 0..8) {
            if (i != 6) {
                setFunc(8, i, false)
                setFunc(i, 8, false)
            }
        }
        for (i in 0 until 8) {
            setFunc(8, SIZE - 1 - i, false)
            setFunc(SIZE - 1 - i, 8, false)
        }
        setFunc((4 * VERSION) + 9, 8, true)
    }

    private fun placeDataBits(
        modules: Array<BooleanArray>,
        isFunction: Array<BooleanArray>,
        codewords: ByteArray
    ) {
        val totalBits = codewords.size * 8
        var bitIdx = 0
        var upward = true
        var col = SIZE - 1

        while (col > 0) {
            if (col == 6) col--
            for (step in 0 until SIZE) {
                val row = if (upward) (SIZE - 1 - step) else step
                for (dx in 0..1) {
                    val c = col - dx
                    if (!isFunction[row][c]) {
                        val isDark = if (bitIdx < totalBits) {
                            val b = codewords[bitIdx ushr 3].toInt() and 0xFF
                            ((b ushr (7 - (bitIdx and 7))) and 1) != 0
                        } else {
                            false // 7 remainder bits
                        }
                        modules[row][c] = isDark
                        bitIdx++
                    }
                }
            }
            upward = !upward
            col -= 2
        }
    }

    private fun applyMask(modules: Array<BooleanArray>, isFunction: Array<BooleanArray>, mask: Int) {
        for (r in 0 until SIZE) {
            for (c in 0 until SIZE) {
                if (isFunction[r][c]) continue
                val invert = when (mask) {
                    0 -> (r + c) % 2 == 0
                    1 -> r % 2 == 0
                    2 -> c % 3 == 0
                    3 -> (r + c) % 3 == 0
                    4 -> ((r / 2) + (c / 3)) % 2 == 0
                    5 -> ((r * c) % 2) + ((r * c) % 3) == 0
                    6 -> (((r * c) % 2) + ((r * c) % 3)) % 2 == 0
                    else -> (((r + c) % 2) + ((r * c) % 3)) % 2 == 0
                }
                if (invert) {
                    modules[r][c] = !modules[r][c]
                }
            }
        }
    }

    private fun drawFormatBits(modules: Array<BooleanArray>, mask: Int) {
        val data5 = (EC_LEVEL_M_BITS shl 3) or (mask and 7)
        var rem = data5
        repeat(10) {
            rem = (rem shl 1) xor ((rem ushr 9) * 0x537)
        }
        val bits = ((data5 shl 10) or rem) xor 0x5412

        fun bitAt(pos: Int): Boolean = ((bits ushr pos) and 1) != 0

        // Copy 1 (Around Top-Left Finder: bit 14 at (8,0) down to bit 0 at (0,8))
        modules[8][0] = bitAt(14)
        modules[8][1] = bitAt(13)
        modules[8][2] = bitAt(12)
        modules[8][3] = bitAt(11)
        modules[8][4] = bitAt(10)
        modules[8][5] = bitAt(9)
        modules[8][7] = bitAt(8)
        modules[8][8] = bitAt(7)
        modules[7][8] = bitAt(6)
        modules[5][8] = bitAt(5)
        modules[4][8] = bitAt(4)
        modules[3][8] = bitAt(3)
        modules[2][8] = bitAt(2)
        modules[1][8] = bitAt(1)
        modules[0][8] = bitAt(0)

        // Copy 2 (Bottom-Left col 8: bits 14..8; Top-Right row 8: bits 7..0)
        for (i in 0 until 7) {
            modules[SIZE - 1 - i][8] = bitAt(14 - i)
        }
        for (i in 0 until 8) {
            modules[8][SIZE - 8 + i] = bitAt(7 - i)
        }
        // Dark module stays dark
        modules[(4 * VERSION) + 9][8] = true
    }

    private fun computePenaltyScore(modules: Array<BooleanArray>): Int {
        var penalty = 0

        // Rule 1: Adjacent modules in row/column with same color
        for (r in 0 until SIZE) {
            var runColor = modules[r][0]
            var runLen = 1
            for (c in 1 until SIZE) {
                if (modules[r][c] == runColor) {
                    runLen++
                } else {
                    if (runLen >= 5) penalty += 3 + (runLen - 5)
                    runColor = modules[r][c]
                    runLen = 1
                }
            }
            if (runLen >= 5) penalty += 3 + (runLen - 5)
        }
        for (c in 0 until SIZE) {
            var runColor = modules[0][c]
            var runLen = 1
            for (r in 1 until SIZE) {
                if (modules[r][c] == runColor) {
                    runLen++
                } else {
                    if (runLen >= 5) penalty += 3 + (runLen - 5)
                    runColor = modules[r][c]
                    runLen = 1
                }
            }
            if (runLen >= 5) penalty += 3 + (runLen - 5)
        }

        // Rule 2: 2x2 blocks of same color
        for (r in 0 until (SIZE - 1)) {
            for (c in 0 until (SIZE - 1)) {
                val color = modules[r][c]
                if (color == modules[r][c + 1] && color == modules[r + 1][c] && color == modules[r + 1][c + 1]) {
                    penalty += 3
                }
            }
        }

        // Rule 4: Dark/Light balance
        var darkCount = 0
        for (r in 0 until SIZE) {
            for (c in 0 until SIZE) {
                if (modules[r][c]) darkCount++
            }
        }
        val total = SIZE * SIZE
        val k = kotlin.math.abs((darkCount * 20) - (total * 10)) / total
        penalty += k * 10

        return penalty
    }

    private fun gfMul(a: Int, b: Int): Int {
        var x = a and 0xFF
        var y = b and 0xFF
        var res = 0
        while (y != 0) {
            if ((y and 1) != 0) res = res xor x
            x = x shl 1
            if ((x and 0x100) != 0) x = x xor 0x11D
            y = y ushr 1
        }
        return res
    }

    private fun buildRsGenerator(ecCount: Int): IntArray {
        var poly = IntArray(1) { 1 }
        var root = 1
        for (i in 0 until ecCount) {
            val next = IntArray(poly.size + 1)
            for (j in poly.indices) {
                next[j] = next[j] xor poly[j]
                next[j + 1] = next[j + 1] xor gfMul(poly[j], root)
            }
            poly = next
            root = gfMul(root, 2)
        }
        return poly
    }

    private fun computeRsRemainder(data: ByteArray, genPoly: IntArray, ecCount: Int): ByteArray {
        val rem = IntArray(ecCount)
        for (b in data) {
            val factor = (b.toInt() and 0xFF) xor rem[0]
            System.arraycopy(rem, 1, rem, 0, ecCount - 1)
            rem[ecCount - 1] = 0
            if (factor != 0) {
                for (j in 0 until ecCount) {
                    rem[j] = rem[j] xor gfMul(genPoly[j + 1], factor)
                }
            }
        }
        return ByteArray(ecCount) { rem[it].toByte() }
    }
}
