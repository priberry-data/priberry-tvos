package com.priberry.tvos

import android.graphics.Bitmap
import android.graphics.Color

/**
 * A small QR code encoder, so the TV can show its phone-page address without a library or an online
 * service (the address never leaves the house). Byte mode, error correction level M, versions 1 to 6:
 * up to 106 bytes, plenty for "http://192.168.1.20:8899/?k=ABC234".
 *
 * Follows the structure of Project Nayuki's reference encoder (MIT); every mask is scored and the best kept.
 */
object Qr {
    // Error correction level M, versions 1..6: EC codewords per block, number of blocks, total codewords.
    private val EC_PER_BLOCK = intArrayOf(10, 16, 26, 18, 24, 16)
    private val BLOCKS = intArrayOf(1, 1, 1, 2, 2, 4)
    private val TOTAL = intArrayOf(26, 44, 70, 100, 134, 172)
    private val ALIGN = arrayOf(intArrayOf(), intArrayOf(6, 18), intArrayOf(6, 22), intArrayOf(6, 26), intArrayOf(6, 30), intArrayOf(6, 34))

    /** The modules, [row][col], true = dark. Throws IllegalArgumentException if [text] is too long. */
    fun encode(text: String): Array<BooleanArray> {
        val bytes = text.toByteArray(Charsets.UTF_8)
        var v = 1
        while (v <= 6 && 4 + 8 + 8 * bytes.size > dataCodewords(v) * 8) v++
        require(v <= 6) { "Too long for a QR code here" }
        return Matrix(v).apply { draw(codewords(bytes, v)) }.best()
    }

    /** The code as a bitmap: [scale] pixels a module, with the standard four-module quiet zone. */
    fun bitmap(text: String, scale: Int): Bitmap {
        val m = encode(text)
        val n = m.size + 8
        val px = IntArray(n * scale * n * scale) { Color.WHITE }
        for (r in m.indices) for (c in m.indices) if (m[r][c]) {
            for (dy in 0 until scale) for (dx in 0 until scale) {
                px[((r + 4) * scale + dy) * n * scale + (c + 4) * scale + dx] = Color.BLACK
            }
        }
        return Bitmap.createBitmap(px, n * scale, n * scale, Bitmap.Config.RGB_565)
    }

    private fun dataCodewords(v: Int) = TOTAL[v - 1] - EC_PER_BLOCK[v - 1] * BLOCKS[v - 1]

    private fun codewords(bytes: ByteArray, v: Int): IntArray {
        val capacity = dataCodewords(v)
        val bits = ArrayList<Boolean>()
        fun put(value: Int, len: Int) { for (i in len - 1 downTo 0) bits += (value ushr i) and 1 == 1 }
        put(0b0100, 4)
        put(bytes.size, 8)
        for (b in bytes) put(b.toInt() and 0xFF, 8)
        put(0, minOf(4, capacity * 8 - bits.size))
        while (bits.size % 8 != 0) bits += false
        val data = IntArray(capacity)
        for (i in 0 until bits.size / 8) {
            var x = 0
            for (j in 0 until 8) x = (x shl 1) or (if (bits[i * 8 + j]) 1 else 0)
            data[i] = x
        }
        var pad = 0xEC
        for (i in bits.size / 8 until capacity) { data[i] = pad; pad = pad xor 0xEC xor 0x11 }

        // Split into equal blocks (true for level M, versions 1-6), add Reed-Solomon codewords, interleave.
        val nb = BLOCKS[v - 1]
        val ecLen = EC_PER_BLOCK[v - 1]
        val per = capacity / nb
        val divisor = rsDivisor(ecLen)
        val blocks = (0 until nb).map { data.copyOfRange(it * per, (it + 1) * per) }
        val ecs = blocks.map { rsRemainder(it, divisor) }
        val out = ArrayList<Int>(TOTAL[v - 1])
        for (i in 0 until per) for (b in blocks) out += b[i]
        for (i in 0 until ecLen) for (e in ecs) out += e[i]
        return out.toIntArray()
    }

    private fun gfMul(x: Int, y: Int): Int {
        var z = 0
        for (i in 7 downTo 0) {
            z = (z shl 1) xor ((z ushr 7) * 0x11D)
            z = z xor (((y ushr i) and 1) * x)
        }
        return z
    }

    private fun rsDivisor(degree: Int): IntArray {
        val result = IntArray(degree)
        result[degree - 1] = 1
        var root = 1
        for (i in 0 until degree) {
            for (j in 0 until degree) {
                result[j] = gfMul(result[j], root)
                if (j + 1 < degree) result[j] = result[j] xor result[j + 1]
            }
            root = gfMul(root, 0x02)
        }
        return result
    }

    private fun rsRemainder(data: IntArray, divisor: IntArray): IntArray {
        val result = IntArray(divisor.size)
        for (b in data) {
            val factor = b xor result[0]
            System.arraycopy(result, 1, result, 0, result.size - 1)
            result[result.size - 1] = 0
            for (i in result.indices) result[i] = result[i] xor gfMul(divisor[i], factor)
        }
        return result
    }

    private class Matrix(val v: Int) {
        val size = 17 + 4 * v
        val modules = Array(size) { BooleanArray(size) }
        val function = Array(size) { BooleanArray(size) }

        fun set(x: Int, y: Int, dark: Boolean) { modules[y][x] = dark; function[y][x] = true }

        fun draw(data: IntArray) {
            for (i in 0 until size) { set(6, i, i % 2 == 0); set(i, 6, i % 2 == 0) }
            finder(3, 3); finder(size - 4, 3); finder(3, size - 4)
            val pos = ALIGN[v - 1]
            for (i in pos.indices) for (j in pos.indices) {
                if ((i == 0 && j == 0) || (i == 0 && j == pos.size - 1) || (i == pos.size - 1 && j == 0)) continue
                for (dy in -2..2) for (dx in -2..2) set(pos[i] + dx, pos[j] + dy, maxOf(Math.abs(dx), Math.abs(dy)) != 1)
            }
            format(0) // reserve the format areas
            var i = 0
            var right = size - 1
            while (right >= 1) {
                if (right == 6) right = 5
                for (vert in 0 until size) for (j in 0 until 2) {
                    val x = right - j
                    val upward = ((right + 1) and 2) == 0
                    val y = if (upward) size - 1 - vert else vert
                    if (!function[y][x] && i < data.size * 8) {
                        modules[y][x] = (data[i ushr 3] ushr (7 - (i and 7))) and 1 == 1
                        i++
                    }
                }
                right -= 2
            }
        }

        private fun finder(cx: Int, cy: Int) {
            for (dy in -4..4) for (dx in -4..4) {
                val x = cx + dx; val y = cy + dy
                if (x in 0 until size && y in 0 until size) {
                    val d = maxOf(Math.abs(dx), Math.abs(dy))
                    set(x, y, d != 2 && d != 4)
                }
            }
        }

        fun format(mask: Int) {
            val data = (0 shl 3) or mask // level M = 0b00
            var rem = data
            for (k in 0 until 10) rem = (rem shl 1) xor ((rem ushr 9) * 0x537)
            val bits = ((data shl 10) or rem) xor 0x5412
            fun bit(i: Int) = (bits ushr i) and 1 == 1
            for (k in 0..5) set(8, k, bit(k))
            set(8, 7, bit(6)); set(8, 8, bit(7)); set(7, 8, bit(8))
            for (k in 9..14) set(14 - k, 8, bit(k))
            for (k in 0..7) set(size - 1 - k, 8, bit(k))
            for (k in 8..14) set(8, size - 15 + k, bit(k))
            set(8, size - 8, true)
        }

        private fun masked(mask: Int): Array<BooleanArray> {
            val m = Array(size) { modules[it].copyOf() }
            for (y in 0 until size) for (x in 0 until size) {
                if (function[y][x]) continue
                val flip = when (mask) {
                    0 -> (x + y) % 2 == 0
                    1 -> y % 2 == 0
                    2 -> x % 3 == 0
                    3 -> (x + y) % 3 == 0
                    4 -> (x / 3 + y / 2) % 2 == 0
                    5 -> x * y % 2 + x * y % 3 == 0
                    6 -> (x * y % 2 + x * y % 3) % 2 == 0
                    else -> ((x + y) % 2 + x * y % 3) % 2 == 0
                }
                if (flip) m[y][x] = !m[y][x]
            }
            return m
        }

        /** Tries all eight masks with their format bits and keeps the one with the lowest penalty. */
        fun best(): Array<BooleanArray> {
            var best: Array<BooleanArray>? = null
            var bestScore = Int.MAX_VALUE
            for (mask in 0 until 8) {
                format(mask)
                val m = masked(mask)
                val s = penalty(m)
                if (s < bestScore) { bestScore = s; best = m }
            }
            return best!!
        }

        private fun penalty(m: Array<BooleanArray>): Int {
            var score = 0
            // Runs of five or more of one colour, in rows and columns.
            for (horizontal in listOf(true, false)) for (a in 0 until size) {
                var run = 1
                for (b in 1 until size) {
                    val cur = if (horizontal) m[a][b] else m[b][a]
                    val prev = if (horizontal) m[a][b - 1] else m[b - 1][a]
                    if (cur == prev) run++ else { if (run >= 5) score += run - 2; run = 1 }
                }
                if (run >= 5) score += run - 2
            }
            // 2x2 blocks of one colour.
            for (y in 0 until size - 1) for (x in 0 until size - 1) {
                val c = m[y][x]
                if (c == m[y][x + 1] && c == m[y + 1][x] && c == m[y + 1][x + 1]) score += 3
            }
            // Finder-like 1:1:3:1:1 patterns.
            val pattern = booleanArrayOf(true, false, true, true, true, false, true)
            for (horizontal in listOf(true, false)) for (a in 0 until size) for (b in 0..size - 7) {
                var match = true
                for (k in 0 until 7) if ((if (horizontal) m[a][b + k] else m[b + k][a]) != pattern[k]) { match = false; break }
                if (match) score += 40
            }
            // Balance of dark and light.
            var dark = 0
            for (row in m) for (c in row) if (c) dark++
            val total = size * size
            score += (Math.abs(dark * 20 - total * 10) + total - 1) / total * 10
            return score
        }
    }
}
