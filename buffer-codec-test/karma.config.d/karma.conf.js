// Same per-test budget as the root project: the multi-MiB agreement cases exceed karma's 2 s default.
config.client = config.client || {}
config.client.mocha = config.client.mocha || {}
config.client.mocha.timeout = 10000
config.browserNoActivityTimeout = 10000
config.browserDisconnectTimeout = 10000
