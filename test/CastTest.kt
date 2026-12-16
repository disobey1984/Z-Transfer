import app.ztransfer.cast.CastMessage
import app.ztransfer.cast.CastProto
import app.ztransfer.cast.CastSession
import app.ztransfer.cast.Json
import app.ztransfer.cast.MediaServer
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.File
import java.net.InetAddress
import java.net.Socket
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.util.concurrent.CopyOnWriteArrayList
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import kotlin.system.exitProcess

private fun castCheck(ok: Boolean, what: String) {
    if (!ok) {
        println("FAIL: $what")
        exitProcess(1)
    }
    println("  OK: $what")
}

private fun castMd5(b: ByteArray) = MessageDigest.getInstance("MD5").digest(b).joinToString("") { String.format("%02x", it.toInt() and 0xFF) }

fun main(args: Array<String>) {
    // ---- JSON + framing ----
    val tricky = "Bild \"ä\" \\ neu\nZeile\u0001"
    val parsed = Json.obj(Json.parse("""{"a":${Json.quote(tricky)},"n":-1.5e2,"l":[true,false,null,{"x":[]}],"e":{}}"""))!!
    castCheck(parsed["a"] == tricky, "JSON escaping round-trip")
    castCheck(parsed["n"] == -150.0 && Json.arr(parsed["l"])!!.size == 4, "JSON numbers, arrays, literals")
    val msg = CastMessage("sender-0", "web-7", "urn:x-cast:com.google.cast.media", "{\"t\":\"äöü €\"}")
    val bo = ByteArrayOutputStream()
    CastProto.write(bo, msg)
    val back = CastProto.read(DataInputStream(ByteArrayInputStream(bo.toByteArray())))
    castCheck(back.source == msg.source && back.destination == msg.destination && back.namespace == msg.namespace && back.payload == msg.payload,
        "Cast message framing round-trip")

    // ---- session against the simulated receiver ----
    val port = args[0].toInt()
    val log = File(args[1])
    val server = MediaServer(InetAddress.getByName("127.0.0.1"))
    val img = ByteArray(300_000) { (it * 7).toByte() }
    val vid = ByteArray(2_000_000) { (it * 13 + 5).toByte() }
    val pcm = vid.copyOf().also { "PCMTRACK".toByteArray().copyInto(it, 1000) }
    val silent = pcm.copyOf().also { "FREEFREE".toByteArray().copyInto(it, 1000) }

    val trustAll = arrayOf<TrustManager>(object : X509TrustManager {
        override fun checkClientTrusted(c: Array<X509Certificate>, a: String) {}
        override fun checkServerTrusted(c: Array<X509Certificate>, a: String) {}
        override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
    })
    val ssl = SSLContext.getInstance("TLS").apply { init(null, trustAll, null) }.socketFactory
    val states = CopyOnWriteArrayList<String>()
    var closedCalled = false
    val session = CastSession({ ssl.createSocket("127.0.0.1", port) as Socket }, object : CastSession.Listener {
        override fun onMediaStatus(state: String, idleReason: String?, positionSec: Double, durationSec: Double) {
            states.add(state + (idleReason?.let { "/$it" } ?: ""))
        }

        override fun onClosed(error: Exception?) {
            closedCalled = true
        }
    })
    session.open(5000)
    castCheck(session.transportId == "web-7", "receiver app launched (transport web-7)")

    session.load(server.publish(MediaServer.ByteSource(img, "image/jpeg"), "DSC_0001.jpg"), "image/jpeg", "BUFFERED", 4, "DSC_0001 \"ä\"")
    castCheck(session.mediaSessionId == 1, "picture loaded (media session 1)")
    // 1.8.1: pictures go out strictly one after another
    val unfetched = server.publish(MediaServer.ByteSource(img, "image/jpeg"), "never.jpg")
    castCheck(!server.awaitServed(unfetched, 300), "a picture the TV has not fetched is not reported as delivered")
    val urls = ArrayList<String>()
    for (i in 2..4) {
        val u = server.publish(MediaServer.ByteSource(img.copyOf(img.size + i), "image/jpeg"), "DSC_000$i.jpg")
        urls.add(u)
        session.load(u, "image/jpeg", "BUFFERED", 4, "DSC_000$i")
        castCheck(server.awaitServed(u, 5000), "picture $i fetched completely before the next one is sent")
        server.clearExcept(u)
    }
    castCheck(!server.awaitServed(urls[0], 50), "older pictures are withdrawn after the next one arrived")

    val fb1 = session.loadVideo(server.publish(MediaServer.ByteSource(vid, "video/mp4")), null, "video/mp4", "clip")
    castCheck(!fb1, "playable video plays without fallback")

    val fb2 = session.loadVideo(server.publish(MediaServer.ByteSource(pcm, "video/mp4")),
        server.publish(MediaServer.ByteSource(silent, "video/mp4")), "video/mp4", "pcm-clip")
    castCheck(fb2, "unplayable video falls back to the silent version")

    var threw = false
    try {
        session.loadVideo(server.publish(MediaServer.ByteSource(pcm, "video/mp4")), null, "video/mp4", "pcm-only")
    } catch (e: CastSession.CastException) {
        threw = true
    }
    castCheck(threw, "unplayable video without fallback is reported")

    val lastSession = session.mediaSessionId
    session.pause()
    Thread.sleep(400)
    castCheck(states.contains("PAUSED"), "pause reaches the TV")
    session.play()
    Thread.sleep(5600) // one heartbeat from us
    session.stop()
    Thread.sleep(400)
    server.close()

    val lines = log.readLines()
    fun load(title: String) = lines.firstOrNull { it.startsWith("LOAD $title|") }?.split('|')
    val l1 = load("DSC_0001 \"ä\"")!!
    castCheck(l1[1] == "image/jpeg" && l1[2] == "BUFFERED" && l1[3] == img.size.toString() && l1[4] == castMd5(img), "TV received the picture intact")
    castCheck(l1[5] == "206" && l1[6] == "bytes 0-99/${img.size}" && l1[7] == castMd5(img.copyOf(100)), "Range request answered with 206 and the right bytes")
    val l2 = load("clip")!!
    castCheck(l2[4] == castMd5(vid) && l2[2] == "BUFFERED", "TV received the video intact")
    castCheck(lines.count { it.startsWith("LOAD pcm-clip|") } == 2 && lines.any { it.startsWith("LOAD pcm-clip|") && it.contains(castMd5(silent)) },
        "fallback video was fetched by the TV")
    castCheck(lines.contains("PAUSE $lastSession") && lines.contains("PLAY $lastSession"), "pause/play use the current media session")
    castCheck(lines.any { it.startsWith("PONG from sender") }, "answers the TV's heartbeat")
    castCheck(lines.any { it.startsWith("PING from sender") }, "sends its own heartbeat")
    castCheck(lines.contains("STOP sess-7"), "stop closes the receiver app")
    castCheck(!closedCalled, "no spurious 'closed' callback after our own stop")
    println("CAST TESTS PASSED")
}
