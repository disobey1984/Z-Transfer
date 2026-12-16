import app.ztransfer.camera.CameraNames

/** Display and folder names for the connected camera (folder = DCIM sub-folder). */
fun main() {
    fun chk(maker: String, model: String, display: String, folder: String) {
        val d = CameraNames.display(maker, model)
        val f = CameraNames.folder(maker, model)
        check(d == display && f == folder) { "'$maker' + '$model' -> display '$d', folder '$f'" }
    }
    // The Z50 II must keep the folder every version before 1.5 used.
    chk("Nikon Corporation", "Z50_2", "Nikon Z50 II", "Nikon Z50II")
    chk("Nikon Corporation", "Z 50_2", "Nikon Z50 II", "Nikon Z50II")
    check(CameraNames.folder("Nikon Corporation", "Z50_2") == CameraNames.LEGACY_FOLDER)
    chk("Nikon Corporation", "Z 6_3", "Nikon Z6 III", "Nikon Z6III")
    chk("Nikon Corporation", "Z 5_2", "Nikon Z5 II", "Nikon Z5II")
    chk("Nikon Corporation", "Z 8", "Nikon Z8", "Nikon Z8")
    chk("Nikon Corporation", "Z f", "Nikon Zf", "Nikon Zf")
    chk("Nikon Corporation", "Z fc", "Nikon Zfc", "Nikon Zfc")
    chk("Nikon Corporation", "Z50", "Nikon Z50", "Nikon Z50")
    chk("NIKON", "NIKON Z 30", "Nikon Z30", "Nikon Z30")
    chk("", "", "", CameraNames.FALLBACK_FOLDER)
    // Nothing that breaks a path or acts as a wildcard in MediaStore queries.
    val odd = CameraNames.folder("Nikon Corporation", "Z%9_/..\\:*?")
    check(odd.none { it in "%_/\\:*?" } && !odd.startsWith(".")) { "unsafe folder '$odd'" }
    println("NAME TESTS PASSED")
}
