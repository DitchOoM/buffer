package com.ditchoom.buffer.pool

import kotlin.experimental.ExperimentalNativeApi

@OptIn(ExperimentalNativeApi::class)
internal actual val rawPoolChecks: Boolean = Platform.isDebugBinary
