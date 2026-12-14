package dev.claudio.explore.domain

/** What a file is, for its icon, its color and the Stats breakdown. */
enum class FileKind(val group: StatGroup) {
    IMAGE(StatGroup.IMAGES),
    VIDEO(StatGroup.VIDEOS),
    AUDIO(StatGroup.AUDIO),
    PDF(StatGroup.DOCS),
    DOC(StatGroup.DOCS),
    SHEET(StatGroup.DOCS),
    SLIDES(StatGroup.DOCS),
    TEXT(StatGroup.DOCS),
    CODE(StatGroup.DOCS),
    EBOOK(StatGroup.DOCS),
    ARCHIVE(StatGroup.ARCHIVES),
    // Installers count as other files: installed apps live in the system's share.
    APK(StatGroup.OTHER),
    FONT(StatGroup.OTHER),
    CONTACT(StatGroup.OTHER),
    CALENDAR(StatGroup.OTHER),
    TORRENT(StatGroup.OTHER),
    UNKNOWN(StatGroup.OTHER);

    val hasThumbnail get() = this == IMAGE || this == VIDEO

    companion object {
        private val byExt: Map<String, FileKind> = buildMap {
            fun put(kind: FileKind, vararg exts: String) = exts.forEach { put(it, kind) }
            put(IMAGE, "jpg", "jpeg", "png", "gif", "webp", "heic", "heif", "bmp", "avif", "dng", "raw", "svg", "tif", "tiff")
            put(VIDEO, "mp4", "mkv", "mov", "webm", "avi", "3gp", "m4v", "ts", "wmv", "flv")
            put(AUDIO, "mp3", "m4a", "aac", "flac", "wav", "ogg", "opus", "amr", "wma", "mid", "midi")
            put(PDF, "pdf")
            put(DOC, "doc", "docx", "odt", "rtf", "pages")
            put(SHEET, "xls", "xlsx", "ods", "csv", "tsv", "numbers")
            put(SLIDES, "ppt", "pptx", "odp", "key")
            put(TEXT, "txt", "md", "log", "nfo", "srt", "ini", "cfg", "conf")
            put(CODE, "kt", "java", "py", "js", "ts", "c", "cpp", "h", "rs", "go", "sh", "html", "css", "json", "xml", "yml", "yaml", "toml", "gradle", "sql")
            put(EBOOK, "epub", "mobi", "azw", "azw3", "fb2", "cbz", "cbr")
            put(ARCHIVE, "zip", "rar", "7z", "tar", "gz", "tgz", "bz2", "xz", "zst")
            put(APK, "apk", "apks", "xapk", "apkm", "aab")
            put(FONT, "ttf", "otf", "woff", "woff2")
            put(CONTACT, "vcf")
            put(CALENDAR, "ics")
            put(TORRENT, "torrent")
        }

        fun of(name: String): FileKind = byExt[Names.extension(name)] ?: UNKNOWN

        /**
         * Plain-text formats: the ones a new file can be made as, the built-in viewer will
         * show, and search reads inside.
         */
        val WRITABLE: List<String> = listOf(
            "txt", "md", "csv", "json", "log", "tsv", "xml", "yaml", "yml", "toml", "ini", "cfg", "conf", "srt", "nfo",
            "html", "css", "js", "ts", "kt", "java", "py", "c", "cpp", "h", "rs", "go", "sh", "sql", "gradle",
        )
    }
}

/** The slices of a disk in Stats. */
enum class StatGroup(val label: String) {
    IMAGES("images"),
    VIDEOS("videos"),
    AUDIO("audio"),
    DOCS("docs"),
    ARCHIVES("archives"),
    OTHER("other"),
}
