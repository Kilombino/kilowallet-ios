package com.kilombino.kilowallet.core.wallet

import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * One at a time for anything that signs or sends (as Android 1.8.1): a second tap asking for the same kind of spend
 * while one is under way does nothing, instead of signing a second, conflicting transaction.
 */
@OptIn(ExperimentalAtomicApi::class)
object SpendGuard {
    private val busy = AtomicReference(emptySet<String>())

    fun begin(key: String): Boolean {
        while (true) {
            val now = busy.load()
            if (key in now) return false
            if (busy.compareAndSet(now, now + key)) return true
        }
    }

    fun end(key: String) {
        while (true) {
            val now = busy.load()
            if (busy.compareAndSet(now, now - key)) return
        }
    }

    fun isBusy(key: String): Boolean = key in busy.load()

    suspend fun <T> once(key: String, block: suspend () -> T): T? {
        if (!begin(key)) return null
        try { return block() } finally { end(key) }
    }

    fun launch(scope: CoroutineScope, key: String, block: suspend CoroutineScope.() -> Unit): Job? {
        if (!begin(key)) return null
        return try { scope.launch(block = block).also { it.invokeOnCompletion { end(key) } } }
        catch (e: Throwable) { end(key); throw e }
    }
}
