package com.ditchoom.buffer.codec.processor

import com.ditchoom.buffer.codec.processor.wire.WireProcessor
import com.google.devtools.ksp.processing.Resolver
import com.google.devtools.ksp.processing.SymbolProcessor
import com.google.devtools.ksp.processing.SymbolProcessorEnvironment
import com.google.devtools.ksp.processing.SymbolProcessorProvider
import com.google.devtools.ksp.symbol.KSAnnotated

class ProtocolMessageProcessorProvider : SymbolProcessorProvider {
    override fun create(environment: SymbolProcessorEnvironment): SymbolProcessor {
        val messages = ProtocolMessageProcessor(environment.codeGenerator, environment.logger)
        val wire = WireProcessor(environment.codeGenerator, environment.logger)
        return object : SymbolProcessor {
            override fun process(resolver: Resolver): List<KSAnnotated> = wire.process(resolver) + messages.process(resolver)

            override fun finish() {
                wire.finish()
                messages.finish()
            }

            override fun onError() {
                wire.onError()
                messages.onError()
            }
        }
    }
}
