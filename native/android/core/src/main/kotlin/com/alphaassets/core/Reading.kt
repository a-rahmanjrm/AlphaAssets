package com.alphaassets.core

import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonNamingStrategy
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonUnquotedLiteral

/**
 * How the app reads the server's JSON. Unknown fields are fine. A shape it can't read is an error, never a zero: amounts
 * that must be there have no default, those that may be unknown are null.
 */
@OptIn(ExperimentalSerializationApi::class)
val Answers = Json { ignoreUnknownKeys = true; coerceInputValues = true; namingStrategy = JsonNamingStrategy.SnakeCase }

/** Money and percents: read from the number's own text, never through a binary float. */
typealias Amount = @Serializable(with = AmountText::class) BigDecimal

/** true/false, which some answers write as 1/0, or as the number of what is there. */
typealias Flag = @Serializable(with = FlagText::class) Boolean

/** A date, or null where the server writes an empty text. */
typealias Day = @Serializable(with = DayText::class) LocalDate?

/** A month like "2026-12", or null where the server writes an empty text. */
typealias Month = @Serializable(with = MonthText::class) YearMonth?

object AmountText : KSerializer<BigDecimal> {
    override val descriptor = PrimitiveSerialDescriptor("Amount", PrimitiveKind.STRING)
    override fun deserialize(decoder: Decoder): BigDecimal =
        primitive(decoder).content.toBigDecimalOrNull() ?: throw SerializationException("Not a number")

    @OptIn(ExperimentalSerializationApi::class)
    override fun serialize(encoder: Encoder, value: BigDecimal) = (encoder as JsonEncoder).encodeJsonElement(JsonUnquotedLiteral(value.toPlainString()))
}

object FlagText : KSerializer<Boolean> {
    override val descriptor = PrimitiveSerialDescriptor("Flag", PrimitiveKind.STRING)
    override fun deserialize(decoder: Decoder): Boolean = when (val text = primitive(decoder).content) {
        "true", "1", "1.0" -> true
        "false", "0", "0.0" -> false
        else -> text.toBigDecimalOrNull()?.let { it.signum() != 0 } ?: throw SerializationException("Not a yes or no: ${text.length} characters")
    }
    override fun serialize(encoder: Encoder, value: Boolean) = encoder.encodeBoolean(value)
}

object DayText : KSerializer<LocalDate?> {
    override val descriptor = PrimitiveSerialDescriptor("Day", PrimitiveKind.STRING)
    override fun deserialize(decoder: Decoder): LocalDate? = (decoder as JsonDecoder).decodeJsonElement().let { if (it is JsonPrimitive && it !is JsonNull) Days.read(it.content) else null }
    @OptIn(ExperimentalSerializationApi::class)
    override fun serialize(encoder: Encoder, value: LocalDate?) = encoder.encodeString(value?.toString() ?: "")
}

object MonthText : KSerializer<YearMonth?> {
    override val descriptor = PrimitiveSerialDescriptor("Month", PrimitiveKind.STRING)
    override fun deserialize(decoder: Decoder): YearMonth? = (decoder as JsonDecoder).decodeJsonElement().let { if (it is JsonPrimitive && it !is JsonNull) Days.month(it.content) else null }
    @OptIn(ExperimentalSerializationApi::class)
    override fun serialize(encoder: Encoder, value: YearMonth?) = encoder.encodeString(value?.toString() ?: "")
}

private fun primitive(decoder: Decoder): JsonPrimitive =
    ((decoder as JsonDecoder).decodeJsonElement() as? JsonPrimitive)?.takeIf { it !is JsonNull } ?: throw SerializationException("A value is missing")

/** The body of a change. Amounts go out as the exact number that was typed. */
fun body(vararg fields: Pair<String, Any?>): JsonObject = JsonObject(fields.associate { (name, value) -> name to element(value) })

@OptIn(ExperimentalSerializationApi::class)
private fun element(value: Any?): JsonElement = when (value) {
    null -> JsonNull
    is JsonElement -> value
    is BigDecimal -> JsonUnquotedLiteral(value.toPlainString())
    is Number -> JsonPrimitive(value)
    is Boolean -> JsonPrimitive(value)
    is Map<*, *> -> JsonObject(value.entries.associate { (k, v) -> k.toString() to element(v) })
    is Iterable<*> -> JsonArray(value.map(::element))
    else -> JsonPrimitive(value.toString())
}
