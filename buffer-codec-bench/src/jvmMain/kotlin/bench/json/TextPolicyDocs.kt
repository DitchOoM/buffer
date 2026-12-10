package bench.json

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** The same strings as a sealed list (checked by a pre-pass) and as a plain list (checked by the wrapper). */
@Serializable
sealed interface Msg

@Serializable
@SerialName("note")
data class Note(
    val text: String,
    val tags: List<String>,
) : Msg

@Serializable
data class SealedBatch(
    val items: List<Msg>,
)

@Serializable
data class PlainNote(
    val text: String,
    val tags: List<String>,
)

@Serializable
data class PlainBatch(
    val items: List<PlainNote>,
)

fun noteTexts(
    count: Int,
    multibyte: Boolean,
): List<Pair<String, List<String>>> =
    List(count) {
        val text = if (multibyte) "传感器/七号楼/三层/十二号房间/温度 $it" else "sensors/building-7/floor-3/room-12/temperature $it"
        text to List(3) { tag -> if (multibyte) "标签$tag" else "tag-$tag" }
    }
