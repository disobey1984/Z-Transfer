package app.ztransfer.camera

enum class Kind { JPEG, HEIF, RAW, VIDEO, OTHER }

fun kindForName(name: String): Kind = when (name.substringAfterLast('.', "").uppercase()) {
    "JPG", "JPEG" -> Kind.JPEG
    "HIF", "HEIF", "HEIC" -> Kind.HEIF
    "NEF", "NRW", "DNG" -> Kind.RAW
    "MOV", "MP4", "M4V" -> Kind.VIDEO
    else -> Kind.OTHER
}
