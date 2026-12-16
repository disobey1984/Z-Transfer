import app.ztransfer.ptp.*
import java.io.File
import java.io.IOException
import javax.net.SocketFactory

/**
 * Reconnect + resume against the fake camera:
 *   args: <port of camera with "nopairing,drop"> <its file dir> <port of camera with "nopairing,dropforever">
 */
fun main(args: Array<String>) {
    val port = args[0].toInt()
    val dir = File(args[1])
    val portForever = args[2].toInt()
    val guid = hexToBytes("2441541a1c48d40ee96576217e90c1c2")

    fun link(p: Int) = CameraLink(guid, "Z-Transfer (Test)", object : CameraLink.Callbacks {
        override fun status(step: CameraLink.Step, attempt: Int) = println("  [status] $step" + if (attempt > 0) " $attempt" else "")
        override fun endpoint() = CameraLink.Endpoint(SocketFactory.getDefault(), "127.0.0.1", p)
        override fun isPaired(cameraKey: String) = true
        override fun setPaired(cameraKey: String, paired: Boolean) {}
        override fun confirmPairingCode(expected: String): Boolean = error("no pairing expected")
        override fun isCancelled() = false
    })

    val fast = Reconnect.Policy(longArrayOf(300, 300, 500, 800, 1000, 1500, 2000, 3000), 30_000)

    // 1) The link breaks twice inside a video transfer (RST, then FIN; the camera's Wi-Fi is down for
    //    2 s each time): reconnect, resume at the last written byte, result must be bit-exact.
    var cam = link(port).open(false)
    val infos = cam.getObjectHandles(cam.getStorageIds()[0]).map { cam.getObjectInfo(it) }
    val mov = infos.first { it.filename.endsWith(".MOV") }
    val tgt = MemTarget()
    var ok = 0
    var failed = 0
    val hooks = object : Reconnect.Hooks {
        override fun isLinkDown() = !cam.isConnected
        override fun reconnect(attempt: Int, total: Int): Boolean {
            try {
                cam = link(port).reopen()
            } catch (e: IOException) {
                failed++
                println("  attempt $attempt/$total failed (${e.javaClass.simpleName}) at ${tgt.out.size()} bytes")
                throw e
            }
            ok++
            println("  attempt $attempt/$total: reconnected, resuming at ${tgt.out.size()} bytes")
            return true
        }
        override fun cancelled() = false
        override fun progressMark() = tgt.out.size().toLong()
    }
    val t0 = System.currentTimeMillis()
    val n = Reconnect.run(hooks, fast) {
        cam.download(mov.handle, mov.compressedSize, tgt.out.size().toLong(), tgt, {}, { false })
    }
    val expect = File(dir, mov.filename).readBytes()
    check(n == expect.size.toLong()) { "size $n vs ${expect.size}" }
    check(md5(tgt.out.toByteArray()) == md5(expect)) { "md5 mismatch after reconnect" }
    check(ok == 2) { "expected 2 successful reconnects, got $ok" }
    check(failed >= 1) { "expected failed attempts while the camera Wi-Fi was down" }
    println("  OK: 2 link drops survived ($failed failed attempts), ${System.currentTimeMillis() - t0} ms, md5 matches")

    // 2) A camera error code (link still up) is not a reason to reconnect.
    var reconnectCalls = 0
    val errHooks = object : Reconnect.Hooks {
        override fun isLinkDown() = !cam.isConnected
        override fun reconnect(attempt: Int, total: Int): Boolean { reconnectCalls++; return true }
        override fun cancelled() = false
    }
    try {
        Reconnect.run(errHooks, fast) { cam.getObjectInfo(0xDEAD) }
        error("expected PtpException")
    } catch (e: PtpException) {
        check(reconnectCalls == 0 && cam.isConnected) { "reconnected on a camera error" }
        println("  OK: camera error 0x${Integer.toHexString(e.code)} passed through without reconnect")
    }
    cam.close()

    // 3) The camera never comes back: give up after the allowed attempts with GaveUpException.
    var c2 = link(portForever).open(false)
    val mov2 = c2.getObjectHandles(c2.getStorageIds()[0]).map { c2.getObjectInfo(it) }.first { it.filename.endsWith(".MOV") }
    val tgt2 = MemTarget()
    try {
        Reconnect.run(object : Reconnect.Hooks {
            override fun isLinkDown() = !c2.isConnected
            override fun reconnect(attempt: Int, total: Int): Boolean { c2 = link(portForever).reopen(); return true }
            override fun cancelled() = false
            override fun progressMark() = tgt2.out.size().toLong()
        }, Reconnect.Policy(longArrayOf(100, 100, 100), 20_000)) {
            c2.download(mov2.handle, mov2.compressedSize, tgt2.out.size().toLong(), tgt2, {}, { false })
        }
        error("expected GaveUpException")
    } catch (e: Reconnect.GaveUpException) {
        check(e.attempts == 3) { "attempts ${e.attempts}" }
        println("  OK: gave up after ${e.attempts} attempts (${e.cause?.javaClass?.simpleName}), kept ${tgt2.out.size()} bytes for later")
    }

    // 4) Synthetic: progress between drops gives a fresh budget; no progress uses it up.
    var drops = 0
    var mark = 0L
    val flaky = object : Reconnect.Hooks {
        override fun isLinkDown() = true
        override fun reconnect(attempt: Int, total: Int) = true
        override fun cancelled() = false
        override fun progressMark() = mark
        override fun sleep(ms: Long) {}
    }
    val r = Reconnect.run(flaky, Reconnect.Policy(longArrayOf(1, 1), 60_000)) {
        if (drops < 6) { drops++; mark += 1000; throw IOException("drop $drops") }
        "done"
    }
    check(r == "done" && drops == 6)
    drops = 0
    try {
        Reconnect.run<Unit>(flaky, Reconnect.Policy(longArrayOf(1, 1), 60_000)) { drops++; throw IOException("no progress") }
        error("expected GaveUpException")
    } catch (e: Reconnect.GaveUpException) {
        check(drops == 3 && e.attempts == 2) { "drops=$drops attempts=${e.attempts}" }
    }
    println("  OK: attempt budget resets only after progress")

    // 5) Synthetic: time budget, and cancelling while waiting.
    var clock = 0L
    try {
        Reconnect.run<Unit>(object : Reconnect.Hooks {
            override fun isLinkDown() = true
            override fun reconnect(attempt: Int, total: Int): Boolean = throw IOException("still down")
            override fun cancelled() = false
            override fun sleep(ms: Long) { clock += ms }
            override fun now() = clock
        }, Reconnect.Policy(longArrayOf(5000, 5000, 5000, 5000, 5000), 12_000)) { throw IOException("drop") }
        error("expected GaveUpException")
    } catch (e: Reconnect.GaveUpException) {
        check(e.attempts == 3) { "time budget: ${e.attempts} attempts" }
    }
    var cancel = false
    try {
        Reconnect.run<Unit>(object : Reconnect.Hooks {
            override fun isLinkDown() = true
            override fun reconnect(attempt: Int, total: Int): Boolean { cancel = true; throw IOException("down") }
            override fun cancelled() = cancel
            override fun sleep(ms: Long) {}
        }, fast) { throw IOException("drop") }
        error("expected CancelledException")
    } catch (e: CancelledException) {
        println("  OK: time budget and cancel while waiting")
    }
    println("RECONNECT TESTS PASSED")
}
