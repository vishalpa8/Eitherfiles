package app.aetherfiles.share

/** Recognises the formats the built-in viewers show from a file's first bytes, for files sent without a usable name. */
internal object FileSignatures {
    /** Enough to reach the tar "ustar" mark at offset 257. */
    const val HEADER_BYTES = 262

    fun extensionOf(header: ByteArray): String? = when {
        header.startsWith(0x50, 0x4B, 0x03, 0x04) || header.startsWith(0x50, 0x4B, 0x05, 0x06) -> "zip"
        header.startsWith(0x37, 0x7A, 0xBC, 0xAF, 0x27, 0x1C) -> "7z"
        header.startsWith(0x1F, 0x8B) -> "gz"
        header.startsWith(0x42, 0x5A, 0x68) -> "bz2"
        header.startsWith(0xFD, 0x37, 0x7A, 0x58, 0x5A, 0x00) -> "xz"
        header.startsWith(0x28, 0xB5, 0x2F, 0xFD) -> "zst"
        header.startsWith(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07) -> "rar"
        header.size >= 262 && header.copyOfRange(257, 262).contentEquals("ustar".toByteArray(Charsets.US_ASCII)) -> "tar"
        header.startsWith(0x25, 0x50, 0x44, 0x46, 0x2D) -> "pdf"
        header.startsWith(0xFF, 0xD8, 0xFF) -> "jpg"
        header.startsWith(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) -> "png"
        header.startsWith(0x47, 0x49, 0x46, 0x38) -> "gif"
        header.startsWith(0x42, 0x4D) && header.size >= 14 -> "bmp"
        header.size >= 12 && header.startsWith(0x52, 0x49, 0x46, 0x46) &&
            header.copyOfRange(8, 12).contentEquals("WEBP".toByteArray(Charsets.US_ASCII)) -> "webp"
        header.size >= 12 && header.startsWith(0x52, 0x49, 0x46, 0x46) &&
            header.copyOfRange(8, 12).contentEquals("WAVE".toByteArray(Charsets.US_ASCII)) -> "wav"
        header.size >= 12 && header.copyOfRange(4, 8).contentEquals("ftyp".toByteArray(Charsets.US_ASCII)) ->
            if (header.copyOfRange(8, 12).contentEquals("M4A ".toByteArray(Charsets.US_ASCII))) "m4a" else "mp4"
        header.startsWith(0x1A, 0x45, 0xDF, 0xA3) -> "mkv"
        header.startsWith(0x4F, 0x67, 0x67, 0x53) -> "ogg"
        header.startsWith(0x66, 0x4C, 0x61, 0x43) -> "flac"
        header.startsWith(0x49, 0x44, 0x33) -> "mp3"
        header.size >= 2 && header[0] == 0xFF.toByte() && (header[1].toInt() and 0xF6) == 0xF0 -> "aac"
        header.size >= 2 && header[0] == 0xFF.toByte() && (header[1].toInt() and 0xE0) == 0xE0 -> "mp3"
        else -> null
    }

    private fun ByteArray.startsWith(vararg bytes: Int): Boolean =
        size >= bytes.size && bytes.indices.all { this[it] == bytes[it].toByte() }
}
