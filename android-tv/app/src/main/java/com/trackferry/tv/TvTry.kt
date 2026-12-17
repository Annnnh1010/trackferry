package com.trackferry.tv

import kotlin.coroutines.cancellation.CancellationException

/** 和 runCatching { }.getOrNull() 一样出错给 null，但协程被取消时照样往外抛，不把取消吞掉。 */
internal inline fun <T> orNull(block: () -> T): T? = try { block() } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
