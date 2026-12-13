package com.smoothrec.app.library

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Size
import java.io.IOException

internal object RecordingLibrary {
    data class Video(
        val uri: Uri,
        val name: String,
        val durationMs: Long,
        val width: Int,
        val height: Int,
        val mimeType: String,
        val dateAddedSeconds: Long,
    )

    @Suppress("DEPRECATION")
    fun query(context: Context): List<Video> {
        val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        } else {
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        }
        val columns = mutableListOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.DURATION,
            MediaStore.Video.Media.WIDTH,
            MediaStore.Video.Media.HEIGHT,
            MediaStore.MediaColumns.MIME_TYPE,
            MediaStore.Video.Media.DATE_ADDED,
        )
        val selection: String
        val args: Array<String>
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            columns += MediaStore.MediaColumns.RELATIVE_PATH
            columns += MediaStore.MediaColumns.IS_PENDING
            selection = "(${MediaStore.MediaColumns.RELATIVE_PATH} = ? OR " +
                "${MediaStore.MediaColumns.RELATIVE_PATH} = ?) AND " +
                "${MediaStore.MediaColumns.IS_PENDING} = 0"
            args = arrayOf(
                "${Environment.DIRECTORY_MOVIES}/$SUBDIRECTORY",
                "${Environment.DIRECTORY_MOVIES}/$SUBDIRECTORY/",
            )
        } else {
            selection = "${MediaStore.MediaColumns.DATA} LIKE ?"
            args = arrayOf("%/${Environment.DIRECTORY_MOVIES}/$SUBDIRECTORY/%")
        }
        val result = mutableListOf<Video>()
        val cursor = context.contentResolver.query(
            collection,
            columns.toTypedArray(),
            selection,
            args,
            "${MediaStore.Video.Media.DATE_ADDED} DESC",
        ) ?: throw IOException("MediaStore returned no cursor")
        cursor.use {
            val idColumn = cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
            val nameColumn = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
            val durationColumn = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)
            val widthColumn = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.WIDTH)
            val heightColumn = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.HEIGHT)
            val mimeColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE)
            val dateColumn = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_ADDED)
            while (cursor.moveToNext()) {
                val id = cursor.getLong(idColumn)
                result += Video(
                    uri = ContentUris.withAppendedId(collection, id),
                    name = cursor.getString(nameColumn) ?: "SmoothRec.mp4",
                    durationMs = cursor.getLong(durationColumn).coerceAtLeast(0L),
                    width = cursor.getInt(widthColumn).coerceAtLeast(0),
                    height = cursor.getInt(heightColumn).coerceAtLeast(0),
                    mimeType = cursor.getString(mimeColumn) ?: "video/*",
                    dateAddedSeconds = cursor.getLong(dateColumn).coerceAtLeast(0L),
                )
            }
        }
        return result
    }

    fun thumbnail(context: Context, uri: Uri): Bitmap? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return context.contentResolver.loadThumbnail(uri, Size(240, 160), null)
        }
        return MediaMetadataRetriever().run {
            try {
                setDataSource(context, uri)
                getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            } finally {
                release()
            }
        }
    }

    fun delete(context: Context, video: Video): Boolean =
        context.contentResolver.delete(video.uri, null, null) > 0

    private const val SUBDIRECTORY = "SmoothRec"
}
