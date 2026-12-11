// Mocha's default 2 s per test is a timing budget, not a check: WireSizeTest's composition laws walk 3000 random
// sizes, slow in a browser where Kotlin/JS emulates the Long under WireSize. Same 10 s node gets in build.gradle.kts.
config.client = config.client || {}
config.client.mocha = config.client.mocha || {}
config.client.mocha.timeout = 10000
