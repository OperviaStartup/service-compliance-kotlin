package com.opervia.example.serviceCompliance.features.operations.data

import android.graphics.BitmapFactory
import com.opervia.example.serviceCompliance.features.operations.domain.model.CapturedPhoto
import com.opervia.example.serviceCompliance.features.operations.domain.model.MAX_PHOTO_BYTES
import com.opervia.example.serviceCompliance.features.operations.domain.model.OperationsFailure
import com.opervia.example.serviceCompliance.features.operations.domain.model.OperationsFailureKind
import com.opervia.example.serviceCompliance.features.operations.domain.repository.CorrectiveEvidenceFiles
import java.io.File
import java.io.IOException
import java.time.Instant
import java.util.UUID

/** Archivos privados dentro de `field-photos`, compartidos con el FileProvider ya configurado. */
internal class LocalCorrectiveEvidenceFiles(
    private val root: File,
    private val dimensions: (File) -> Pair<Int, Int> = { file ->
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, options)
        options.outWidth to options.outHeight
    }
) : CorrectiveEvidenceFiles {
    override fun create(userId: Long, actionId: Long): String {
        val directory = directory(userId, actionId)
        check(directory.isDirectory || directory.mkdirs()) { "No se pudo preparar el archivo de la cámara." }
        val name = "${UUID.randomUUID()}.jpg"
        check(File(directory, name).createNewFile()) { "No se pudo crear el archivo de la cámara." }
        return name
    }

    override fun file(userId: Long, actionId: Long, fileName: String): File {
        require(fileName.matches(Regex("[0-9a-fA-F-]{36}\\.jpg"))) { "Referencia de foto inválida." }
        val directory = directory(userId, actionId)
        val file = File(directory, fileName).canonicalFile
        require(file.parentFile == directory) { "Referencia de foto inválida." }
        return file
    }

    override fun inspect(userId: Long, actionId: Long, fileName: String): CapturedPhoto {
        val file = file(userId, actionId, fileName)
        if (!file.isFile || file.length() !in 1..MAX_PHOTO_BYTES.toLong()) {
            throw OperationsFailure(OperationsFailureKind.INVALID_REQUEST, "La foto debe contener una imagen de hasta 5 MB.")
        }
        val bytes = readLimited(file)
        val mime = when {
            bytes.size >= 3 && bytes[0] == 0xff.toByte() && bytes[1] == 0xd8.toByte() && bytes[2] == 0xff.toByte() -> "image/jpeg"
            bytes.take(8) == listOf(137, 80, 78, 71, 13, 10, 26, 10).map { it.toByte() } -> "image/png"
            else -> throw OperationsFailure(OperationsFailureKind.INVALID_REQUEST, "La foto debe ser JPEG o PNG.")
        }
        val (width, height) = dimensions(file)
        if (width <= 0 || height <= 0 || width.toLong() * height > 25_000_000) {
            throw OperationsFailure(OperationsFailureKind.INVALID_REQUEST, "La imagen no es válida o tiene dimensiones excesivas.")
        }
        return CapturedPhoto(bytes, mime, photoChecksum(bytes), Instant.ofEpochMilli(file.lastModified()).toString())
    }

    override fun discard(userId: Long, actionId: Long, fileName: String) {
        val file = file(userId, actionId, fileName)
        if (file.exists() && !file.delete()) throw IOException("No se pudo descartar la foto local.")
    }

    private fun readLimited(file: File): ByteArray {
        val output = java.io.ByteArrayOutputStream()
        file.inputStream().use { input ->
            val buffer = ByteArray(8192)
            var count = input.read(buffer)
            while (count != -1) {
                if (output.size() + count > MAX_PHOTO_BYTES) {
                    throw OperationsFailure(OperationsFailureKind.INVALID_REQUEST, "La foto supera los 5 MB.")
                }
                output.write(buffer, 0, count)
                count = input.read(buffer)
            }
        }
        return output.toByteArray()
    }

    private fun directory(userId: Long, actionId: Long): File {
        require(userId > 0 && actionId > 0)
        val userDirectory = File(root.canonicalFile, "user-$userId")
        require(userDirectory.canonicalFile == userDirectory.absoluteFile)
        val expected = File(userDirectory, "corrective-$actionId")
        val directory = expected.canonicalFile
        require(directory == expected.absoluteFile)
        return directory
    }
}
