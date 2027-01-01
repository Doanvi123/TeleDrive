package com.drdisagree.teledrive.core.crypto

import java.io.EOFException
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Future
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Layout: MAGIC(4) VERSION(1) SALT(8), then length(4, top bit marks the last) and sealed bytes per
 * chunk; index and last flag are bound as AAD, so chunks cannot be dropped or reordered.
 */
class StreamCrypto {

    private val secureRandom = SecureRandom()

    fun encryptStream(key: ByteArray, input: InputStream, output: OutputStream) {
        val salt = ByteArray(SALT_LENGTH).also(secureRandom::nextBytes)
        val fileHeader = ByteArray(MAGIC.size + 1 + SALT_LENGTH)
        System.arraycopy(MAGIC, 0, fileHeader, 0, MAGIC.size)
        fileHeader[MAGIC.size] = VERSION.toByte()
        System.arraycopy(salt, 0, fileHeader, MAGIC.size + 1, SALT_LENGTH)
        output.write(fileHeader)

        val secretKey = SecretKeySpec(key, "AES")
        val firstPlain = ByteArray(CHUNK_SIZE)
        val firstSize = readFully(input, firstPlain)

        if (firstSize < CHUNK_SIZE) {
            writeSingleFinalChunk(secretKey, salt, firstPlain, firstSize, output)
            output.flush()
            return
        }

        val secondPlain = ByteArray(CHUNK_SIZE)
        val secondSize = readFully(input, secondPlain)
        if (secondSize <= 0) {
            writeSingleFinalChunk(secretKey, salt, firstPlain, firstSize, output)
            output.flush()
            return
        }

        val workers = parallelWorkers()
        if (workers <= 1) {
            encryptSequential(
                secretKey = secretKey,
                salt = salt,
                firstPlain = firstPlain,
                firstSize = firstSize,
                secondPlain = secondPlain,
                secondSize = secondSize,
                input = input,
                output = output
            )
            return
        }

        encryptParallel(
            secretKey = secretKey,
            salt = salt,
            firstPlain = firstPlain,
            firstSize = firstSize,
            secondPlain = secondPlain,
            secondSize = secondSize,
            workers = workers,
            input = input,
            output = output
        )
    }

    private fun writeSingleFinalChunk(
        secretKey: SecretKeySpec,
        salt: ByteArray,
        plain: ByteArray,
        plainSize: Int,
        output: OutputStream
    ) {
        val safeSize = plainSize.coerceAtLeast(0)
        val slot = ChunkSlot(
            plain = plain,
            sealed = ByteArray(LENGTH_BYTES + safeSize + TAG_BYTES)
        )
        sealIntoSlot(
            secretKey = secretKey,
            salt = salt,
            chunkIndex = 0,
            slot = slot,
            plainSize = safeSize,
            isFinal = true,
            scratch = CipherScratch()
        )
        output.write(slot.sealed, 0, slot.sealedSize)
    }

    private fun encryptSequential(
        secretKey: SecretKeySpec,
        salt: ByteArray,
        firstPlain: ByteArray,
        firstSize: Int,
        secondPlain: ByteArray,
        secondSize: Int,
        input: InputStream,
        output: OutputStream
    ) {
        val scratch = CipherScratch()
        val sealed = ByteArray(LENGTH_BYTES + CHUNK_SIZE + TAG_BYTES)
        var current = ChunkSlot(firstPlain, sealed)
        var next = ChunkSlot(secondPlain, sealed)
        var currentSize = firstSize
        var nextSize = secondSize
        var chunkIndex = 0

        while (true) {
            if (Thread.currentThread().isInterrupted) {
                throw InterruptedIOException("Encryption interrupted")
            }
            val isFinal = nextSize <= 0
            sealIntoSlot(secretKey, salt, chunkIndex, current, currentSize, isFinal, scratch)
            output.write(current.sealed, 0, current.sealedSize)
            if (isFinal) break

            val swap = current
            current = next
            next = swap
            currentSize = nextSize
            chunkIndex++
            nextSize = if (currentSize < CHUNK_SIZE) 0 else readFully(input, next.plain)
        }
        output.flush()
    }

    private fun encryptParallel(
        secretKey: SecretKeySpec,
        salt: ByteArray,
        firstPlain: ByteArray,
        firstSize: Int,
        secondPlain: ByteArray,
        secondSize: Int,
        workers: Int,
        input: InputStream,
        output: OutputStream
    ) {
        val pending = ArrayDeque<Future<ChunkSlot>>(workers)
        val freeSlots = ArrayDeque<ChunkSlot>(workers)
        repeat(workers) { freeSlots.addLast(ChunkSlot()) }

        var current = ChunkSlot(firstPlain)
        var next = ChunkSlot(secondPlain)
        var currentSize = firstSize
        var nextSize = secondSize
        var chunkIndex = 0

        try {
            while (true) {
                if (Thread.currentThread().isInterrupted) {
                    throw InterruptedIOException("Encryption interrupted")
                }

                val isFinal = nextSize <= 0
                val slotToSeal = current
                val sizeToSeal = currentSize
                val indexToSeal = chunkIndex
                pending.addLast(
                    cryptoExecutor.submit(Callable {
                        sealIntoSlot(
                            secretKey = secretKey,
                            salt = salt,
                            chunkIndex = indexToSeal,
                            slot = slotToSeal,
                            plainSize = sizeToSeal,
                            isFinal = isFinal,
                            scratch = workerScratchLocal.get()!!
                        )
                        slotToSeal
                    })
                )
                if (isFinal) break

                current = next
                currentSize = nextSize
                chunkIndex++

                next = if (pending.size >= workers || freeSlots.isEmpty()) {
                    val finished = awaitSlot(pending.removeFirst())
                    output.write(finished.sealed, 0, finished.sealedSize)
                    finished
                } else {
                    freeSlots.removeFirst()
                }
                nextSize = if (currentSize < CHUNK_SIZE) 0 else readFully(input, next.plain)
            }

            while (pending.isNotEmpty()) {
                val finished = awaitSlot(pending.removeFirst())
                output.write(finished.sealed, 0, finished.sealedSize)
            }
        } finally {
            while (pending.isNotEmpty()) {
                pending.removeFirst().cancel(true)
            }
        }
        output.flush()
    }

    private fun awaitSlot(future: Future<ChunkSlot>): ChunkSlot = try {
        future.get()
    } catch (e: ExecutionException) {
        throw e.cause ?: e
    } catch (e: InterruptedException) {
        Thread.currentThread().interrupt()
        throw InterruptedIOException("Encryption interrupted").apply { initCause(e) }
    }

    private fun sealIntoSlot(
        secretKey: SecretKeySpec,
        salt: ByteArray,
        chunkIndex: Int,
        slot: ChunkSlot,
        plainSize: Int,
        isFinal: Boolean,
        scratch: CipherScratch
    ) {
        fillNonce(scratch.nonce, salt, chunkIndex)
        fillAad(scratch.aad, chunkIndex, isFinal)

        val cipher = scratch.cipher
        cipher.init(
            Cipher.ENCRYPT_MODE,
            secretKey,
            GCMParameterSpec(TAG_BITS, scratch.nonce)
        )
        cipher.updateAAD(scratch.aad)

        val safeSize = plainSize.coerceAtLeast(0)
        val sealedLength = if (safeSize == 0) {
            val tag = cipher.doFinal()
            System.arraycopy(tag, 0, slot.sealed, LENGTH_BYTES, tag.size)
            tag.size
        } else {
            cipher.doFinal(slot.plain, 0, safeSize, slot.sealed, LENGTH_BYTES)
        }

        val header = if (isFinal) sealedLength or FINAL_FLAG else sealedLength
        putIntBE(slot.sealed, 0, header)
        slot.sealedSize = LENGTH_BYTES + sealedLength
    }

    fun decryptStream(key: ByteArray, input: InputStream, output: OutputStream) {
        val header = ByteArray(MAGIC.size + 1 + SALT_LENGTH)
        if (readFully(input, header) != header.size) throw EOFException("Truncated header")
        for (i in MAGIC.indices) {
            if (header[i] != MAGIC[i]) throw IllegalArgumentException("Not an encrypted file")
        }
        if (header[MAGIC.size] != VERSION.toByte()) {
            throw IllegalArgumentException("Unsupported encryption version")
        }
        val salt = header.copyOfRange(MAGIC.size + 1, header.size)

        val secretKey = SecretKeySpec(key, "AES")
        val scratch = CipherScratch()
        val lengthBytes = ByteArray(LENGTH_BYTES)
        val sealedBuf = ByteArray(CHUNK_SIZE + TAG_BYTES)
        val plainBuf = ByteArray(CHUNK_SIZE + TAG_BYTES)
        var chunkIndex = 0
        var sawFinalChunk = false
        while (!sawFinalChunk) {
            val lengthRead = readFully(input, lengthBytes)
            if (lengthRead == 0) throw EOFException("Encrypted stream is truncated")
            if (lengthRead != LENGTH_BYTES) throw EOFException("Truncated chunk length")

            val marker = getIntBE(lengthBytes, 0)
            val isFinal = marker and FINAL_FLAG != 0
            val sealedLength = marker and FINAL_FLAG.inv()
            if (sealedLength < TAG_BYTES || sealedLength > CHUNK_SIZE + TAG_BYTES) {
                throw IllegalArgumentException("Invalid chunk length")
            }

            if (readFully(input, sealedBuf, sealedLength) != sealedLength) {
                throw EOFException("Truncated chunk")
            }

            fillNonce(scratch.nonce, salt, chunkIndex)
            fillAad(scratch.aad, chunkIndex, isFinal)

            val cipher = scratch.cipher
            cipher.init(
                Cipher.DECRYPT_MODE,
                secretKey,
                GCMParameterSpec(TAG_BITS, scratch.nonce)
            )
            cipher.updateAAD(scratch.aad)
            val plainLength = cipher.doFinal(sealedBuf, 0, sealedLength, plainBuf, 0)
            if (plainLength > 0) {
                output.write(plainBuf, 0, plainLength)
            }
            sawFinalChunk = isFinal
            chunkIndex++
        }

        if (input.read() != -1) throw IllegalArgumentException("Data after the final chunk")
        output.flush()
    }

    /**
     * Fixed-size frames let a seek locate the sealed bytes for any plaintext offset by arithmetic.
     */
    fun headerSize(): Int = MAGIC.size + 1 + SALT_LENGTH

    fun frameIndexOf(plainOffset: Long): Int = (plainOffset / CHUNK_SIZE).toInt()

    fun frameStart(frameIndex: Int): Long =
        headerSize() + frameIndex.toLong() * (LENGTH_BYTES + CHUNK_SIZE + TAG_BYTES)

    fun frameStoredSize(plainLength: Int): Int = LENGTH_BYTES + plainLength + TAG_BYTES

    fun storedSize(plainSize: Long): Long {
        if (plainSize <= 0) return headerSize().toLong() + frameStoredSize(0)

        val whole = plainSize / CHUNK_SIZE
        val remainder = (plainSize % CHUNK_SIZE).toInt()
        var total = headerSize().toLong() + whole * frameStoredSize(CHUNK_SIZE)
        if (remainder > 0) total += frameStoredSize(remainder)
        return total
    }

    fun saltOf(header: ByteArray): ByteArray {
        require(header.size >= headerSize()) { "Header too short" }
        for (i in MAGIC.indices) {
            if (header[i] != MAGIC[i]) throw IllegalArgumentException("Not an encrypted file")
        }
        if (header[MAGIC.size] != VERSION.toByte()) {
            throw IllegalArgumentException("Unsupported encryption version")
        }

        return header.copyOfRange(MAGIC.size + 1, headerSize())
    }

    fun decryptFrame(
        key: ByteArray,
        salt: ByteArray,
        frameIndex: Int,
        frame: ByteArray
    ): ByteArray {
        require(frame.size > LENGTH_BYTES) { "Frame too short" }
        val marker = getIntBE(frame, 0)
        val isFinal = marker and FINAL_FLAG != 0
        val sealedLength = marker and FINAL_FLAG.inv()
        if (sealedLength < TAG_BYTES || sealedLength > CHUNK_SIZE + TAG_BYTES) {
            throw IllegalArgumentException("Invalid frame length")
        }
        if (frame.size < LENGTH_BYTES + sealedLength) throw EOFException("Truncated frame")

        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(
            Cipher.DECRYPT_MODE,
            SecretKeySpec(key, "AES"),
            GCMParameterSpec(TAG_BITS, nonceFor(salt, frameIndex))
        )
        cipher.updateAAD(aadFor(frameIndex, isFinal))
        return cipher.doFinal(frame, LENGTH_BYTES, sealedLength)
    }

    fun encryptBytes(key: ByteArray, plaintext: ByteArray): ByteArray {
        val nonce = ByteArray(NONCE_LENGTH).also(secureRandom::nextBytes)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(
            Cipher.ENCRYPT_MODE,
            SecretKeySpec(key, "AES"),
            GCMParameterSpec(TAG_BITS, nonce)
        )
        return nonce + cipher.doFinal(plaintext)
    }

    fun decryptBytes(key: ByteArray, blob: ByteArray): ByteArray {
        require(blob.size > NONCE_LENGTH + TAG_BYTES) { "Blob too short" }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(
            Cipher.DECRYPT_MODE,
            SecretKeySpec(key, "AES"),
            GCMParameterSpec(TAG_BITS, blob, 0, NONCE_LENGTH)
        )
        return cipher.doFinal(blob, NONCE_LENGTH, blob.size - NONCE_LENGTH)
    }

    private fun parallelWorkers(): Int =
        Runtime.getRuntime().availableProcessors().coerceIn(1, MAX_PARALLEL_WORKERS)

    private fun fillNonce(dst: ByteArray, salt: ByteArray, chunkIndex: Int) {
        System.arraycopy(salt, 0, dst, 0, SALT_LENGTH)
        putIntBE(dst, SALT_LENGTH, chunkIndex)
    }

    private fun fillAad(dst: ByteArray, chunkIndex: Int, isFinal: Boolean) {
        putIntBE(dst, 0, VERSION)
        putIntBE(dst, 4, chunkIndex)
        dst[8] = if (isFinal) 1 else 0
    }

    private fun putIntBE(dst: ByteArray, offset: Int, value: Int) {
        dst[offset] = (value ushr 24).toByte()
        dst[offset + 1] = (value ushr 16).toByte()
        dst[offset + 2] = (value ushr 8).toByte()
        dst[offset + 3] = value.toByte()
    }

    private fun getIntBE(src: ByteArray, offset: Int): Int =
        ((src[offset].toInt() and 0xFF) shl 24) or
            ((src[offset + 1].toInt() and 0xFF) shl 16) or
            ((src[offset + 2].toInt() and 0xFF) shl 8) or
            (src[offset + 3].toInt() and 0xFF)

    private fun nonceFor(salt: ByteArray, chunkIndex: Int): ByteArray =
        ByteBuffer.allocate(NONCE_LENGTH).put(salt).putInt(chunkIndex).array()

    private fun aadFor(chunkIndex: Int, isFinal: Boolean): ByteArray = ByteBuffer.allocate(AAD_LENGTH)
        .putInt(VERSION)
        .putInt(chunkIndex)
        .put(if (isFinal) 1 else 0)
        .array()

    private fun readFully(input: InputStream, buffer: ByteArray, length: Int = buffer.size): Int {
        var offset = 0
        while (offset < length) {
            val read = input.read(buffer, offset, length - offset)
            if (read == -1) break
            offset += read
        }

        return offset
    }

    private class ChunkSlot(
        val plain: ByteArray = ByteArray(CHUNK_SIZE),
        val sealed: ByteArray = ByteArray(LENGTH_BYTES + CHUNK_SIZE + TAG_BYTES)
    ) {
        var sealedSize: Int = 0
    }

    private class CipherScratch {
        val cipher: Cipher = Cipher.getInstance(TRANSFORMATION)
        val nonce: ByteArray = ByteArray(NONCE_LENGTH)
        val aad: ByteArray = ByteArray(AAD_LENGTH)
    }

    companion object {
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private val MAGIC = byteArrayOf(0x54, 0x44, 0x45, 0x31) // "TDE1"
        private const val VERSION = 1
        private const val FINAL_FLAG = 1 shl 31
        const val CHUNK_SIZE = 1024 * 1024
        const val IO_BUFFER_SIZE = 256 * 1024
        private const val LENGTH_BYTES = 4
        private const val SALT_LENGTH = 8
        private const val NONCE_LENGTH = 12
        private const val AAD_LENGTH = 9
        private const val TAG_BITS = 128
        private const val TAG_BYTES = 16
        internal const val MAX_PARALLEL_WORKERS = 8
        private const val WORKER_KEEP_ALIVE_SECONDS = 30L

        private val workerCounter = AtomicInteger(1)
        private val cryptoExecutor: ThreadPoolExecutor = ThreadPoolExecutor(
            MAX_PARALLEL_WORKERS,
            MAX_PARALLEL_WORKERS,
            WORKER_KEEP_ALIVE_SECONDS,
            TimeUnit.SECONDS,
            LinkedBlockingQueue(),
            ThreadFactory { runnable ->
                Thread(runnable, "teledrive-crypto-${workerCounter.getAndIncrement()}").apply {
                    isDaemon = true
                }
            }
        ).apply {
            allowCoreThreadTimeOut(true)
        }

        private val workerScratchLocal = object : ThreadLocal<CipherScratch>() {
            override fun initialValue(): CipherScratch = CipherScratch()
        }
    }
}
