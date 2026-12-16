import app.ztransfer.ptp.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import javax.net.SocketFactory

fun md5(b: ByteArray): String = MessageDigest.getInstance("MD5").digest(b).toHex()

class MemTarget : PtpCamera.DownloadTarget {
    var out = ByteArrayOutputStream()
    override fun write(buf: ByteArray, off: Int, len: Int) = out.write(buf, off, len)
    override fun truncate() { out = ByteArrayOutputStream() }
}

fun main(args: Array<String>) {
    val port = args[0].toInt()
    val dir = File(args[1])
    val paired = HashMap<String, Boolean>()
    var codeAsked = 0
    val guid = hexToBytes("2441541a1c48d40ee96576217e90c1c2")

    fun link(g: ByteArray) = CameraLink(g, "Z-Transfer (Test)", object : CameraLink.Callbacks {
        override fun status(step: CameraLink.Step, attempt: Int) = println("  [status] $step" + if (attempt > 0) " $attempt" else "")
        override fun endpoint() = CameraLink.Endpoint(SocketFactory.getDefault(), "127.0.0.1", port)
        override fun isPaired(cameraKey: String) = paired[cameraKey] == true
        override fun setPaired(cameraKey: String, p: Boolean) { paired[cameraKey] = p }
        override fun confirmPairingCode(expected: String): Boolean {
            codeAsked++
            println("  [pairing] camera code = $expected")
            check(expected == "4711") { "wrong code $expected" }
            return true
        }
        override fun isCancelled() = false
    })

    // 1) First connection: pairing + reconnect
    val t0 = System.currentTimeMillis()
    var cam = link(guid).open(false)
    println("connected after pairing in ${System.currentTimeMillis() - t0} ms, key=${cam.cameraKey}, codeAsked=$codeAsked")
    check(codeAsked == 1)
    val di = cam.getDeviceInfo()
    println("device: ${di.manufacturer} ${di.model} fw ${di.deviceVersion} sn ${di.serialNumber} ops=${di.operations.size}")
    val storages = cam.getStorageIds()
    println("storages: ${storages.joinToString { Integer.toHexString(it) }}")
    val handles = cam.getObjectHandles(storages[0])
    val infos = handles.map { cam.getObjectInfo(it) }
    for (i in infos) println("  obj 0x${Integer.toHexString(i.handle)} ${i.filename} size=${i.compressedSize} folder=${i.isFolder} date=${i.captureDate} -> ${ObjectInfo.parsePtpDate(i.captureDate)}")
    val thumb = cam.getThumb(infos.first { !it.isFolder }.handle)
    println("thumb bytes: ${thumb.size}")

    // 2) Downloads with integrity check
    var total = 0L
    val tStart = System.currentTimeMillis()
    for (i in infos.filter { !it.isFolder }) {
        val tgt = MemTarget()
        var lastProgress = 0L
        val n = cam.download(i.handle, i.compressedSize, 0, tgt, { lastProgress = it }, { false })
        val expect = File(dir, i.filename).readBytes()
        val got = tgt.out.toByteArray()
        check(n == expect.size.toLong()) { "size mismatch ${i.filename}: $n vs ${expect.size}" }
        check(md5(got) == md5(expect)) { "md5 mismatch ${i.filename}" }
        total += n
        println("  OK ${i.filename} ${n} bytes, mode=${cam.partialMode}, lastProgress=$lastProgress")
    }
    val ms = System.currentTimeMillis() - tStart
    println("downloaded ${total / 1e6} MB in $ms ms")

    // 3) Resume: cancel after first chunk, then continue at offset
    val mov = infos.first { it.filename.endsWith(".MOV") }
    val tgt = MemTarget()
    try {
        var written = 0L
        cam.download(mov.handle, mov.compressedSize, 0, object : PtpCamera.DownloadTarget {
            override fun write(buf: ByteArray, off: Int, len: Int) { tgt.write(buf, off, len); written += len }
            override fun truncate() = tgt.truncate()
        }, {}, { written >= 3_000_000 })
        error("expected cancel")
    } catch (e: CancelledException) {
        println("  cancelled at ${tgt.out.size()} bytes (connected=${cam.isConnected})")
    }
    if (!cam.isConnected) {
        println("  reconnecting after cancel")
        cam = link(guid).open(false)
    }
    val resumed = cam.download(mov.handle, mov.compressedSize, tgt.out.size().toLong(), tgt, {}, { false })
    check(md5(tgt.out.toByteArray()) == md5(File(dir, mov.filename).readBytes())) { "resume md5 mismatch" }
    println("  resume OK ($resumed bytes), mode=${cam.partialMode}")
    cam.close()

    // 4) Reconnect with same GUID: no pairing prompt
    cam = link(guid).open(false)
    check(codeAsked == 1) { "pairing asked again" }
    println("reconnect without pairing OK; storages=${cam.getStorageIds().size}")
    Thread.sleep(2500)
    cam.close()

    // 5) Other GUID must be rejected with Init_Fail(1)
    try {
        link(hexToBytes("00112233445566778899aabbccddeeff")).open(false)
        error("expected Init_Fail")
    } catch (e: PtpInitFailException) {
        println("other GUID rejected: reason=${e.reason}")
    }
    println("ALL TESTS PASSED")
}
