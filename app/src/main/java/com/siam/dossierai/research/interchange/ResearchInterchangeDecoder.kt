package com.siam.dossierai.research.interchange

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/**
 * Pure-Kotlin strict RFC-8259 JSON pre-scanner for untrusted `research_interchange_v1` payloads.
 *
 * Enforces checks prior to `kotlinx.serialization` decoding:
 * - Strict UTF-8 payload byte bounds
 * - Duplicate JSON object keys at every nesting depth (reporting exact fieldPath)
 * - Non-finite numbers (`NaN`, `Infinity`, `-Infinity`) and malformed numeric tokens
 * - Bounded nesting depth (<= 64)
 * - Rejection of executable or command-like payload strings
 */
internal object StrictInterchangeJsonScanner {

    private const val MAX_JSON_DEPTH = 64

    private val EXECUTABLE_PATTERNS: List<Regex> = listOf(
        Regex("""<script\b""", RegexOption.IGNORE_CASE),
        Regex("""javascript:""", RegexOption.IGNORE_CASE),
        Regex("""#!/(usr/)?bin/(ba)?sh"""),
        Regex("""\b(cmd\.exe|powershell\.exe)\b""", RegexOption.IGNORE_CASE),
        Regex("""\bpowershell\s+-[a-zA-Z]""", RegexOption.IGNORE_CASE),
        Regex("""/bin/(ba)?sh\s+-c\b"""),
        Regex("""\$\([^)]+\)"""),
        Regex("""`[^`]+`"""),
        Regex("""\b(Runtime\.getRuntime|ProcessBuilder)\b"""),
        Regex("""(;\s*rm\s+-rf\b|\|\s*(ba)?sh\b|&&\s*curl\s+http)""", RegexOption.IGNORE_CASE)
    )

    fun scan(
        rawJson: String,
        maxUtf8Bytes: Int
    ): List<ResearchInterchangeIssue> {
        val utf8Size = rawJson.toByteArray(StandardCharsets.UTF_8).size
        if (utf8Size > maxUtf8Bytes) {
            return listOf(
                ResearchInterchangeIssue(
                    errorCode = "PAYLOAD_TOO_LARGE",
                    fieldPath = "$",
                    message = "UTF-8 payload size $utf8Size bytes exceeds maximum allowed $maxUtf8Bytes bytes"
                )
            )
        }
        if (rawJson.isBlank()) {
            return listOf(
                ResearchInterchangeIssue(
                    errorCode = "MALFORMED_JSON",
                    fieldPath = "$",
                    message = "Interchange payload is blank"
                )
            )
        }

        val parser = Parser(rawJson)
        parser.parseRoot()
        return parser.errors
    }

    private class Parser(private val src: String) {
        private var pos = 0
        private val len = src.length
        val errors = mutableListOf<ResearchInterchangeIssue>()

        fun parseRoot() {
            skipWhitespace()
            if (pos >= len) {
                addError("MALFORMED_JSON", "$", "Empty JSON document")
                return
            }
            if (src[pos] != '{') {
                addError("MALFORMED_JSON", "$", "Root JSON value must be an object")
                return
            }
            parseValue("$", 0)
            if (errors.isNotEmpty()) return
            skipWhitespace()
            if (pos < len) {
                addError(
                    "MALFORMED_JSON",
                    "$",
                    "Unexpected trailing characters after root JSON object at offset $pos"
                )
            }
        }

        private fun parseValue(path: String, depth: Int) {
            if (errors.isNotEmpty()) return
            if (depth > MAX_JSON_DEPTH) {
                addError("MALFORMED_JSON", path, "JSON nesting exceeds maximum depth $MAX_JSON_DEPTH")
                return
            }
            skipWhitespace()
            if (pos >= len) {
                addError("MALFORMED_JSON", path, "Unexpected end of JSON input")
                return
            }
            when (val ch = src[pos]) {
                '{' -> parseObject(path, depth)
                '[' -> parseArray(path, depth)
                '"' -> {
                    val s = parseString(path) ?: return
                    checkExecutableString(path, s)
                }
                't' -> expectLiteral(path, "true")
                'f' -> expectLiteral(path, "false")
                'n' -> expectLiteral(path, "null")
                '-', in '0'..'9' -> parseNumber(path)
                'N', 'I' -> {
                    addError(
                        "INVALID_NUMERIC_VALUE",
                        path,
                        "Non-finite numeric literal is prohibited in strict JSON"
                    )
                }
                else -> addError("MALFORMED_JSON", path, "Unexpected character '$ch' at offset $pos")
            }
        }

        private fun parseObject(path: String, depth: Int) {
            pos++ // '{'
            skipWhitespace()
            if (pos >= len) {
                addError("MALFORMED_JSON", path, "Unterminated JSON object")
                return
            }
            if (src[pos] == '}') {
                pos++
                return
            }
            val seenKeys = HashSet<String>()
            while (pos < len && errors.isEmpty()) {
                skipWhitespace()
                if (pos >= len || src[pos] != '"') {
                    addError("MALFORMED_JSON", path, "Expected object key string at offset $pos")
                    return
                }
                val key = parseString(path) ?: return
                val childPath = "$path.$key"
                if (!seenKeys.add(key)) {
                    addError(
                        "DUPLICATE_JSON_KEY",
                        childPath,
                        "Duplicate JSON object key '$key' at $path"
                    )
                    return
                }
                skipWhitespace()
                if (pos >= len || src[pos] != ':') {
                    addError("MALFORMED_JSON", childPath, "Expected ':' after object key '$key'")
                    return
                }
                pos++ // ':'
                parseValue(childPath, depth + 1)
                if (errors.isNotEmpty()) return
                skipWhitespace()
                if (pos >= len) {
                    addError("MALFORMED_JSON", path, "Unterminated JSON object")
                    return
                }
                when (src[pos]) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return
                    }
                    else -> {
                        addError(
                            "MALFORMED_JSON",
                            path,
                            "Expected ',' or '}' in JSON object at offset $pos"
                        )
                        return
                    }
                }
            }
        }

        private fun parseArray(path: String, depth: Int) {
            pos++ // '['
            skipWhitespace()
            if (pos >= len) {
                addError("MALFORMED_JSON", path, "Unterminated JSON array")
                return
            }
            if (src[pos] == ']') {
                pos++
                return
            }
            var idx = 0
            while (pos < len && errors.isEmpty()) {
                parseValue("$path[$idx]", depth + 1)
                if (errors.isNotEmpty()) return
                idx++
                skipWhitespace()
                if (pos >= len) {
                    addError("MALFORMED_JSON", path, "Unterminated JSON array")
                    return
                }
                when (src[pos]) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        return
                    }
                    else -> {
                        addError(
                            "MALFORMED_JSON",
                            path,
                            "Expected ',' or ']' in JSON array at offset $pos"
                        )
                        return
                    }
                }
            }
        }

        private fun parseString(path: String): String? {
            pos++ // opening '"'
            val sb = StringBuilder()
            while (pos < len) {
                val ch = src[pos++]
                when {
                    ch == '"' -> return sb.toString()
                    ch == '\\' -> {
                        if (pos >= len) {
                            addError("MALFORMED_JSON", path, "Unterminated escape sequence in string")
                            return null
                        }
                        when (val esc = src[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > len) {
                                    addError("MALFORMED_JSON", path, "Incomplete unicode escape sequence")
                                    return null
                                }
                                val hex = src.substring(pos, pos + 4)
                                val code = hex.toIntOrNull(16)
                                if (code == null) {
                                    addError("MALFORMED_JSON", path, "Invalid unicode escape '\\u$hex'")
                                    return null
                                }
                                if (code == 0) {
                                    addError(
                                        "UNSUPPORTED_EXECUTABLE_CONTENT",
                                        path,
                                        "Null byte unicode escape '\\u0000' is prohibited"
                                    )
                                    return null
                                }
                                sb.append(code.toChar())
                                pos += 4
                            }
                            else -> {
                                addError("MALFORMED_JSON", path, "Invalid string escape '\\$esc'")
                                return null
                            }
                        }
                    }
                    ch.code < 0x20 -> {
                        val code = if (ch.code == 0) {
                            "UNSUPPORTED_EXECUTABLE_CONTENT"
                        } else {
                            "MALFORMED_JSON"
                        }
                        addError(
                            code,
                            path,
                            "Unescaped control character (0x${ch.code.toString(16)}) in JSON string"
                        )
                        return null
                    }
                    else -> sb.append(ch)
                }
            }
            addError("MALFORMED_JSON", path, "Unterminated JSON string")
            return null
        }

        private fun parseNumber(path: String) {
            val start = pos
            if (src[pos] == '-') {
                pos++
                if (pos >= len) {
                    addError("INVALID_NUMERIC_VALUE", path, "Dangling '-' numeric token")
                    return
                }
                if (src[pos] == 'I' || src[pos] == 'N') {
                    addError(
                        "INVALID_NUMERIC_VALUE",
                        path,
                        "Non-finite numeric literal is prohibited in strict JSON"
                    )
                    return
                }
            }
            if (pos >= len || src[pos] !in '0'..'9') {
                addError("INVALID_NUMERIC_VALUE", path, "Invalid number start at offset $start")
                return
            }
            if (src[pos] == '0') {
                pos++
                if (pos < len && src[pos] in '0'..'9') {
                    addError("INVALID_NUMERIC_VALUE", path, "Leading zeros are invalid in strict JSON numbers")
                    return
                }
            } else {
                while (pos < len && src[pos] in '0'..'9') pos++
            }
            if (pos < len && src[pos] == '.') {
                pos++
                if (pos >= len || src[pos] !in '0'..'9') {
                    addError("INVALID_NUMERIC_VALUE", path, "Decimal point must be followed by digits")
                    return
                }
                while (pos < len && src[pos] in '0'..'9') pos++
            }
            if (pos < len && (src[pos] == 'e' || src[pos] == 'E')) {
                pos++
                if (pos < len && (src[pos] == '+' || src[pos] == '-')) pos++
                if (pos >= len || src[pos] !in '0'..'9') {
                    addError("INVALID_NUMERIC_VALUE", path, "Exponent must contain digits")
                    return
                }
                while (pos < len && src[pos] in '0'..'9') pos++
            }
            val token = src.substring(start, pos)
            val asDouble = token.toDoubleOrNull()
            if (asDouble == null || !asDouble.isFinite()) {
                addError(
                    "INVALID_NUMERIC_VALUE",
                    path,
                    "Numeric value '$token' is non-finite or overflows IEEE-754 Double"
                )
            }
        }

        private fun expectLiteral(path: String, expected: String) {
            if (!src.startsWith(expected, pos)) {
                addError("MALFORMED_JSON", path, "Invalid JSON token at offset $pos")
                return
            }
            pos += expected.length
        }

        private fun skipWhitespace() {
            while (pos < len) {
                when (src[pos]) {
                    ' ', '\t', '\n', '\r' -> pos++
                    else -> return
                }
            }
        }

        private fun checkExecutableString(path: String, value: String) {
            if (value.indexOf('\u0000') >= 0) {
                addError(
                    "UNSUPPORTED_EXECUTABLE_CONTENT",
                    path,
                    "Null byte in string value is prohibited"
                )
                return
            }
            for (pattern in EXECUTABLE_PATTERNS) {
                if (pattern.containsMatchIn(value)) {
                    addError(
                        "UNSUPPORTED_EXECUTABLE_CONTENT",
                        path,
                        "Unsupported executable or command-like content detected"
                    )
                    return
                }
            }
        }

        private fun addError(code: String, path: String, message: String) {
            if (errors.isEmpty()) {
                errors += ResearchInterchangeIssue(
                    errorCode = code,
                    fieldPath = path,
                    message = message,
                    severity = ResearchInterchangeSeverity.ERROR
                )
            }
        }
    }
}

/**
 * Deterministic canonical JSON and SHA-256 verification utilities matching
 * `PerpRadarAnalyzer`'s `CanonicalExperimentCodec` and `CanonicalInterchangeCodec`.
 *
 * Strictly used for verifying specification and envelope integrity hashes—never for
 * recomputing scientific metrics or overwriting producer-emitted hashes.
 */
object ResearchInterchangeCanonicalHasher {

    private const val SPEC_HASH_FIELD = "specificationHash"
    private const val ENVELOPE_INTEGRITY_HASH_FIELD = "envelopeIntegrityHash"
    private const val EXPORT_INTEGRITY_METADATA_FIELD = "exportIntegrityMetadata"

    @OptIn(ExperimentalSerializationApi::class)
    internal val strictJson: Json = Json {
        encodeDefaults = true
        explicitNulls = true
        prettyPrint = false
        ignoreUnknownKeys = false
        allowSpecialFloatingPointValues = false
    }

    fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(input.toByteArray(StandardCharsets.UTF_8))
        return buildString(digest.size * 2) {
            for (b in digest) {
                val i = b.toInt() and 0xff
                if (i < 16) append('0')
                append(i.toString(16))
            }
        }
    }

    fun normalizeSpecification(spec: ExperimentSpecification): ExperimentSpecification {
        val sortedMutations = spec.mutations.map { mutation ->
            when (mutation) {
                is TypedMutation.SetParameterValue -> {
                    val v = mutation.targetValue
                    if (v is ParameterValue.StringSetValue) {
                        mutation.copy(
                            targetValue = ParameterValue.StringSetValue(v.values.sorted().toCollection(linkedSetOf()))
                        )
                    } else {
                        mutation
                    }
                }
                else -> mutation
            }
        }
        return spec.copy(
            frozenControls = spec.frozenControls.copy(
                frozenParameterIds = spec.frozenControls.frozenParameterIds.sorted().toCollection(linkedSetOf())
            ),
            populationScope = spec.populationScope.copy(
                tags = spec.populationScope.tags.sorted().toCollection(linkedSetOf()),
                symbols = spec.populationScope.symbols.sorted().toCollection(linkedSetOf()),
                timeframes = spec.populationScope.timeframes.sorted().toCollection(linkedSetOf())
            ),
            mutations = sortedMutations
        )
    }

    fun computeSpecificationHash(spec: ExperimentSpecification): String {
        val normalized = normalizeSpecification(spec.copy(specificationHash = ""))
        val rawObj = strictJson.encodeToJsonElement(
            ExperimentSpecification.serializer(),
            normalized
        ) as JsonObject
        val stripped = JsonObject(rawObj.filterKeys { it != SPEC_HASH_FIELD })
        val canonical = canonicalizeJsonElement(stripped)
        return sha256Hex(strictJson.encodeToString(JsonElement.serializer(), canonical))
    }

    fun computeProposalIntegrityHash(envelope: ExperimentProposalEnvelope): String {
        val normalized = envelope.copy(
            specification = normalizeSpecification(envelope.specification),
            envelopeIntegrityHash = ""
        )
        val rawObj = strictJson.encodeToJsonElement(
            ExperimentProposalEnvelope.serializer(),
            normalized
        ) as JsonObject
        val stripped = JsonObject(rawObj.filterKeys { it != ENVELOPE_INTEGRITY_HASH_FIELD })
        val canonical = canonicalizeJsonElement(stripped)
        return sha256Hex(strictJson.encodeToString(JsonElement.serializer(), canonical))
    }

    fun computeEvidenceIntegrityHash(envelope: ResearchEvidenceEnvelope): String {
        val normalizedGov = envelope.governanceDecision.let { gov ->
            val q = gov.datasetQualitySummary?.let { summary ->
                summary.copy(
                    featureMethodologyVersions = summary.featureMethodologyVersions.sorted().toCollection(linkedSetOf())
                )
            }
            gov.copy(datasetQualitySummary = q)
        }
        val normalized = envelope.copy(
            governanceDecision = normalizedGov,
            foldResults = envelope.foldResults.sortedBy { it.foldIndex },
            exportIntegrityMetadata = envelope.exportIntegrityMetadata.copy(envelopeIntegrityHash = "")
        )
        val rawObj = strictJson.encodeToJsonElement(
            ResearchEvidenceEnvelope.serializer(),
            normalized
        ) as JsonObject
        val exportMeta = rawObj[EXPORT_INTEGRITY_METADATA_FIELD] as? JsonObject
        val strippedObj = if (exportMeta != null) {
            val strippedMeta = JsonObject(exportMeta.filterKeys { it != ENVELOPE_INTEGRITY_HASH_FIELD })
            JsonObject(rawObj + (EXPORT_INTEGRITY_METADATA_FIELD to strippedMeta))
        } else {
            rawObj
        }
        val canonical = canonicalizeJsonElement(strippedObj)
        return sha256Hex(strictJson.encodeToString(JsonElement.serializer(), canonical))
    }

    private fun canonicalizeJsonElement(element: JsonElement): JsonElement {
        return when (element) {
            is JsonObject -> {
                val sorted = linkedMapOf<String, JsonElement>()
                for (key in element.keys.sorted()) {
                    sorted[key] = canonicalizeJsonElement(element.getValue(key))
                }
                JsonObject(sorted)
            }
            is JsonArray -> JsonArray(element.map { canonicalizeJsonElement(it) })
            is JsonPrimitive -> {
                if (!element.isString) {
                    val d = element.doubleOrNull
                    if (d != null && d == 0.0 && (1.0 / d) < 0.0) {
                        JsonPrimitive(0.0)
                    } else {
                        element
                    }
                } else {
                    element
                }
            }
            JsonNull -> JsonNull
        }
    }
}

sealed interface DecodedInterchangeEnvelope {
    data class Proposal(
        val envelope: ExperimentProposalEnvelope,
        val utf8Bytes: Int
    ) : DecodedInterchangeEnvelope

    data class Evidence(
        val envelope: ResearchEvidenceEnvelope,
        val utf8Bytes: Int
    ) : DecodedInterchangeEnvelope

    data class Failed(
        val envelopeType: ResearchEnvelopeType?,
        val errors: List<ResearchInterchangeIssue>
    ) : DecodedInterchangeEnvelope
}

/**
 * Strict JSON decoder for `research_interchange_v1` envelopes.
 *
 * Identifies `interchangeVersion` and `envelopeType` before typed deserialization,
 * enforces per-envelope UTF-8 byte limits, forbids duplicate keys / non-finite numbers /
 * unknown critical fields / forbidden raw observation keys, and catches all serialization
 * errors cleanly without escaping exceptions.
 */
class ResearchInterchangeDecoder {

    private val strictJson: Json = ResearchInterchangeCanonicalHasher.strictJson

    fun identifyEnvelopeType(rawJson: String): ResearchEnvelopeType? {
        if (StrictInterchangeJsonScanner.scan(
                rawJson = rawJson,
                maxUtf8Bytes = ResearchInterchangeConstants.MAX_EVIDENCE_UTF8_BYTES
            ).isNotEmpty()
        ) {
            return null
        }
        val root = runCatching { strictJson.parseToJsonElement(rawJson) as? JsonObject }.getOrNull()
            ?: return null
        val typeStr = (root["envelopeType"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        return when (typeStr) {
            ResearchInterchangeConstants.ENVELOPE_TYPE_PROPOSAL -> ResearchEnvelopeType.EXPERIMENT_PROPOSAL
            ResearchInterchangeConstants.ENVELOPE_TYPE_EVIDENCE -> ResearchEnvelopeType.RESEARCH_EVIDENCE
            else -> null
        }
    }

    fun decode(rawJson: String): DecodedInterchangeEnvelope {
        val utf8Size = rawJson.toByteArray(StandardCharsets.UTF_8).size
        val scanErrors = StrictInterchangeJsonScanner.scan(
            rawJson = rawJson,
            maxUtf8Bytes = ResearchInterchangeConstants.MAX_EVIDENCE_UTF8_BYTES
        )
        if (scanErrors.isNotEmpty()) {
            return DecodedInterchangeEnvelope.Failed(envelopeType = null, errors = scanErrors)
        }

        val rootElement = try {
            strictJson.parseToJsonElement(rawJson)
        } catch (ex: Throwable) {
            return DecodedInterchangeEnvelope.Failed(
                envelopeType = null,
                errors = listOf(mapSerializationFailure(ex))
            )
        }

        val rootObj = rootElement as? JsonObject
            ?: return DecodedInterchangeEnvelope.Failed(
                envelopeType = null,
                errors = listOf(
                    ResearchInterchangeIssue(
                        errorCode = "MALFORMED_JSON",
                        fieldPath = "$",
                        message = "Root JSON value must be an object"
                    )
                )
            )

        // Identify envelopeType before typed decoding
        val envelopeTypeElem = rootObj["envelopeType"]
        val identifiedType: ResearchEnvelopeType?
        when {
            envelopeTypeElem == null || envelopeTypeElem is JsonNull -> {
                return DecodedInterchangeEnvelope.Failed(
                    envelopeType = null,
                    errors = listOf(
                        ResearchInterchangeIssue(
                            errorCode = "MISSING_MANDATORY_FIELD",
                            fieldPath = "envelopeType",
                            message = "Mandatory field 'envelopeType' is missing"
                        )
                    )
                )
            }
            envelopeTypeElem !is JsonPrimitive || !envelopeTypeElem.isString -> {
                return DecodedInterchangeEnvelope.Failed(
                    envelopeType = null,
                    errors = listOf(
                        ResearchInterchangeIssue(
                            errorCode = "UNKNOWN_ENVELOPE_TYPE",
                            fieldPath = "envelopeType",
                            message = "Field 'envelopeType' must be a string"
                        )
                    )
                )
            }
            envelopeTypeElem.content == ResearchInterchangeConstants.ENVELOPE_TYPE_PROPOSAL -> {
                identifiedType = ResearchEnvelopeType.EXPERIMENT_PROPOSAL
            }
            envelopeTypeElem.content == ResearchInterchangeConstants.ENVELOPE_TYPE_EVIDENCE -> {
                identifiedType = ResearchEnvelopeType.RESEARCH_EVIDENCE
            }
            else -> {
                return DecodedInterchangeEnvelope.Failed(
                    envelopeType = null,
                    errors = listOf(
                        ResearchInterchangeIssue(
                            errorCode = "UNKNOWN_ENVELOPE_TYPE",
                            fieldPath = "envelopeType",
                            message = "Unsupported envelopeType '${envelopeTypeElem.content}'"
                        )
                    )
                )
            }
        }

        // Enforce exact interchangeVersion before typed decoding
        val versionElem = rootObj["interchangeVersion"]
        when {
            versionElem == null || versionElem is JsonNull -> {
                return DecodedInterchangeEnvelope.Failed(
                    envelopeType = identifiedType,
                    errors = listOf(
                        ResearchInterchangeIssue(
                            errorCode = "MISSING_MANDATORY_FIELD",
                            fieldPath = "interchangeVersion",
                            message = "Mandatory field 'interchangeVersion' is missing"
                        )
                    )
                )
            }
            versionElem !is JsonPrimitive || !versionElem.isString ||
                versionElem.content != ResearchInterchangeConstants.VERSION -> {
                val actual = (versionElem as? JsonPrimitive)?.content ?: versionElem.toString()
                return DecodedInterchangeEnvelope.Failed(
                    envelopeType = identifiedType,
                    errors = listOf(
                        ResearchInterchangeIssue(
                            errorCode = "UNSUPPORTED_INTERCHANGE_VERSION",
                            fieldPath = "interchangeVersion",
                            message = "Unsupported interchangeVersion '$actual'; expected '${ResearchInterchangeConstants.VERSION}'"
                        )
                    )
                )
            }
        }

        // Enforce per-envelope byte caps before typed decoding
        val maxBytesForEnvelope = when (identifiedType) {
            ResearchEnvelopeType.EXPERIMENT_PROPOSAL -> ResearchInterchangeConstants.MAX_PROPOSAL_UTF8_BYTES
            ResearchEnvelopeType.RESEARCH_EVIDENCE -> ResearchInterchangeConstants.MAX_EVIDENCE_UTF8_BYTES
        }
        if (utf8Size > maxBytesForEnvelope) {
            return DecodedInterchangeEnvelope.Failed(
                envelopeType = identifiedType,
                errors = listOf(
                    ResearchInterchangeIssue(
                        errorCode = "PAYLOAD_TOO_LARGE",
                        fieldPath = "$",
                        message = "$identifiedType UTF-8 size $utf8Size bytes exceeds maximum allowed $maxBytesForEnvelope bytes"
                    )
                )
            )
        }

        // Reject forbidden raw observation keys anywhere in the JSON tree
        findForbiddenRawObservationKey(rootObj, "$")?.let { (forbiddenKey, path) ->
            return DecodedInterchangeEnvelope.Failed(
                envelopeType = identifiedType,
                errors = listOf(
                    ResearchInterchangeIssue(
                        errorCode = "FORBIDDEN_RAW_OBSERVATIONS_PRESENT",
                        fieldPath = path,
                        message = "Raw observation or protected holdout field '$forbiddenKey' is prohibited in interchange payloads"
                    )
                )
            )
        }

        // Check mandatory keys explicitly before typed decoding (prevents Kotlin defaults masking omissions)
        val missingFieldIssues = checkMandatoryKeysPresent(rootObj, identifiedType)
        if (missingFieldIssues.isNotEmpty()) {
            return DecodedInterchangeEnvelope.Failed(
                envelopeType = identifiedType,
                errors = missingFieldIssues
            )
        }

        return when (identifiedType) {
            ResearchEnvelopeType.EXPERIMENT_PROPOSAL -> {
                try {
                    val envelope = strictJson.decodeFromJsonElement(
                        ExperimentProposalEnvelope.serializer(),
                        rootElement
                    )
                    DecodedInterchangeEnvelope.Proposal(envelope = envelope, utf8Bytes = utf8Size)
                } catch (ex: Throwable) {
                    DecodedInterchangeEnvelope.Failed(
                        envelopeType = identifiedType,
                        errors = listOf(mapSerializationFailure(ex))
                    )
                }
            }
            ResearchEnvelopeType.RESEARCH_EVIDENCE -> {
                try {
                    val envelope = strictJson.decodeFromJsonElement(
                        ResearchEvidenceEnvelope.serializer(),
                        rootElement
                    )
                    DecodedInterchangeEnvelope.Evidence(envelope = envelope, utf8Bytes = utf8Size)
                } catch (ex: Throwable) {
                    DecodedInterchangeEnvelope.Failed(
                        envelopeType = identifiedType,
                        errors = listOf(mapSerializationFailure(ex))
                    )
                }
            }
        }
    }

    private fun findForbiddenRawObservationKey(
        element: JsonElement,
        path: String
    ): Pair<String, String>? {
        when (element) {
            is JsonObject -> {
                for ((key, child) in element) {
                    val childPath = if (path == "$") key else "$path.$key"
                    if (key in ResearchInterchangeConstants.FORBIDDEN_RAW_OBSERVATION_FIELDS) {
                        return key to childPath
                    }
                    findForbiddenRawObservationKey(child, childPath)?.let { return it }
                }
            }
            is JsonArray -> {
                element.forEachIndexed { idx, child ->
                    findForbiddenRawObservationKey(child, "$path[$idx]")?.let { return it }
                }
            }
            else -> Unit
        }
        return null
    }

    private fun checkMandatoryKeysPresent(
        rootObj: JsonObject,
        envelopeType: ResearchEnvelopeType
    ): List<ResearchInterchangeIssue> {
        val issues = mutableListOf<ResearchInterchangeIssue>()

        fun requireKeys(obj: JsonObject?, prefix: String, keys: List<String>) {
            if (obj == null) return
            for (k in keys) {
                val value = obj[k]
                if (value == null || value is JsonNull) {
                    val fieldPath = if (prefix.isEmpty()) k else "$prefix.$k"
                    issues += ResearchInterchangeIssue(
                        errorCode = "MISSING_MANDATORY_FIELD",
                        fieldPath = fieldPath,
                        message = "Mandatory field '$fieldPath' is missing"
                    )
                }
            }
        }

        when (envelopeType) {
            ResearchEnvelopeType.EXPERIMENT_PROPOSAL -> {
                requireKeys(rootObj, "", REQUIRED_PROPOSAL_ROOT_KEYS)
                requireKeys(rootObj["specification"] as? JsonObject, "specification", REQUIRED_SPEC_KEYS)
                requireKeys(
                    rootObj["methodologyCompatibility"] as? JsonObject,
                    "methodologyCompatibility",
                    REQUIRED_METHODOLOGY_COMPAT_KEYS
                )
                requireKeys(
                    rootObj["parameterRegistryCompatibility"] as? JsonObject,
                    "parameterRegistryCompatibility",
                    REQUIRED_REGISTRY_COMPAT_KEYS
                )
            }
            ResearchEnvelopeType.RESEARCH_EVIDENCE -> {
                requireKeys(rootObj, "", REQUIRED_EVIDENCE_ROOT_KEYS)
                requireKeys(
                    rootObj["scientificDecision"] as? JsonObject,
                    "scientificDecision",
                    REQUIRED_SCI_DECISION_KEYS
                )
                requireKeys(
                    rootObj["governanceDecision"] as? JsonObject,
                    "governanceDecision",
                    REQUIRED_GOV_DECISION_KEYS
                )
                requireKeys(
                    rootObj["methodologyVersions"] as? JsonObject,
                    "methodologyVersions",
                    REQUIRED_METHODOLOGY_VERSIONS_KEYS
                )
                requireKeys(
                    rootObj["aggregateResults"] as? JsonObject,
                    "aggregateResults",
                    REQUIRED_AGGREGATE_RESULTS_KEYS
                )
                requireKeys(
                    rootObj["exportIntegrityMetadata"] as? JsonObject,
                    "exportIntegrityMetadata",
                    REQUIRED_EXPORT_META_KEYS
                )
            }
        }
        return issues
    }

    internal fun mapSerializationFailure(ex: Throwable): ResearchInterchangeIssue {
        val msg = ex.message.orEmpty()
        if (msg.contains("unknown key", ignoreCase = true)) {
            val fieldMatch = Regex("""key ['"]([^'"]+)['"]""", RegexOption.IGNORE_CASE).find(msg)
            val keyName = fieldMatch?.groupValues?.getOrNull(1) ?: "<unknown>"
            return ResearchInterchangeIssue(
                errorCode = "UNKNOWN_CRITICAL_FIELD",
                fieldPath = keyName,
                message = "Strict decoding rejected unknown JSON field '$keyName'"
            )
        }
        if (msg.contains("Field", ignoreCase = true) && msg.contains("is required", ignoreCase = true)) {
            val fieldMatch = Regex("""Field ['"]([^'"]+)['"] is required""", RegexOption.IGNORE_CASE).find(msg)
            val fieldName = fieldMatch?.groupValues?.getOrNull(1) ?: "$"
            return ResearchInterchangeIssue(
                errorCode = "MISSING_MANDATORY_FIELD",
                fieldPath = fieldName,
                message = "Mandatory field '$fieldName' is missing"
            )
        }
        if (msg.contains("does not contain element with name", ignoreCase = true) ||
            msg.contains("is not a valid enum", ignoreCase = true)
        ) {
            return ResearchInterchangeIssue(
                errorCode = "INVALID_ENUM_VALUE",
                fieldPath = "$",
                message = "Strict decoding rejected invalid enum value"
            )
        }
        if (msg.contains("non-finite", ignoreCase = true) ||
            msg.contains("NaN", ignoreCase = true) ||
            msg.contains("Infinity", ignoreCase = true) ||
            msg.contains("Unexpected numeric", ignoreCase = true)
        ) {
            return ResearchInterchangeIssue(
                errorCode = "INVALID_NUMERIC_VALUE",
                fieldPath = "$",
                message = "Strict decoding rejected non-finite or malformed numeric value"
            )
        }
        val safeReason = if (ex is SerializationException) {
            "Strict schema decoding failed"
        } else {
            "Strict interchange deserialization failed"
        }
        return ResearchInterchangeIssue(
            errorCode = "MALFORMED_JSON",
            fieldPath = "$",
            message = safeReason
        )
    }

    private companion object {
        val REQUIRED_PROPOSAL_ROOT_KEYS = listOf(
            "interchangeVersion",
            "envelopeType",
            "specification",
            "specificationHash",
            "methodologyCompatibility",
            "parameterRegistryCompatibility",
            "envelopeIntegrityHash"
        )
        val REQUIRED_SPEC_KEYS = listOf(
            "experimentId",
            "experimentFamilyId",
            "kind",
            "createdAtMs",
            "snapshotReference",
            "incumbentReference",
            "frozenControls",
            "populationScope",
            "objective",
            "hypothesis",
            "falsificationCondition",
            "acceptanceCriteria"
        )
        val REQUIRED_METHODOLOGY_COMPAT_KEYS = listOf(
            "calculatorVersion",
            "compilerVersion",
            "evaluatorId",
            "evaluatorMethodologyVersion",
            "metricMethodologyVersion",
            "datasetSchemaVersion",
            "walkForwardPolicyVersion",
            "governancePolicyVersion",
            "ledgerSchemaVersion",
            "parameterRegistryId",
            "parameterRegistryFingerprintSha256"
        )
        val REQUIRED_REGISTRY_COMPAT_KEYS = listOf(
            "registryId",
            "registryFingerprintSha256",
            "parameterCount",
            "experimentableParameterCount",
            "protectedInvariantCount"
        )
        val REQUIRED_EVIDENCE_ROOT_KEYS = listOf(
            "interchangeVersion",
            "envelopeType",
            "experimentId",
            "executionId",
            "scientificResultHash",
            "scientificDecision",
            "governanceDecision",
            "datasetFingerprintSha256",
            "methodologyVersions",
            "aggregateResults",
            "foldResults",
            "statisticalWarnings",
            "scientificLimitations",
            "exportIntegrityMetadata"
        )
        val REQUIRED_SCI_DECISION_KEYS = listOf(
            "experimentId",
            "status",
            "summary",
            "reasons",
            "requiresHumanApproval",
            "autoDeployPermitted"
        )
        val REQUIRED_GOV_DECISION_KEYS = listOf(
            "decisionId",
            "executionId",
            "experimentId",
            "experimentFamilyId",
            "studyClassification",
            "datasetRole",
            "scientificDecisionStatus",
            "governanceStatus",
            "summary",
            "reasons",
            "methodologyVersions",
            "evaluatorLimitationNotice",
            "requiresHumanApproval",
            "autoDeployPermitted",
            "isDeploymentApproved",
            "decidedAtMs"
        )
        val REQUIRED_METHODOLOGY_VERSIONS_KEYS = listOf(
            "calculatorVersion",
            "evaluatorId",
            "evaluatorMethodologyVersion",
            "metricMethodologyVersion",
            "datasetSchemaVersion",
            "walkForwardPolicyVersion",
            "governancePolicyVersion",
            "compilerVersion",
            "ledgerSchemaVersion"
        )
        val REQUIRED_AGGREGATE_RESULTS_KEYS = listOf("status")
        val REQUIRED_EXPORT_META_KEYS = listOf(
            "exportedAtMs",
            "exporterComponent",
            "sourceRecordIntegrityHash",
            "envelopeIntegrityHash",
            "protectedHoldoutObservationsExcluded",
            "rawObservationsStripped"
        )
    }
}
