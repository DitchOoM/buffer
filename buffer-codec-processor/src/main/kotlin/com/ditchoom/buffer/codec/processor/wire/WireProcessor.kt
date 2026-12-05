package com.ditchoom.buffer.codec.processor.wire

import com.google.devtools.ksp.processing.CodeGenerator
import com.google.devtools.ksp.processing.Dependencies
import com.google.devtools.ksp.processing.KSPLogger
import com.google.devtools.ksp.processing.Resolver
import com.google.devtools.ksp.processing.SymbolProcessor
import com.google.devtools.ksp.symbol.KSAnnotated
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.symbol.KSType

/**
 * Generates lent-head codecs from `com.ditchoom.buffer.codec.wire` schemas: one frames object per
 * `@Frame` root, a head and codec object (or a kinds enum, or an owned class) per `@Packet`
 * schema, and an owned class per `@TagBlock`. Runs once, in the first round.
 */
class WireProcessor(
    private val codeGenerator: CodeGenerator,
    private val logger: KSPLogger,
) : SymbolProcessor {
    private var done = false

    override fun process(resolver: Resolver): List<KSAnnotated> {
        if (done) return emptyList()
        done = true
        val analyzer = WireAnalyzer(logger)
        val roots =
            resolver
                .getSymbolsWithAnnotation("$WIRE.Frame")
                .filterIsInstance<KSClassDeclaration>()
                .associate { it.qualifiedName!!.asString() to analyzer.root(it) }
        if (roots.isEmpty()) return emptyList()

        fun rootOf(
            decl: KSClassDeclaration,
            annotation: String,
        ): RootM? {
            val a = analyzer.annotation(decl, annotation) ?: return null
            val of = (analyzer.arg(a, "of") as KSType).declaration.qualifiedName!!.asString()
            return roots[of] ?: run {
                logger.error("${decl.simpleName.asString()}: @$annotation(of = $of) names no @Frame", decl)
                null
            }
        }

        analyzer.contracts(resolver.getSymbolsWithAnnotation("$WIRE.WireContract").filterIsInstance<KSClassDeclaration>())
        val blocksBySchema = LinkedHashMap<String, BlockM>()
        for (decl in resolver.getSymbolsWithAnnotation("$WIRE.TagBlock").filterIsInstance<KSClassDeclaration>()) {
            val root = rootOf(decl, "TagBlock") ?: continue
            val block = analyzer.block(decl, root)
            root.blocks += block
            blocksBySchema[decl.qualifiedName!!.asString()] = block
        }
        for (decl in resolver.getSymbolsWithAnnotation("$WIRE.TagSpace").filterIsInstance<KSClassDeclaration>()) {
            val root = rootOf(decl, "TagSpace") ?: continue
            analyzer.space(decl, root)
        }
        for (decl in resolver.getSymbolsWithAnnotation("$WIRE.Packet").filterIsInstance<KSClassDeclaration>()) {
            val root = rootOf(decl, "Packet") ?: continue
            analyzer.packet(decl, root, blocksBySchema)?.let { root.packets += it }
        }
        if (analyzer.failed) return emptyList()

        for (root in roots.values) {
            for (block in root.blocks) for (tag in block.tags) root.spaceTags.putIfAbsent(tag.id, tag.kind)
            val deps = Dependencies(aggregating = true, *analyzer.sources(root).toTypedArray())
            write(deps, root.pkg, root.framesName, WireEmitter.frames(root))
            for (block in root.blocks) write(deps, root.pkg, block.name, WireEmitter.block(block))
            for (packet in root.packets) write(deps, root.pkg, packet.codecName, WireEmitter.packet(packet))
        }
        return emptyList()
    }

    private fun write(
        deps: Dependencies,
        pkg: String,
        name: String,
        text: String,
    ) {
        codeGenerator.createNewFile(deps, pkg, name).bufferedWriter().use { it.write(text) }
    }
}
