package com.ditchoom.buffer.codec.test.lent

import com.ditchoom.buffer.codec.test.lent.mqtt.Mqtt5Samples
import com.ditchoom.buffer.codec.test.lent.mqtt.hex
import com.ditchoom.buffer.codec.test.lent.mqtt.toHex
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The hand-written fuzz corpus and mutator, run through both codecs: every mutated input must get
 * the same outcome (need, decoded values and canonical bytes, or the same typed failure).
 */
class LentFuzzParityTest {
    private val iterations = 20_000

    private val seeds: List<ByteArray> =
        (Mqtt5SeedCorpus.packets.map { hex(it) } + Mqtt5Samples.all().filter { it.size < 2048 })
            .filter { (it[0].toInt() and 0xFF) ushr 4 in generatedTypes }

    @Test
    fun mutatedPacketsGetTheSameOutcome() {
        var compared = 0
        var decoded = 0
        var refused = 0
        for (seed in 0 until iterations) {
            val random = Random(seed)
            val input = mutate(random, seeds)
            if (input.isNotEmpty() && (input[0].toInt() and 0xFF) ushr 4 !in generatedTypes) continue
            val oracle = oracleOutcome(input)
            assertEquals(oracle, generatedOutcome(input), "seed $seed: ${input.toHex()}")
            compared++
            if (oracle.startsWith("fail")) {
                refused++
            } else if (!oracle.startsWith("need")) {
                decoded++
            }
        }
        assertTrue(compared > iterations / 2, "compared $compared")
        assertTrue(decoded > compared / 50 && refused > compared / 10, "decoded $decoded refused $refused of $compared")
    }

    @Test
    fun randomBytesGetTheSameOutcome() {
        for (seed in 0 until iterations / 4) {
            val random = Random(seed + 1_000_000)
            val bytes = random.nextBytes(random.nextInt(0, 64))
            if (bytes.isNotEmpty() && (bytes[0].toInt() and 0xFF) ushr 4 !in generatedTypes) continue
            assertEquals(oracleOutcome(bytes), generatedOutcome(bytes), "seed $seed: ${bytes.toHex()}")
        }
    }

    private fun mutate(
        random: Random,
        seeds: List<ByteArray>,
    ): ByteArray {
        var b = seeds[random.nextInt(seeds.size)].copyOf()
        repeat(random.nextInt(1, 4)) {
            b =
                when (random.nextInt(7)) {
                    0 -> b.also { if (it.isNotEmpty()) it[random.nextInt(it.size)] = random.nextInt(256).toByte() }
                    1 ->
                        b.also {
                            if (it.isNotEmpty()) {
                                it[random.nextInt(it.size)] =
                                    (it[random.nextInt(it.size)].toInt() xor (1 shl random.nextInt(8))).toByte()
                            }
                        }
                    2 -> if (b.isEmpty()) b else b.copyOf(random.nextInt(b.size))
                    3 -> {
                        val at = random.nextInt(b.size + 1)
                        b.copyOfRange(0, at) + byteArrayOf(random.nextInt(256).toByte()) + b.copyOfRange(at, b.size)
                    }
                    4 -> {
                        if (b.size < 2) {
                            b
                        } else {
                            val at = random.nextInt(b.size)
                            b.copyOfRange(0, at) + b.copyOfRange(at + 1, b.size)
                        }
                    }
                    5 -> b.also { if (it.size > 1) it[1] = (it.size - 2 + random.nextInt(-2, 3)).toByte() }
                    else -> b + seeds[random.nextInt(seeds.size)]
                }
        }
        return b
    }
}
