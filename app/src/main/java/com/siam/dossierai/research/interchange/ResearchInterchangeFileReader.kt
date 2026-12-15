package com.siam.dossierai.research.interchange

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

sealed interface BoundedReadResult {
    data class Success(
        val content: String,
        val utf8ByteCount: Int
    ) : BoundedReadResult

    data class Failure(
        val issue: ResearchInterchangeIssue
    ) : BoundedReadResult
}

/**
 * Bounded UTF-8 JSON file reader for `research_interchange_v1` documents.
 *
 * Guarantees arbitrarily large files are never loaded into memory:
 * - Inspects `OpenableColumns.SIZE` when available on Android `Uri`s before opening streams
 * - Reads fixed-size 8 KiB chunks with a hard byte ceiling (`maxBytes`)
 * - Validates strict UTF-8 decoding without throwing uncaught exceptions to callers
 */
class ResearchInterchangeFileReader(
    private val defaultMaxBytes: Int = ResearchInterchangeConstants.MAX_EVIDENCE_UTF8_BYTES
) {

    companion object {
        private const val CHUNK_SIZE_BYTES = 8 * 1024
    }

    fun readUri(
        context: Context,
        uri: Uri,
        maxBytes: Int = defaultMaxBytes
    ): BoundedReadResult {
        if (maxBytes <= 0) {
            return BoundedReadResult.Failure(
                ResearchInterchangeIssue(
                    errorCode = "PAYLOAD_TOO_LARGE",
                    fieldPath = "$",
                    message = "Configured maximum byte limit ($maxBytes) must be positive"
                )
            )
        }

        val resolver = context.contentResolver
        val reportedSize = runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                val sizeCol = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (sizeCol >= 0 && cursor.moveToFirst() && !cursor.isNull(sizeCol)) {
                    cursor.getLong(sizeCol)
                } else {
                    null
                }
            }
        }.getOrNull()

        if (reportedSize != null && reportedSize > maxBytes.toLong()) {
            return BoundedReadResult.Failure(
                ResearchInterchangeIssue(
                    errorCode = "PAYLOAD_TOO_LARGE",
                    fieldPath = "$",
                    message = "Selected file size $reportedSize bytes exceeds maximum allowed $maxBytes bytes"
                )
            )
        }

        return try {
            val stream = resolver.openInputStream(uri)
                ?: return BoundedReadResult.Failure(
                    ResearchInterchangeIssue(
                        errorCode = "FILE_READ_FAILED",
                        fieldPath = "$",
                        message = "Unable to open selected interchange file"
                    )
                )
            stream.use { input ->
                readStream(input = input, maxBytes = maxBytes)
            }
        } catch (_: SecurityException) {
            BoundedReadResult.Failure(
                ResearchInterchangeIssue(
                    errorCode = "FILE_ACCESS_DENIED",
                    fieldPath = "$",
                    message = "Permission denied while reading selected interchange file"
                )
            )
        } catch (_: Throwable) {
            BoundedReadResult.Failure(
                ResearchInterchangeIssue(
                    errorCode = "FILE_READ_FAILED",
                    fieldPath = "$",
                    message = "Failed to read selected interchange file"
                )
            )
        }
    }

    fun readStream(
        input: InputStream,
        maxBytes: Int = defaultMaxBytes
    ): BoundedReadResult {
        if (maxBytes <= 0) {
            return BoundedReadResult.Failure(
                ResearchInterchangeIssue(
                    errorCode = "PAYLOAD_TOO_LARGE",
                    fieldPath = "$",
                    message = "Configured maximum byte limit ($maxBytes) must be positive"
                )
            )
        }

        return try {
            val buffer = ByteArray(CHUNK_SIZE_BYTES)
            val out = ByteArrayOutputStream(minOf(maxBytes, CHUNK_SIZE_BYTES * 4))
            var totalRead = 0

            while (true) {
                val remainingAllowed = maxBytes - totalRead
                val readLimit = if (remainingAllowed > 0) {
                    minOf(buffer.size, remainingAllowed + 1)
                } else {
                    1
                }
                val bytesRead = input.read(buffer, 0, readLimit)
                if (bytesRead == -1) break

                if (totalRead + bytesRead > maxBytes) {
                    return BoundedReadResult.Failure(
                        ResearchInterchangeIssue(
                            errorCode = "PAYLOAD_TOO_LARGE",
                            fieldPath = "$",
                            message = "Input stream exceeded maximum allowed $maxBytes UTF-8 bytes"
                        )
                    )
                }
                out.write(buffer, 0, bytesRead)
                totalRead += bytesRead
            }

            val rawBytes = out.toByteArray()
            if (rawBytes.isEmpty()) {
                return BoundedReadResult.Failure(
                    ResearchInterchangeIssue(
                        errorCode = "MALFORMED_JSON",
                        fieldPath = "$",
                        message = "Interchange payload is empty"
                    )
                )
            }

            val decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            val decoded = decoder.decode(ByteBuffer.wrap(rawBytes)).toString()

            BoundedReadResult.Success(content = decoded, utf8ByteCount = rawBytes.size)
        } catch (_: CharacterCodingException) {
            BoundedReadResult.Failure(
                ResearchInterchangeIssue(
                    errorCode = "MALFORMED_JSON",
                    fieldPath = "$",
                    message = "Interchange payload is not valid UTF-8"
                )
            )
        } catch (_: Throwable) {
            BoundedReadResult.Failure(
                ResearchInterchangeIssue(
                    errorCode = "FILE_READ_FAILED",
                    fieldPath = "$",
                    message = "Failed while reading interchange input stream"
                )
            )
        }
    }

    fun readAndImportStream(
        input: InputStream,
        validator: ResearchInterchangeValidator = ResearchInterchangeValidator(),
        maxBytes: Int = defaultMaxBytes
    ): ResearchInterchangeImportResult {
        return when (val readRes = readStream(input = input, maxBytes = maxBytes)) {
            is BoundedReadResult.Failure -> ResearchInterchangeImportResult.Rejected(
                envelopeType = null,
                errors = listOf(readRes.issue)
            )
            is BoundedReadResult.Success -> validator.import(readRes.content)
        }
    }

    fun readAndImportUri(
        context: Context,
        uri: Uri,
        validator: ResearchInterchangeValidator = ResearchInterchangeValidator(),
        maxBytes: Int = defaultMaxBytes
    ): ResearchInterchangeImportResult {
        return when (val readRes = readUri(context = context, uri = uri, maxBytes = maxBytes)) {
            is BoundedReadResult.Failure -> ResearchInterchangeImportResult.Rejected(
                envelopeType = null,
                errors = listOf(readRes.issue)
            )
            is BoundedReadResult.Success -> validator.import(readRes.content)
        }
    }
}
