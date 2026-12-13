package com.ditchoom.buffer.conformance

import kotlin.test.fail

/**
 * A minimal table-driven conformance kit for the text codecs. Same shape as the sans-io testkit tables in the socket
 * repo: every check is a [row] with a stable id; every clause of the document the table conforms to is a ledger key; a
 * clause is either covered by at least one row or is a [gap] with a reason. Nothing may be left out silently, and
 * nothing may reference a clause the ledger does not declare.
 *
 * Written against the public text API only, so the tables survive a move of the text code to its own module.
 */
class ConformanceTable(
    val name: String,
    /** The document the ledger is taken from (RFC, test file, standard section), shown in failures. */
    val source: String,
    /** Every clause of [source], by key, with its title. */
    val ledger: Map<String, String>,
) {
    private class Row(
        val id: String,
        val clause: String,
        val summary: String,
        val check: () -> Unit,
    )

    private val rows = mutableListOf<Row>()
    private val gaps = mutableMapOf<String, String>()

    val rowCount: Int get() = rows.size
    val gapCount: Int get() = gaps.size

    /** One executable check, covering [clause] of the ledger. */
    fun row(
        id: String,
        clause: String,
        summary: String,
        check: () -> Unit,
    ) {
        rows += Row(id, clause, summary, check)
    }

    /** A clause the table deliberately does not cover, and why. */
    fun gap(
        clause: String,
        reason: String,
    ) {
        require(gaps.put(clause, reason) == null) { "$name: gap for $clause declared twice" }
    }

    /** Structure only: ids unique, every clause covered or a reasoned gap, no stray references. */
    fun verifyLedger() {
        val problems = mutableListOf<String>()
        val ids = HashSet<String>()
        for (r in rows) {
            if (!ids.add(r.id)) problems += "duplicate row id ${r.id}"
            if (r.clause !in ledger) problems += "row ${r.id} covers undeclared clause ${r.clause}"
        }
        for ((clause, reason) in gaps) {
            if (clause !in ledger) problems += "gap for undeclared clause $clause"
            if (reason.length < MIN_REASON) problems += "gap for $clause has no real reason"
        }
        val covered = rows.map { it.clause }.toSet()
        for ((clause, title) in ledger) {
            if (clause !in covered && clause !in gaps) problems += "clause $clause ($title) has neither a row nor a gap"
        }
        if (problems.isNotEmpty()) fail("$name ledger ($source):\n  " + problems.joinToString("\n  "))
    }

    /** Runs every row; a failing row does not stop the others. All failures are reported, by id. */
    fun runAll() {
        val failures = mutableListOf<String>()
        for (r in rows) {
            try {
                r.check()
            } catch (
                @Suppress("TooGenericExceptionCaught") t: Throwable,
            ) {
                failures += "[${r.id}] (${r.clause} ${r.summary}) ${t::class.simpleName}: ${t.message}"
            }
        }
        println("conformance[$name] source=\"$source\" ledger=${ledger.size} rows=${rows.size} gaps=${gaps.size} failed=${failures.size}")
        if (failures.isNotEmpty()) fail("$name: ${failures.size} of ${rows.size} rows failed\n  " + failures.joinToString("\n  "))
    }

    private companion object {
        const val MIN_REASON = 12
    }
}
