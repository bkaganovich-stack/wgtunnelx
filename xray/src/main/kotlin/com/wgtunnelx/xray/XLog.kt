package com.wgtunnelx.xray

import co.touchlab.kermit.Logger

/**
 * Logging for the WG Tunnel X code, on top of Kermit, which WG Tunnel uses since 5.13 (it used
 * Timber before). Keeps the Timber-style calls the fork was written with: a tag, a format string
 * with `%s`/`%d` arguments, and an optional throwable first.
 *
 *     XLog.tag("WgxRouting").i("Stopping tunnel %d", id)
 *     XLog.tag(TAG).e(error, "Routing failed to start")
 */
object XLog {
    /** Tag for the few calls that never had their own. */
    private const val DEFAULT_TAG = "WgxXray"

    fun tag(tag: String) = Tagged(Logger.withTag(tag))

    private val default = Tagged(Logger.withTag(DEFAULT_TAG))

    fun i(message: String, vararg args: Any?) = default.i(message, *args)

    fun w(message: String, vararg args: Any?) = default.w(message, *args)

    fun w(t: Throwable, message: String, vararg args: Any?) = default.w(t, message, *args)

    fun e(t: Throwable, message: String, vararg args: Any?) = default.e(t, message, *args)

    class Tagged internal constructor(private val log: Logger) {
        fun d(message: String, vararg args: Any?) = log.d { format(message, args) }

        fun i(message: String, vararg args: Any?) = log.i { format(message, args) }

        fun w(message: String, vararg args: Any?) = log.w { format(message, args) }

        fun w(t: Throwable, message: String, vararg args: Any?) =
            log.w(t) { format(message, args) }

        fun e(message: String, vararg args: Any?) = log.e { format(message, args) }

        fun e(t: Throwable, message: String, vararg args: Any?) =
            log.e(t) { format(message, args) }
    }

    private fun format(message: String, args: Array<out Any?>): String =
        if (args.isEmpty()) message else message.format(*args)
}
