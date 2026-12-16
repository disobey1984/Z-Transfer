package app.ztransfer.ptp

import java.io.IOException
import javax.net.SocketFactory

/**
 * Opens a PTP/IP session with a Nikon camera, including the one-time pairing that Nikon requires
 * in the "Connect to computer" mode ("Verbinden mit dem Computer"):
 *  1. Init + OpenSession, then (as the very first operation) 0x952B -> pairing code
 *  2. user compares/enters the code shown on the camera
 *  3. 0x935A(0x2001), user confirms on the camera, camera sends DeviceInfoChanged and resets the link
 *  4. reconnect with the same GUID
 */
class CameraLink(
    private val guid: ByteArray,
    private val friendlyName: String,
    private val callbacks: Callbacks,
) {
    class Endpoint(val socketFactory: SocketFactory, val host: String, val port: Int)

    /** Progress steps reported to the UI (which turns them into text in the user's language). */
    enum class Step { CONNECTING, PREPARING_PAIRING, CONFIRM_ON_CAMERA, PAIRED_RESTARTING, RECONNECTING }

    interface Callbacks {
        /** [attempt] is only used for [Step.RECONNECTING]. */
        fun status(step: Step, attempt: Int)
        /** Returns the endpoint to use for the next attempt (may re-acquire the Wi-Fi network). */
        fun endpoint(): Endpoint
        fun isPaired(cameraKey: String): Boolean
        fun setPaired(cameraKey: String, paired: Boolean)
        /** Blocks until the user has entered the code shown on the camera. Return false to cancel. */
        fun confirmPairingCode(expected: String): Boolean
        fun isCancelled(): Boolean
    }

    private fun connectOnce(): PtpCamera {
        val ep = callbacks.endpoint()
        val t = PtpIpTransport(ep.socketFactory, ep.host, ep.port, guid, friendlyName)
        t.connect()
        val cam = PtpCamera(t)
        try {
            cam.openSession()
        } catch (e: Exception) {
            cam.abort()
            throw e
        }
        return cam
    }

    /**
     * @param forcePairing run the pairing even if we believe we are already paired
     *        (used after the camera answered "access denied").
     */
    fun open(forcePairing: Boolean): PtpCamera {
        callbacks.status(Step.CONNECTING, 0)
        val cam = connectOnce()
        val key = cam.cameraKey
        if (!forcePairing && callbacks.isPaired(key)) return cam

        callbacks.status(Step.PREPARING_PAIRING, 0)
        val code: String? = try {
            cam.nikonGetPairingCode()
        } catch (e: PtpException) {
            null // no pairing offered in this mode (or already paired)
        }
        if (code == null) {
            if (cam.isConnected) {
                callbacks.setPaired(key, true)
                return cam
            }
            // The camera dropped the link after the refused request: reconnect normally.
            return reconnectLoop(30_000)
        }

        val ok = try {
            callbacks.confirmPairingCode(code)
        } catch (e: Exception) {
            cam.abort()
            throw e
        }
        if (!ok || callbacks.isCancelled()) {
            cam.abort() // disconnecting before 0x935A cancels the pairing on the camera
            throw CancelledException()
        }
        cam.transport.eventQueue.clear()
        cam.nikonConfirmPairing()
        callbacks.status(Step.CONFIRM_ON_CAMERA, 0)
        cam.transport.waitForEvent(Ptp.EC_DEVICE_INFO_CHANGED, 180_000) { callbacks.isCancelled() }
        cam.abort() // no CloseSession: the camera resets the connection itself
        callbacks.setPaired(key, true)
        callbacks.status(Step.PAIRED_RESTARTING, 0)
        sleepChecked(2500)
        return reconnectLoop(120_000)
    }

    /** Opens a new session with an already paired camera (used to resume after a dropped link). */
    fun reopen(): PtpCamera = connectOnce()

    private fun reconnectLoop(timeoutMs: Long): PtpCamera {
        val deadline = System.currentTimeMillis() + timeoutMs
        var last: Exception? = null
        var attempt = 0
        while (System.currentTimeMillis() < deadline) {
            if (callbacks.isCancelled()) throw CancelledException()
            attempt++
            try {
                callbacks.status(Step.RECONNECTING, attempt)
                return connectOnce()
            } catch (e: PtpInitFailException) {
                last = e
            } catch (e: IOException) {
                last = e
            }
            sleepChecked(2000)
        }
        throw PairingReconnectException(last)
    }

    private fun sleepChecked(ms: Long) {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) {
            if (callbacks.isCancelled()) throw CancelledException()
            try {
                Thread.sleep(100)
            } catch (e: InterruptedException) {
                throw CancelledException()
            }
        }
    }
}

/** The camera did not come back after pairing (it restarts its Wi-Fi in between). */
class PairingReconnectException(cause: Exception?) :
    IOException("Camera not reachable again after pairing: ${cause?.message ?: ""}", cause)
