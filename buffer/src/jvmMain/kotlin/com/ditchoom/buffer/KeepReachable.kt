package com.ditchoom.buffer

import java.lang.ref.Reference

@PublishedApi
internal actual fun keepReachable(owner: Any) = Reference.reachabilityFence(owner)
