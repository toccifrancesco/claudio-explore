package dev.claudio.explore.domain

/** What settings do when an action touches something protected. */
enum class ProtectionMode(val label: String) { BLOCK("block"), WARN("warn"), OFF("off") }

/** Why an item must not be moved, renamed or trashed. */
data class Guard(val rel: String, val reason: String)

/**
 * The folders and files whose move or deletion breaks something: Android's own folders,
 * apps' folders, the standard folders apps write into, and apps' chat databases/backups.
 * Everything else, including whatever goes in or out of Download, Pictures, Documents… and
 * the media files inside apps' folders, is free.
 */
object Protection {
    const val TRASH_DIR = ".Trash-explore"
    const val VAULT_DIR = ".vault"

    /** Top-level folders Android creates on every volume and apps write into. */
    val standardFolders = setOf(
        "alarms", "android", "audiobooks", "dcim", "documents", "download", "movies", "music",
        "notifications", "pictures", "podcasts", "recordings", "ringtones",
    )

    private val systemRootFolders = setOf(".android_secure", "lost.dir", TRASH_DIR.lowercase(), VAULT_DIR.lowercase())

    /** Folders whose contents apps need where they are (relative, lowercase). */
    private val protectedContents = listOf(
        "android/data",
        "android/obb",
        "android/media/com.whatsapp/whatsapp/databases",
        "android/media/com.whatsapp/whatsapp/backups",
        "android/media/com.whatsapp.w4b/whatsapp business/databases",
        "android/media/com.whatsapp.w4b/whatsapp business/backups",
        "dcim/.thumbnails",
        TRASH_DIR.lowercase(),
        VAULT_DIR.lowercase(),
    )

    /**
     * Why the item at [rel] on a volume of [kind] can't be moved, renamed or trashed, or
     * null if it's free. USB drives have no Android folders, so only their root is guarded.
     */
    fun check(kind: VolumeKind, rel: String, isDir: Boolean): Guard? {
        if (rel.isEmpty()) return Guard(rel, "the root of the drive")
        if (kind == VolumeKind.USB) return null
        val key = Rel.key(rel)
        val parts = key.split('/')

        protectedContents.firstOrNull { key.startsWith("$it/") }?.let {
            return Guard(rel, "inside ${it.substringAfterLast('/')}: the app needs it there")
        }
        if (parts.size == 1) {
            if (parts[0] in standardFolders) return Guard(rel, "a standard Android folder")
            if (parts[0] in systemRootFolders) return Guard(rel, "a system folder")
        }
        if (parts[0] == "android") {
            if (parts.size == 2) return Guard(rel, "an Android system folder")
            // Android/media/<package> and the folders inside it belong to that app.
            if (parts[1] == "media" && (parts.size == 3 || isDir)) {
                return Guard(rel, "a folder of the app ${Rel.segments(rel).getOrElse(2) { "" }}")
            }
        }
        if (key in protectedContents) return Guard(rel, "an app's data folder")
        return null
    }
}
