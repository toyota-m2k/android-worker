package io.github.toyota32k.utils.worker

import io.github.toyota32k.logger.UtLog

/**
 * ライブラリ共通のロガー（各 Worker の companion object の logger から参照する）
 */
internal val workerLogger = UtLog("WK", null, "io.github.toyota32k.utils.worker.")
