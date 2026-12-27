package com.arrowy.solver

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Flower-path puzzle: hare start cell se shuru, saare khaali cells ek hi lakeer mein cover karne hain. */
class Board(
    val rows: Int, val cols: Int,
    val cx: DoubleArray, val cy: DoubleArray,   // har cell ka center (index = r*cols+c)
    val free: BooleanArray,                      // true = chal sakte hain
    val start: Int,
    val cell: Double
) {
    val sig: Int get() {
        var h = rows * 31 + cols
        for (i in free.indices) h = h * 31 + (if (free[i]) 1 else 0) + (if (i == start) 7 else 0)
        return h or 1
    }
}

object Solver {
    private fun r(c: Int) = (c shr 16) and 255
    private fun g(c: Int) = (c shr 8) and 255
    private fun b(c: Int) = c and 255

    private fun isCellBrown(c: Int) = abs(r(c) - 140) < 24 && abs(g(c) - 84) < 24 && abs(b(c) - 2) < 30
    private fun isStartGreen(c: Int) = g(c) > 110 && r(c) < 60 && b(c) < 100 && g(c) - r(c) > 90
    private fun isPathGreen(c: Int) = g(c) > 100 && r(c) < 70 && g(c) - r(c) > 70 && g(c) > b(c) - 20
    private fun isWhite(c: Int) = r(c) > 225 && g(c) > 225 && b(c) > 225

    private fun near(c: Int, rr: Int, gg: Int, bb: Int, tol: Int) =
        abs(r(c) - rr) <= tol && abs(g(c) - gg) <= tol && abs(b(c) - bb) <= tol

    private class Comp(val x0: Int, val y0: Int, val x1: Int, val y1: Int, val n: Int) {
        val w get() = x1 - x0 + 1
        val h get() = y1 - y0 + 1
        val cx get() = (x0 + x1) / 2.0
        val cy get() = (y0 + y1) / 2.0
    }

    private fun components(mask: BooleanArray, w: Int, h: Int, y0: Int, y1: Int): List<Comp> {
        val seen = BooleanArray(w * h)
        val out = ArrayList<Comp>()
        val st = IntArray(w * h)
        for (y in y0 until y1) for (x in 0 until w) {
            val s = y * w + x
            if (!mask[s] || seen[s]) continue
            var sp = 0
            st[sp++] = s; seen[s] = true
            var minx = x; var maxx = x; var miny = y; var maxy = y; var cnt = 0
            while (sp > 0) {
                val p = st[--sp]
                cnt++
                val px = p % w; val py = p / w
                if (px < minx) minx = px; if (px > maxx) maxx = px
                if (py < miny) miny = py; if (py > maxy) maxy = py
                if (px > 0 && mask[p - 1] && !seen[p - 1]) { seen[p - 1] = true; st[sp++] = p - 1 }
                if (px < w - 1 && mask[p + 1] && !seen[p + 1]) { seen[p + 1] = true; st[sp++] = p + 1 }
                if (py > y0 && mask[p - w] && !seen[p - w]) { seen[p - w] = true; st[sp++] = p - w }
                if (py < y1 - 1 && mask[p + w] && !seen[p + w]) { seen[p + w] = true; st[sp++] = p + w }
            }
            out.add(Comp(minx, miny, maxx, maxy, cnt))
        }
        return out
    }

    private fun clusters(v: List<Double>, tol: Double): List<Double> {
        val s = v.sorted()
        val res = ArrayList<Double>()
        var cur = ArrayList<Double>()
        for (x in s) {
            if (cur.isNotEmpty() && x - cur.last() > tol) { res.add(cur.average()); cur = ArrayList() }
            cur.add(x)
        }
        if (cur.isNotEmpty()) res.add(cur.average())
        return res
    }

    /** Detect result: kind 0 = kuch nahi, 1 = taaza board, 2 = lakeer pehle se bani hui. */
    class Det(val kind: Int, val board: Board?)

    fun detect(px: IntArray, w: Int, h: Int): Det {
        val y0 = (h * 0.23).toInt()
        val y1 = (h * 0.765).toInt()
        // Board ke andar cells: bhoora cell, hara start cell, safed bindi, (phool ke chaaron taraf bhoora)
        val mask = BooleanArray(w * h)
        val gmask = BooleanArray(w * h)
        for (y in y0 until y1) for (x in 0 until w) {
            val c = px[y * w + x]
            val sg = isStartGreen(c)
            if (isCellBrown(c) || sg) mask[y * w + x] = true
            if (isPathGreen(c)) gmask[y * w + x] = true
        }
        // modal cell size (hare ko chhodkar bhoore cells se)
        val brown = BooleanArray(w * h)
        for (i in mask.indices) brown[i] = mask[i] && isCellBrown(px[i])
        val bc = components(brown, w, h, y0, y1).filter { it.w >= 18 && it.h >= 18 && it.w < w / 3 && abs(it.w - it.h) <= max(4, it.w / 6) && it.n > it.w * it.h * 0.45 }
        val gcAll = components(gmask, w, h, y0, y1).filter { it.n > 150 }
        if (bc.isEmpty() && gcAll.isEmpty()) return Det(0, null)
        val sizes = (if (bc.isNotEmpty()) bc else gcAll).map { it.w }.sorted()
        val m = sizes[sizes.size / 2].toDouble()
        // Hare components
        val gsq = gcAll.filter { abs(it.w - m) <= m * 0.2 && abs(it.h - m) <= m * 0.2 }
        val bigGreen = gcAll.any { max(it.w, it.h) > m * 1.45 && it.w * it.h > 0 && it.n > m * m * 0.9 }
        if (gsq.size != 1 || bigGreen) {
            if (bigGreen || gcAll.isNotEmpty() && bc.size >= 1) return Det(2, null)
            return Det(0, null)
        }
        val cells = ArrayList<Comp>()
        for (c in bc) if (abs(c.w - m) <= m * 0.2 && abs(c.h - m) <= m * 0.2) cells.add(c)
        cells.add(gsq[0])
        if (cells.size < 4) return Det(0, null)
        val xs = clusters(cells.map { it.cx }, m * 0.4)
        val ys = clusters(cells.map { it.cy }, m * 0.4)
        if (xs.size < 2 || ys.size < 2 || xs.size > 20 || ys.size > 20) return Det(0, null)
        // pitch regular hona chahiye
        fun regular(v: List<Double>): Boolean {
            val d = (1 until v.size).map { v[it] - v[it - 1] }
            val p = d.min()
            return d.all { val k = Math.round(it / p).toDouble(); abs(it - k * p) < p * 0.18 }
        }
        if (!regular(xs) || !regular(ys)) return Det(0, null)
        val cols = xs.size; val rows = ys.size
        val cx = DoubleArray(rows * cols); val cy = DoubleArray(rows * cols)
        val free = BooleanArray(rows * cols)
        val present = BooleanArray(rows * cols)
        for (rr in 0 until rows) for (cc in 0 until cols) { cx[rr * cols + cc] = xs[cc]; cy[rr * cols + cc] = ys[rr] }
        var start = -1
        for (cm in cells) {
            val ci = xs.indices.minByOrNull { abs(xs[it] - cm.cx) }!!
            val ri = ys.indices.minByOrNull { abs(ys[it] - cm.cy) }!!
            val idx = ri * cols + ci
            if (present[idx]) return Det(0, null)   // do component ek hi jagah
            present[idx] = true
            if (cm === gsq[0]) { start = idx; free[idx] = true; continue }
            // Plain: beech ke 60% hisse mein ~sab bhoora; phool/anya cheez ho to band
            val hw = (m * 0.3).toInt()
            var tot = 0; var ok = 0
            for (yy in (cm.cy.toInt() - hw)..(cm.cy.toInt() + hw)) for (xx in (cm.cx.toInt() - hw)..(cm.cx.toInt() + hw)) {
                if (xx < 0 || yy < 0 || xx >= w || yy >= h) continue
                tot++
                if (isCellBrown(px[yy * w + xx])) ok++
            }
            free[idx] = tot > 0 && ok >= tot * 0.9
        }
        if (start < 0) return Det(0, null)
        return Det(1, Board(rows, cols, cx, cy, free, start, m))
    }

    /** Hamiltonian raasta: start se shuru, saare free cells ek baar. Na mile to sabse lamba mila hua. */
    fun solve(bd: Board, limitMs: Long = 4000): IntArray? {
        val R = bd.rows; val C = bd.cols; val N = R * C
        val free = bd.free
        var total = 0
        for (i in 0 until N) if (free[i]) total++
        val nb = Array(N) { i ->
            val r0 = i / C; val c0 = i % C
            val l = ArrayList<Int>()
            if (r0 > 0 && free[i - C]) l.add(i - C)
            if (r0 < R - 1 && free[i + C]) l.add(i + C)
            if (c0 > 0 && free[i - 1]) l.add(i - 1)
            if (c0 < C - 1 && free[i + 1]) l.add(i + 1)
            l.toIntArray()
        }
        val vis = BooleanArray(N)
        val path = IntArray(total)
        var best: IntArray? = null
        var bestLen = 0
        val deadline = System.currentTimeMillis() + limitMs
        var steps = 0L
        var timeout = false
        val stack = IntArray(N)
        val seen = IntArray(N)
        var stamp = 0

        fun ok(cur: Int, depth: Int): Boolean {
            // Bache hue free cells cur se judne chahiye; zyada se zyada ek "dead end" (aakhri cell) ho sakta hai
            val remaining = total - depth
            if (remaining == 0) return true
            stamp++
            var sp = 0
            var reached = 0
            for (n in nb[cur]) if (!vis[n] && seen[n] != stamp) { seen[n] = stamp; stack[sp++] = n }
            if (sp == 0) return false
            while (sp > 0) {
                val p = stack[--sp]; reached++
                for (n in nb[p]) if (!vis[n] && seen[n] != stamp) { seen[n] = stamp; stack[sp++] = n }
            }
            if (reached != remaining) return false
            var dead = 0
            for (i in 0 until N) if (free[i] && !vis[i]) {
                var d = 0
                for (n in nb[i]) if (!vis[n] || n == cur) d++
                if (d == 0) return false
                if (d == 1) dead++
            }
            return dead <= 1
        }

        fun dfs(cur: Int, depth: Int): Boolean {
            if (timeout) return false
            if (depth > bestLen) { bestLen = depth; best = path.copyOf(depth) }
            if (depth == total) return true
            if ((++steps and 1023L) == 0L && System.currentTimeMillis() > deadline) { timeout = true; return false }
            val cand = nb[cur].filter { !vis[it] }.sortedBy { n -> nb[n].count { !vis[it] } }
            for (n in cand) {
                vis[n] = true; path[depth] = n
                if (ok(n, depth + 1) && dfs(n, depth + 1)) return true
                vis[n] = false
                if (timeout) return false
            }
            return false
        }
        vis[bd.start] = true; path[0] = bd.start
        if (dfs(bd.start, 1)) return path.copyOf(total)
        return best
    }

    /** Level complete screen: neela background + hara Next + sunehra x4 button. */
    fun isLevelComplete(px: IntArray, w: Int, h: Int): Boolean {
        fun at(fx: Double, fy: Double) = px[(h * fy).toInt().coerceIn(0, h - 1) * w + (w * fx).toInt().coerceIn(0, w - 1)]
        var bg = 0
        for ((fx, fy) in listOf(0.04 to 0.5, 0.96 to 0.5, 0.08 to 0.9, 0.95 to 0.94, 0.5 to 0.975, 0.04 to 0.7))
            if (near(at(fx, fy), 55, 158, 255, 30)) bg++
        if (bg < 4) return false
        val next = near(at(0.35, 0.709), 108, 195, 38, 40) || near(at(0.65, 0.709), 108, 195, 38, 40)
        val gold = near(at(0.36, 0.806), 228, 180, 52, 40) || near(at(0.66, 0.806), 228, 180, 52, 40)
        return next || gold
    }
}
