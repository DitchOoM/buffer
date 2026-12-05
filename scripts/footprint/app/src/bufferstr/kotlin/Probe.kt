package fp.app
import com.ditchoom.buffer.*
fun probe(n: Int, s: String): String {
    val b = BufferFactory.Default.allocate(64 + s.length * 4)
    b.writeInt(n); b.writeText(s, Utf8.Lenient)
    val written = b.position()
    b.resetForRead()
    return "" + b.readInt() + b.readText(written - 4, Utf8.Lenient)
}
