package dev.claudio.explore.macro

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.os.BatteryManager
import dev.claudio.explore.domain.FileKind
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/** What the phone knows beyond file names: when a photo was taken, the battery. */
object Taken {
    private val exifFormat = DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss")
    private val videoFormat = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss")

    /** The EXIF date a photo was taken (local time), or a video's recording date; null if unknown. */
    fun of(path: String): Long? = runCatching {
        when (FileKind.of(path.substringAfterLast('/'))) {
            FileKind.IMAGE -> {
                val exif = ExifInterface(path)
                val text = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL) ?: exif.getAttribute(ExifInterface.TAG_DATETIME)
                text?.trim()?.takeIf { it.length >= 19 && !it.startsWith("0000") }?.let {
                    LocalDateTime.parse(it.substring(0, 19), exifFormat).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
                }
            }
            FileKind.VIDEO -> {
                val r = MediaMetadataRetriever()
                try {
                    r.setDataSource(path)
                    // e.g. 20231114T221320.000Z, in UTC; 1904/1970 mean "unknown".
                    r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE)?.takeIf { it.length >= 15 && !it.startsWith("1904") && !it.startsWith("1970") }?.let {
                        LocalDateTime.parse(it.substring(0, 15), videoFormat).toInstant(ZoneOffset.UTC).toEpochMilli()
                    }
                } finally {
                    r.release()
                }
            }
            else -> null
        }
    }.getOrNull()

    private fun batteryIntent(context: Context): Intent? =
        context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))

    fun charging(context: Context): Boolean {
        val status = batteryIntent(context)?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: return false
        return status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
    }

    fun battery(context: Context): Int =
        (context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
}
