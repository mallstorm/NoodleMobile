package pro.noodle.cinema.adapters

import kotlinx.coroutines.CancellationException
import pro.noodle.cinema.adapters.contract.AdapterError
import pro.noodle.cinema.adapters.contract.AdapterResult
import pro.noodle.cinema.core.net.AdapterException

/** Runs [block], converting transport/parse failures into typed results. Cancellation always propagates. */
suspend inline fun <T> guarded(block: () -> AdapterResult<T>): AdapterResult<T> = try {
    block()
} catch (e: CancellationException) {
    throw e
} catch (e: AdapterException) {
    AdapterResult.Failure(e.error)
} catch (e: Exception) {
    AdapterResult.Failure(AdapterError.ParseError(e.message ?: e.javaClass.simpleName))
}
