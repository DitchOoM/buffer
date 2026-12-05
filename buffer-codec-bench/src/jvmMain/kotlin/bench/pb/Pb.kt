package bench.pb

import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.Utf8
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.codec.UnsignedVarIntCodec
import com.ditchoom.buffer.codec.annotations.Count
import com.ditchoom.buffer.codec.annotations.LengthPrefixed
import com.ditchoom.buffer.codec.annotations.ProtocolMessage
import com.ditchoom.buffer.codec.annotations.UseCodec
import com.ditchoom.buffer.readText
import com.ditchoom.buffer.utf8Size
import com.ditchoom.buffer.writeText
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoIntegerType
import kotlinx.serialization.protobuf.ProtoNumber
import kotlinx.serialization.protobuf.ProtoPacked
import kotlinx.serialization.protobuf.ProtoType

// ---- buffer-codec: the same information as bench.proto's Order, in a FIXED field order ---------
// buffer-codec has no tag-numbered, order-independent schema (no protobuf wire format): this is the
// closest it can express, and it is NOT protobuf wire-compatible. It shows what buffer-codec's
// generated code costs for a protobuf-SHAPED message (varints, nested message, repeated, strings).

@ProtocolMessage
data class BcItem(
    val sku: Int,
    @UseCodec(UnsignedVarIntCodec::class) val qty: UInt,
    val priceMicros: Long,
    @LengthPrefixed val name: String,
)

@ProtocolMessage
data class BcAddress(
    @LengthPrefixed val street: String,
    @LengthPrefixed val city: String,
    @UseCodec(UnsignedVarIntCodec::class) val zip: UInt,
)

@ProtocolMessage
data class BcTag(
    @UseCodec(UnsignedVarIntCodec::class) val v: UInt,
)

@ProtocolMessage
data class BcOrder(
    val id: Long,
    val flags: Int,
    val status: Int,
    val createdMs: Long,
    @LengthPrefixed val customer: String,
    val shipTo: BcAddress,
    @Count val items: List<BcItem>,
    @Count val tags: List<BcTag>,
)

// ---- kotlinx.serialization ProtoBuf model ------------------------------------------------------

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class KpItem(
    @ProtoNumber(1) val sku: Int = 0,
    @ProtoNumber(2) val qty: Int = 0,
    @ProtoNumber(3) @ProtoType(ProtoIntegerType.SIGNED) val priceMicros: Long = 0,
    @ProtoNumber(4) val name: String = "",
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class KpAddress(
    @ProtoNumber(1) val street: String = "",
    @ProtoNumber(2) val city: String = "",
    @ProtoNumber(3) val zip: Int = 0,
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class KpOrder(
    @ProtoNumber(1) val id: Long = 0,
    @ProtoNumber(2) @ProtoType(ProtoIntegerType.FIXED) val flags: Int = 0,
    @ProtoNumber(3) val status: Int = 0,
    @ProtoNumber(4) val createdMs: Long = 0,
    @ProtoNumber(5) val customer: String = "",
    @ProtoNumber(6) val shipTo: KpAddress? = null,
    @ProtoNumber(7) val items: List<KpItem> = emptyList(),
    @ProtoNumber(8) @ProtoPacked val tags: List<Int> = emptyList(),
)

// ---- hand-written protobuf WIRE reader/writer over ReadBuffer (the floor a generated zero-copy
// protobuf on buffer could reach), producing the same Bc* objects --------------------------------

object HandPb {
    private fun varint(b: ReadBuffer): Long {
        var result = 0L
        var shift = 0
        while (shift < 64) {
            val x = b.readByte().toInt()
            result = result or ((x and 0x7F).toLong() shl shift)
            if (x and 0x80 == 0) return result
            shift += 7
        }
        error("malformed varint")
    }

    private fun varint32(b: ReadBuffer): Int = varint(b).toInt()

    private fun skip(
        b: ReadBuffer,
        tag: Int,
    ) {
        when (tag and 7) {
            0 -> varint(b)
            1 -> b.position(b.position() + 8)
            2 -> b.position(b.position() + varint32(b))
            5 -> b.position(b.position() + 4)
            else -> error("wire type ${tag and 7}")
        }
    }

    private fun string(b: ReadBuffer): String = b.readText(varint32(b), Utf8.Strict)

    private fun item(
        b: ReadBuffer,
        end: Int,
    ): BcItem {
        var sku = 0
        var qty = 0u
        var price = 0L
        var name = ""
        while (b.position() < end) {
            val tag = varint32(b)
            when (tag) {
                0x08 -> sku = varint32(b)
                0x10 -> qty = varint32(b).toUInt()
                0x18 -> price = varint(b).let { (it ushr 1) xor -(it and 1) }
                0x22 -> name = string(b)
                else -> skip(b, tag)
            }
        }
        return BcItem(sku, qty, price, name)
    }

    private fun address(
        b: ReadBuffer,
        end: Int,
    ): BcAddress {
        var street = ""
        var city = ""
        var zip = 0u
        while (b.position() < end) {
            val tag = varint32(b)
            when (tag) {
                0x0A -> street = string(b)
                0x12 -> city = string(b)
                0x18 -> zip = varint32(b).toUInt()
                else -> skip(b, tag)
            }
        }
        return BcAddress(street, city, zip)
    }

    /** Reads one length-delimited Order (varint length, then the message). */
    fun decodeDelimited(b: ReadBuffer): BcOrder {
        val end = varint32(b) + b.position()
        var id = 0L
        var flags = 0
        var status = 0
        var created = 0L
        var customer = ""
        var shipTo = EMPTY_ADDRESS
        val items = ArrayList<BcItem>(4)
        val tags = ArrayList<BcTag>(4)
        while (b.position() < end) {
            val tag = varint32(b)
            when (tag) {
                0x08 -> id = varint(b)
                0x15 -> flags = Integer.reverseBytes(b.readInt())
                0x18 -> status = varint32(b)
                0x20 -> created = varint(b)
                0x2A -> customer = string(b)
                0x32 -> {
                    val n = varint32(b)
                    shipTo = address(b, b.position() + n)
                }
                0x3A -> {
                    val n = varint32(b)
                    items.add(item(b, b.position() + n))
                }
                0x42 -> {
                    val e = varint32(b) + b.position()
                    while (b.position() < e) tags.add(BcTag(varint32(b).toUInt()))
                }
                0x40 -> tags.add(BcTag(varint32(b).toUInt()))
                else -> skip(b, tag)
            }
        }
        return BcOrder(id, flags, status, created, customer, shipTo, items, tags)
    }

    private val EMPTY_ADDRESS = BcAddress("", "", 0u)

    private fun putVarint(
        b: WriteBuffer,
        value: Long,
    ) {
        var v = value
        while (v and 0x7FL.inv() != 0L) {
            b.writeByte(((v and 0x7F) or 0x80).toByte())
            v = v ushr 7
        }
        b.writeByte(v.toByte())
    }

    private fun varintSize(value: Long): Int {
        var v = value
        var n = 1
        while (v and 0x7FL.inv() != 0L) {
            v = v ushr 7
            n++
        }
        return n
    }

    private fun strSize(s: String): Int {
        val n = s.utf8Size()
        return varintSize(n.toLong()) + n
    }

    private fun putStr(
        b: WriteBuffer,
        tag: Int,
        s: String,
    ) {
        if (s.isEmpty()) return
        b.writeByte(tag.toByte())
        putVarint(b, s.utf8Size().toLong())
        b.writeText(s, Utf8.Strict)
    }

    private fun itemSize(i: BcItem): Int =
        (if (i.sku != 0) 1 + varintSize(i.sku.toLong()) else 0) +
            (if (i.qty != 0u) 1 + varintSize(i.qty.toLong()) else 0) +
            (if (i.priceMicros != 0L) 1 + varintSize((i.priceMicros shl 1) xor (i.priceMicros shr 63)) else 0) +
            (if (i.name.isNotEmpty()) 1 + strSize(i.name) else 0)

    private fun addressSize(a: BcAddress): Int =
        (if (a.street.isNotEmpty()) 1 + strSize(a.street) else 0) +
            (if (a.city.isNotEmpty()) 1 + strSize(a.city) else 0) +
            (if (a.zip != 0u) 1 + varintSize(a.zip.toLong()) else 0)

    private fun tagsSize(o: BcOrder): Int {
        var n = 0
        for (t in o.tags) n += varintSize(t.v.toLong())
        return n
    }

    fun orderSize(o: BcOrder): Int {
        var n = 0
        if (o.id != 0L) n += 1 + varintSize(o.id)
        if (o.flags != 0) n += 5
        if (o.status != 0) n += 1 + varintSize(o.status.toLong())
        if (o.createdMs != 0L) n += 1 + varintSize(o.createdMs)
        if (o.customer.isNotEmpty()) n += 1 + strSize(o.customer)
        val a = addressSize(o.shipTo)
        n += 1 + varintSize(a.toLong()) + a
        for (i in o.items) {
            val s = itemSize(i)
            n += 1 + varintSize(s.toLong()) + s
        }
        if (o.tags.isNotEmpty()) {
            val t = tagsSize(o)
            n += 1 + varintSize(t.toLong()) + t
        }
        return n
    }

    /** Writes one length-delimited Order: sizes are computed first, so nothing is back-patched. */
    fun encodeDelimited(
        o: BcOrder,
        b: WriteBuffer,
    ) {
        putVarint(b, orderSize(o).toLong())
        if (o.id != 0L) {
            b.writeByte(0x08)
            putVarint(b, o.id)
        }
        if (o.flags != 0) {
            b.writeByte(0x15)
            b.writeInt(Integer.reverseBytes(o.flags))
        }
        if (o.status != 0) {
            b.writeByte(0x18)
            putVarint(b, o.status.toLong())
        }
        if (o.createdMs != 0L) {
            b.writeByte(0x20)
            putVarint(b, o.createdMs)
        }
        putStr(b, 0x2A, o.customer)
        b.writeByte(0x32)
        putVarint(b, addressSize(o.shipTo).toLong())
        putStr(b, 0x0A, o.shipTo.street)
        putStr(b, 0x12, o.shipTo.city)
        if (o.shipTo.zip != 0u) {
            b.writeByte(0x18)
            putVarint(b, o.shipTo.zip.toLong())
        }
        for (i in o.items) {
            b.writeByte(0x3A)
            putVarint(b, itemSize(i).toLong())
            if (i.sku != 0) {
                b.writeByte(0x08)
                putVarint(b, i.sku.toLong())
            }
            if (i.qty != 0u) {
                b.writeByte(0x10)
                putVarint(b, i.qty.toLong())
            }
            if (i.priceMicros != 0L) {
                b.writeByte(0x18)
                putVarint(b, (i.priceMicros shl 1) xor (i.priceMicros shr 63))
            }
            putStr(b, 0x22, i.name)
        }
        if (o.tags.isNotEmpty()) {
            b.writeByte(0x42)
            putVarint(b, tagsSize(o).toLong())
            for (t in o.tags) putVarint(b, t.v.toLong())
        }
    }
}
