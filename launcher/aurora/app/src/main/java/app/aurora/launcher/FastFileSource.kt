package app.aurora.launcher

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import java.io.File
import java.io.RandomAccessFile

/**
 * Reads files in 512 KB blocks and hands the player small pieces from memory.
 *
 * The player parses a file a few bytes at a time. On the TV every read of the SSD goes through Android's
 * storage layer, so the ~1 MB index at the end of a long 4K MKV took tens of thousands of trips and
 * about 12 seconds before playback could start. Reading in blocks makes that a fraction of a second.
 */
@OptIn(UnstableApi::class)
class FastFileSource : BaseDataSource(false) {
    private var file: RandomAccessFile? = null
    private var uri: Uri? = null
    private val buf = ByteArray(512 * 1024)
    private var bufPos = 0
    private var bufLen = 0
    private var remaining = 0L
    private var opened = false

    override fun open(dataSpec: DataSpec): Long {
        uri = dataSpec.uri
        transferInitializing(dataSpec)
        val f = try { RandomAccessFile(File(dataSpec.uri.path ?: ""), "r") } catch (e: Exception) {
            throw DataSourceException(e, PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND)
        }
        file = f
        val size = f.length()
        if (dataSpec.position > size) throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
        f.seek(dataSpec.position)
        remaining = if (dataSpec.length != C.LENGTH_UNSET.toLong()) dataSpec.length else size - dataSpec.position
        bufPos = 0
        bufLen = 0
        opened = true
        transferStarted(dataSpec)
        return remaining
    }

    override fun read(target: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        val f = file ?: return C.RESULT_END_OF_INPUT
        if (bufPos == bufLen) {
            if (length >= buf.size) {   // big reads (video frames) go straight through
                val n = f.read(target, offset, minOf(length.toLong(), remaining).toInt())
                if (n <= 0) return C.RESULT_END_OF_INPUT
                remaining -= n
                bytesTransferred(n)
                return n
            }
            val n = f.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
            if (n <= 0) return C.RESULT_END_OF_INPUT
            bufPos = 0
            bufLen = n
        }
        val n = minOf(length, bufLen - bufPos)
        System.arraycopy(buf, bufPos, target, offset, n)
        bufPos += n
        remaining -= n
        bytesTransferred(n)
        return n
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        uri = null
        try { file?.close() } finally {
            file = null
            if (opened) { opened = false; transferEnded() }
        }
    }
}
