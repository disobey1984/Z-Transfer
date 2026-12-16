import app.ztransfer.camera.RoutePolicy
import app.ztransfer.camera.RoutePolicy.Candidate

private fun ip(s: String) = RoutePolicy.parseIpv4(s) ?: error("bad test address $s")

/** Checks the rules that keep camera traffic off mobile data (see RoutePolicy). */
fun main() {
    // Only dotted IPv4 literals are accepted: a name lookup could itself go out over mobile data.
    check(RoutePolicy.parseIpv4("192.168.1.1") != null)
    check(RoutePolicy.parseIpv4(" 10.0.0.7 ") != null)
    for (bad in listOf("kamera.local", "192.168.1", "192.168.1.256", "1.2.3.4.5", "", "a.b.c.d", "1..2.3", "1234.1.1.1", "-1.2.3.4"))
        check(RoutePolicy.parseIpv4(bad) == null) { "accepted '$bad'" }

    check(RoutePolicy.inSubnet(ip("192.168.1.1"), ip("192.168.1.37"), 24))
    check(!RoutePolicy.inSubnet(ip("192.168.2.1"), ip("192.168.1.37"), 24))
    check(RoutePolicy.inSubnet(ip("10.20.30.40"), ip("10.0.0.1"), 8))
    check(!RoutePolicy.inSubnet(ip("10.20.30.40"), ip("10.0.0.1"), 16))

    // A typical phone: mobile data, the hotspot, a VPN and a MediaTek modem interface.
    val phone = listOf(
        Candidate("rmnet_data0", ip("10.112.45.9"), 30),
        Candidate("rmnet_data1", ip("192.168.1.5"), 24), // worst case: carrier network looks like the camera's
        Candidate("wlan2", ip("192.168.43.1"), 24), // hotspot
        Candidate("lo", ip("127.0.0.1"), 8, loopback = true),
        Candidate("tun0", ip("10.111.222.1"), 24), // VPN
        Candidate("ccmni0", ip("192.168.7.10"), 24), // MediaTek mobile data
    )
    // Phone not in the camera's Wi-Fi: 192.168.1.1 must not be reached through any other interface.
    check(RoutePolicy.pickLocal(phone, ip("192.168.1.1"), emptySet()) == null) { "camera AP address routed via mobile" }
    // Camera in the phone's hotspot: found on the hotspot interface.
    check(RoutePolicy.pickLocal(phone, ip("192.168.43.57"), emptySet())?.name == "wlan2")
    // Addresses inside VPN or mobile subnets are refused.
    check(RoutePolicy.pickLocal(phone, ip("10.111.222.9"), emptySet()) == null)
    check(RoutePolicy.pickLocal(phone, ip("192.168.7.1"), emptySet()) == null)
    check(RoutePolicy.pickLocal(phone, ip("10.112.45.10"), emptySet()) == null)
    // An unusual interface name that Android reports as mobile data is refused via the excluded set.
    val odd = listOf(Candidate("xyz0", ip("192.168.60.2"), 24))
    check(RoutePolicy.pickLocal(odd, ip("192.168.60.1"), setOf("xyz0")) == null)
    check(RoutePolicy.pickLocal(odd, ip("192.168.60.1"), emptySet())?.name == "xyz0")
    // The phone's own address, /31 and /32 links and interfaces that are down never count.
    check(RoutePolicy.pickLocal(listOf(Candidate("ap0", ip("192.168.43.1"), 24)), ip("192.168.43.1"), emptySet()) == null)
    check(RoutePolicy.pickLocal(listOf(Candidate("ap0", ip("192.168.43.1"), 32)), ip("192.168.43.2"), emptySet()) == null)
    check(RoutePolicy.pickLocal(listOf(Candidate("ap0", ip("192.168.43.1"), 31)), ip("192.168.43.0"), emptySet()) == null)
    check(RoutePolicy.pickLocal(listOf(Candidate("ap0", ip("192.168.43.1"), 24, up = false)), ip("192.168.43.2"), emptySet()) == null)
    for (n in listOf("rmnet_data3", "v4-rmnet_data0", "ccmni1", "pdp0", "seth_lte0", "wwan0", "tun1", "ipsec0", "ppp0", "dummy0"))
        check(RoutePolicy.isExcludedName(n)) { "$n not excluded" }
    for (n in listOf("wlan0", "wlan1", "ap0", "swlan0", "softap0", "ap_br_wlan2", "eth0"))
        check(!RoutePolicy.isExcludedName(n)) { "$n wrongly excluded" }
    println("ROUTE TESTS PASSED")
}
