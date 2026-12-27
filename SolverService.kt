package com.arrowy.solver

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import android.util.DisplayMetrics
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Handler
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import android.os.Looper
import android.view.Gravity
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.Button
import android.widget.Toast
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min

class SolverService : AccessibilityService() {
    private val ui = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private var btn: Button? = null
    private var running = false
    private var gamePkg: String? = null

    private val cellMs = 85L       // ek cell se doosre cell tak drag ka samay
    private val settleMs = 1100L
    private var attempts = 0
    private var lastSig = 0
    private var stableSig = 0
    private var drawnSeen = 0
    private var lcCount = 0
    private var lcAt = 0L
    private var idleSince = 0L
    private var idleTicks = 0
    private var grabFails = 0
    private var noSol = 0
    private var levels = 0

    private val closeRe = Regex(
        "(?i)(^|[^a-z])(close|close ad|skip|skip ad|dismiss|no thanks|not now|maybe later|retry|continue|next|next level|resume|done)([^a-z]|$)|^\\s*(x|ok|okay|\u2715|\u2716|\u00d7|\u2573)\\s*$"
    )

    override fun onServiceConnected() {
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val b = Button(this)
        b.text = "\u25b6 START"
        b.setOnClickListener { if (running) stop("Tumne rok diya") else start() }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        lp.y = 40
        wm.addView(b, lp)
        btn = b
    }

    override fun onAccessibilityEvent(e: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    private fun toast(t: String) = ui.post { Toast.makeText(this, t, Toast.LENGTH_LONG).show() }

    private fun start() {
        gamePkg = rootInActiveWindow?.packageName?.toString()
        running = true
        attempts = 0; lastSig = 0; stableSig = 0; drawnSeen = 0; lcCount = 0; lcAt = 0L
        idleSince = 0L; idleTicks = 0; grabFails = 0; noSol = 0; levels = 0
        btn?.text = "\u25a0 STOP"
        ui.postDelayed({ cycle() }, 700)
    }

    private fun stop(why: String) {
        running = false
        btn?.text = "\u25b6 START"
        toast("Ruk gaya: $why")
    }

    private fun afterTap(delay: Long) { ui.postDelayed({ cycle() }, delay) }

    private fun cycle() {
        if (!running) return
        worker.execute {
            val bmp = Capture.grab()
            if (bmp == null) {
                ui.post {
                    grabFails++
                    if (grabFails >= 10) stop("Screen capture ON nahi hai. App kholkar 'Screen capture shuru karo' dabao")
                    else afterTap(800)
                }
            } else {
                grabFails = 0
                process(bmp)
            }
        }
    }

    private fun process(bmp: Bitmap) {
        val sc = min(1.0, 720.0 / bmp.width)
        val w = (bmp.width * sc).toInt()
        val h = (bmp.height * sc).toInt()
        val small = Bitmap.createScaledBitmap(bmp, w, h, true)
        val px = IntArray(w * h)
        small.getPixels(px, 0, w, 0, 0, w, h)
        val lc = Solver.isLevelComplete(px, w, h)
        val det = if (lc) Solver.Det(0, null) else Solver.detect(px, w, h)
        val board = det.board
        var path: IntArray? = null
        if (board != null) path = Solver.solve(board)
        val sol: IntArray? = path
        ui.post {
            if (!running) return@post
            if (lc) { onLevelComplete(bmp); return@post }
            if (det.kind == 2) {
                // Lakeer pehle se bani hui hai: shayad level abhi complete ho raha hai, warna Restart dabao
                drawnSeen++
                idleSince = 0L
                if (drawnSeen >= 4) {
                    drawnSeen = 0
                    toast("Purani lakeer hatane ke liye Restart dabaya")
                    tapAt(bmp.width * 0.5f, bmp.height * 1295f / 1600f) { afterTap(1500) }
                } else afterTap(900)
                return@post
            }
            drawnSeen = 0
            if (board == null) { handleOther(bmp); return@post }
            lcCount = 0
            idleSince = 0L; idleTicks = 0
            if (sol == null || sol.size < 2) {
                noSol++
                if (noSol >= 8) { stop("Is board ka hal nahi mila"); return@post }
                afterTap(700)
                return@post
            }
            // Board 2 baar ek jaisa dikhe tabhi lakeer kheencho (animation ke beech galat padhne se bachne ke liye)
            val sig = board.sig
            if (stableSig != sig) { stableSig = sig; afterTap(350); return@post }
            noSol = 0
            if (sig != lastSig) { if (lastSig != 0) levels++; lastSig = sig; attempts = 0 }
            attempts++
            if (attempts > 6) { stop("Lakeer se level poora nahi ho raha"); return@post }
            drag(board, sol, sc)
        }
    }

    /** Hare cell se shuru karke poora raasta ek hi touch-drag mein kheenchta hai. */
    private fun drag(bd: Board, sol: IntArray, sc: Double) {
        val p = Path()
        for (k in sol.indices) {
            val x = (bd.cx[sol[k]] / sc).toFloat()
            val y = (bd.cy[sol[k]] / sc).toFloat()
            if (k == 0) p.moveTo(x, y) else p.lineTo(x, y)
        }
        val dur = max(400L, (sol.size - 1) * cellMs)
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(p, 0, dur))
            .build()
        dispatchGesture(g, object : GestureResultCallback() {
            override fun onCompleted(d: GestureDescription?) { afterTap(settleMs) }
            override fun onCancelled(d: GestureDescription?) { afterTap(800) }
        }, null)
    }

    /** Level complete: pehli baar flower x4 (video) dabao, uske baad (ad ke baad ya na khule to) Next. */
    private fun onLevelComplete(bmp: Bitmap) {
        idleSince = 0L; idleTicks = 0
        attempts = 0; lastSig = 0; stableSig = 0
        val now = SystemClock.uptimeMillis()
        if (lcCount == 0) {
            lcCount = 1
            lcAt = now
            tapAt(bmp.width * 0.5f, bmp.height * 1290f / 1600f) { afterTap(3500) }
        } else if (now - lcAt < 3500) {
            afterTap(800)
        } else {
            tapAt(bmp.width * 0.5f, bmp.height * 1137f / 1600f) { afterTap(2500) }
        }
    }

    /** Board nahi dikha (ad/dialog/loading) ya level poora ho gaya. Close/Skip/Next dhundho, warna intezaar karo. */
    private fun handleOther(bmp: Bitmap) {
        val now = SystemClock.uptimeMillis()
        if (idleSince == 0L) { idleSince = now; idleTicks = 0 }
        idleTicks++
        val sec = (now - idleSince) / 1000
        if (sec > 300) { stop("5 minute se kuch nahi badla, shayad atak gaya"); return }
        if (clickNode()) { afterTap(1500); return }
        val cur = rootInActiveWindow?.packageName?.toString()
        val away = gamePkg != null && cur != null && cur != gamePkg
        if (away && sec >= 6 && idleTicks % 4 == 0) {
            performGlobalAction(GLOBAL_ACTION_BACK)
            afterTap(1500)
            return
        }
        if (sec >= 20 && idleTicks % 6 == 0) {
            performGlobalAction(GLOBAL_ACTION_BACK)
            afterTap(1500)
            return
        }
        if ((away || looksLikeAd()) && sec >= 8 && idleTicks % 3 == 0) {
            val right = (idleTicks / 3) % 2 == 1
            val x = if (right) bmp.width - bmp.width * 0.09f else bmp.width * 0.09f
            tapAt(x, bmp.height * 0.065f) { afterTap(1200) }
            return
        }
        afterTap(1000)
    }

    private fun looksLikeAd(): Boolean {
        val root = rootInActiveWindow ?: return false
        val q = java.util.ArrayDeque<AccessibilityNodeInfo>()
        q.add(root)
        var seen = 0
        while (q.isNotEmpty() && seen < 400) {
            val n = q.removeFirst()
            seen++
            val cn = n.className?.toString() ?: ""
            val t = ((n.text?.toString() ?: "") + " " + (n.contentDescription?.toString() ?: "")).lowercase()
            if (cn.contains("WebView") || t.contains("advertisement") || t.contains("sponsored")) return true
            for (i in 0 until n.childCount) n.getChild(i)?.let { q.add(it) }
        }
        return false
    }

    /** Screen par "Close/Skip/Next/Retry/OK" jaisa koi node mile to use dabata hai. */
    private fun clickNode(): Boolean {
        val root = rootInActiveWindow ?: return false
        val q = java.util.ArrayDeque<AccessibilityNodeInfo>()
        q.add(root)
        var seen = 0
        while (q.isNotEmpty() && seen < 500) {
            val n = q.removeFirst()
            seen++
            val t = (n.text?.toString() ?: "") + " " + (n.contentDescription?.toString() ?: "")
            if (t.isNotBlank() && t.length < 30 && n.isVisibleToUser && closeRe.containsMatchIn(t)) {
                var c: AccessibilityNodeInfo? = n
                while (c != null && !c.isClickable) c = c.parent
                if (c != null && c.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
                val r = Rect()
                n.getBoundsInScreen(r)
                if (r.width() > 0 && r.height() > 0) { tapAt(r.exactCenterX(), r.exactCenterY()) {}; return true }
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { q.add(it) }
        }
        return false
    }

    private fun tapAt(x: Float, y: Float, done: () -> Unit) {
        val path = Path()
        path.moveTo(x, y)
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 40))
            .build()
        dispatchGesture(g, object : GestureResultCallback() {
            override fun onCompleted(d: GestureDescription?) { done() }
            override fun onCancelled(d: GestureDescription?) { done() }
        }, null)
    }

    /** Taps ka plan (x, y, samay ms). Ek gesture mein 10 tak strokes; poora hone ke baad screen dobara dekhta hai. */
    private fun tapPlan(taps: List<FloatArray>, i: Int) {
        if (!running) return
        if (i >= taps.size) { afterTap(settleMs); return }
        val n = min(10, taps.size - i)
        val t0 = taps[i][2]
        val b = GestureDescription.Builder()
        for (k in 0 until n) {
            val p = Path()
            p.moveTo(taps[i + k][0], taps[i + k][1])
            b.addStroke(GestureDescription.StrokeDescription(p, (taps[i + k][2] - t0).toLong(), 30))
        }
        dispatchGesture(b.build(), object : GestureResultCallback() {
            override fun onCompleted(d: GestureDescription?) { tapPlan(taps, i + n) }
            override fun onCancelled(d: GestureDescription?) { afterTap(500) }
        }, null)
    }
}

object Capture {
    private var latest: Image? = null

    @Synchronized
    fun onImage(r: ImageReader) {
        val img = try { r.acquireLatestImage() } catch (e: Exception) { null } ?: return
        latest?.close()
        latest = img
    }

    @Synchronized
    fun clear() {
        latest?.close()
        latest = null
    }

    @Synchronized
    fun grab(): Bitmap? {
        val img = latest ?: return null
        return try {
            val p = img.planes[0]
            val buf = p.buffer
            buf.rewind()
            val rowPad = p.rowStride - p.pixelStride * img.width
            val wide = Bitmap.createBitmap(img.width + rowPad / p.pixelStride, img.height, Bitmap.Config.ARGB_8888)
            wide.copyPixelsFromBuffer(buf)
            Bitmap.createBitmap(wide, 0, 0, img.width, img.height)
        } catch (e: Exception) {
            null
        }
    }
}

class CaptureService : Service() {
    private var proj: MediaProjection? = null
    private var vd: VirtualDisplay? = null
    private var reader: ImageReader? = null

    override fun onBind(i: Intent?): IBinder? = null

    @Suppress("DEPRECATION")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val code = intent?.getIntExtra("code", 0) ?: 0
        val data = intent?.getParcelableExtra<Intent>("data")
        if (data == null) { stopSelf(); return START_NOT_STICKY }

        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val nb: Notification.Builder
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel("cap", "Screen capture", NotificationManager.IMPORTANCE_LOW))
            nb = Notification.Builder(this, "cap")
        } else {
            nb = Notification.Builder(this)
        }
        val n = nb.setContentTitle("Flower Path Auto")
            .setContentText("Screen capture chal raha hai")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(1, n)
        }

        release()
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val mp = mpm.getMediaProjection(code, data)
        proj = mp
        mp.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { release() }
        }, null)

        val dm = DisplayMetrics()
        (getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(dm)
        val r = ImageReader.newInstance(dm.widthPixels, dm.heightPixels, PixelFormat.RGBA_8888, 3)
        r.setOnImageAvailableListener({ Capture.onImage(it) }, ui)
        reader = r
        vd = mp.createVirtualDisplay(
            "arrowy", dm.widthPixels, dm.heightPixels, dm.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, null
        )
        return START_NOT_STICKY
    }

    private val ui = Handler(Looper.getMainLooper())

    private fun release() {
        try { vd?.release() } catch (e: Exception) {}
        try { reader?.close() } catch (e: Exception) {}
        try { proj?.stop() } catch (e: Exception) {}
        vd = null; reader = null; proj = null
        Capture.clear()
    }

    override fun onDestroy() {
        release()
        super.onDestroy()
    }
}
