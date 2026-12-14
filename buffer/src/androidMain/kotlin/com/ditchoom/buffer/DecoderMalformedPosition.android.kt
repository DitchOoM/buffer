package com.ditchoom.buffer

// ART (reports its VM as "Dalvik") has ICU decoders that consume a malformed region. The androidMain code also runs on
// a plain JDK under the host unit tests, whose decoders report it at its start.
internal actual val decoderReportsMalformedAtItsStart: Boolean = System.getProperty("java.vm.name") != "Dalvik"
