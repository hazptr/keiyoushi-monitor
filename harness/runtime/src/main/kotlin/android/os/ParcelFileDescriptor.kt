package android.os

import java.io.Closeable
import java.io.File
import java.io.FileDescriptor
import java.io.FileNotFoundException
import java.io.RandomAccessFile

/** android.os.ParcelFileDescriptor over a file opened with RandomAccessFile. [getFd] is a stand-in number, not a real fd. */
class ParcelFileDescriptor private constructor(internal val file: File, internal val raf: RandomAccessFile) : Closeable {
    private val number = nextFd++

    fun getFileDescriptor(): FileDescriptor = raf.fd

    fun getFd(): Int = number

    fun getStatSize(): Long = raf.length()

    override fun close() = raf.close()

    companion object {
        const val MODE_WORLD_READABLE = 0x00000001
        const val MODE_WORLD_WRITEABLE = 0x00000002
        const val MODE_READ_ONLY = 0x10000000
        const val MODE_WRITE_ONLY = 0x20000000
        const val MODE_READ_WRITE = 0x30000000
        const val MODE_CREATE = 0x08000000
        const val MODE_TRUNCATE = 0x04000000
        const val MODE_APPEND = 0x02000000

        private var nextFd = 100

        @JvmStatic
        fun open(file: File, mode: Int): ParcelFileDescriptor {
            if (mode and MODE_READ_WRITE == 0) throw IllegalArgumentException("Bad mode '$mode': must be MODE_READ_ONLY, MODE_WRITE_ONLY or MODE_READ_WRITE")
            if (!file.exists() && mode and MODE_CREATE == 0) throw FileNotFoundException("$file: open failed: ENOENT (No such file or directory)")
            val raf = RandomAccessFile(file, if (mode and MODE_WRITE_ONLY != 0) "rw" else "r")
            if (mode and MODE_TRUNCATE != 0) raf.setLength(0)
            if (mode and MODE_APPEND != 0) raf.seek(raf.length())
            return ParcelFileDescriptor(file, raf)
        }
    }
}
