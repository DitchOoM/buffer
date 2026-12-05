package fp.app
import com.ditchoom.buffer.*
fun probe(n: Int, s: String): String {
    val b = BufferFactory.Default.allocate(64)
    b.writeInt(n); b.writeLong(n.toLong()); b.writeByte(1); b.writeShort(2)
    b.resetForRead()
    return s + (b.readInt() + b.readLong() + b.readByte() + b.readShort())
}
