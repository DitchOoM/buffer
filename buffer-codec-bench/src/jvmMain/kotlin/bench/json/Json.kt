package bench.json

import bench.mqtt.Text
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.Utf8
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.kotlinxio.asRawSink
import com.ditchoom.buffer.kotlinxio.asRawSource
import com.ditchoom.buffer.okio.asOkioSink
import com.ditchoom.buffer.okio.asOkioSource
import com.ditchoom.buffer.readText
import com.ditchoom.buffer.writeText
import com.squareup.moshi.JsonAdapter
import com.squareup.moshi.JsonClass
import com.squareup.moshi.JsonReader
import com.squareup.moshi.Moshi
import kotlinx.io.buffered
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.DecodeSequenceMode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.io.decodeSourceToSequence
import kotlinx.serialization.json.io.encodeToSink
import okio.buffer

@Serializable
@JsonClass(generateAdapter = true)
data class Address(
    val street: String,
    val city: String,
    val zip: Int,
    val lat: Double,
    val lon: Double,
)

@Serializable
@JsonClass(generateAdapter = true)
data class Order(
    val id: Long,
    val sku: String,
    val qty: Int,
    val price: Double,
    val tags: List<String>,
    val note: String? = null,
)

@Serializable
@JsonClass(generateAdapter = true)
data class Customer(
    val id: Long,
    val name: String,
    val email: String,
    val active: Boolean,
    val balance: Double,
    val score: Int,
    val createdAt: String,
    val address: Address,
    val orders: List<Order>,
    val note: String? = null,
)

private val asciiNames = listOf("Alice Smith", "Bob Jones", "Carol White")
private val cjkNames = listOf("张伟", "李娜", "王芳")
private val asciiCities = listOf("Portland", "Austin", "Boston")
private val cjkCities = listOf("東京", "北京市", "大阪")

fun customer(
    i: Int,
    text: Text,
): Customer {
    val ascii = text == Text.ASCII
    return Customer(
        id = 1_000_000L + i,
        name = (if (ascii) asciiNames else cjkNames)[i % 3],
        email = "user$i@example.com",
        active = i % 3 != 0,
        balance = (i * 37 % 100000) / 100.0 + 0.25,
        score = i % 1000,
        createdAt = "2026-12-04T10:15:30Z",
        address = Address(if (ascii) "${i + 1} Main St" else "${i + 1} 中央通り", (if (ascii) asciiCities else cjkCities)[i % 3], 10000 + i % 90000, 45.5, -122.6),
        orders =
            List(2) { j ->
                Order(i * 10L + j, "SKU-${i % 97}-$j", j + 1, 9.99 + j * 1.5, listOf("t${j}a", if (ascii) "bulk" else "批量"), if (j == 1) null else if (ascii) "leave at door" else "放在门口")
            },
        note = null,
    )
}

val JSON: Json = Json
val MOSHI: Moshi = Moshi.Builder().build()
val MOSHI_ADAPTER: JsonAdapter<Customer> = MOSHI.adapter(Customer::class.java)

/** json-io: kotlinx.serialization JSON over buffer's kotlinx-io bridge, newline-delimited stream. */
@OptIn(ExperimentalSerializationApi::class)
fun decodeIo(
    src: ReadBuffer,
    each: (Customer) -> Unit,
) {
    JSON.decodeSourceToSequence(src.asRawSource().buffered(), Customer.serializer(), DecodeSequenceMode.WHITESPACE_SEPARATED).forEach(each)
}

fun encodeIo(
    values: Array<Customer>,
    dst: WriteBuffer,
) {
    val sink = dst.asRawSink().buffered()
    for (v in values) {
        JSON.encodeToSink(Customer.serializer(), v, sink)
        sink.writeByte('\n'.code.toByte())
    }
    sink.flush()
}

/** The string floor: whole stream to one String, lines split, each decoded from its String. */
fun decodeString(
    src: ReadBuffer,
    each: (Customer) -> Unit,
) {
    val s = src.readText(src.remaining(), Utf8.Strict)
    var start = 0
    while (start < s.length) {
        var end = s.indexOf('\n', start)
        if (end < 0) end = s.length
        each(JSON.decodeFromString(Customer.serializer(), s.substring(start, end)))
        start = end + 1
    }
}

fun encodeString(
    values: Array<Customer>,
    dst: WriteBuffer,
) {
    for (v in values) {
        dst.writeText(JSON.encodeToString(Customer.serializer(), v), Utf8.Strict)
        dst.writeByte('\n'.code.toByte())
    }
}

/** Moshi (codegen adapter) over buffer's okio bridge; lenient reader takes the value stream. */
fun decodeMoshi(
    src: ReadBuffer,
    each: (Customer) -> Unit,
) {
    val reader = JsonReader.of(src.asOkioSource().buffer())
    reader.isLenient = true
    while (reader.peek() != JsonReader.Token.END_DOCUMENT) each(MOSHI_ADAPTER.fromJson(reader)!!)
}

fun encodeMoshi(
    values: Array<Customer>,
    dst: WriteBuffer,
) {
    val sink = dst.asOkioSink().buffer()
    for (v in values) {
        MOSHI_ADAPTER.toJson(sink, v)
        sink.writeByte('\n'.code)
    }
    sink.flush()
}
