package com.example.util

import kotlinx.coroutines.CancellationException

/**
 * Rethrows [CancellationException] immediately so structured concurrency (`viewModelScope`,
 * `CoroutineScope`, `WorkManager`) is never silently swallowed by broad `catch (e: Exception)`
 * handlers inside `suspend` functions.
 */
inline fun rethrowIfCancellation(throwable: Throwable) {
    if (throwable is CancellationException) {
        throw throwable
    }
}

/**
 * Cancellation-safe equivalent of [runCatching] for `suspend` blocks: always rethrows
 * [CancellationException] while wrapping all other [Exception]s into [Result.failure].
 */
suspend inline fun <T> runSuspendCatching(crossinline block: suspend () -> T): Result<T> {
    return try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }
}
