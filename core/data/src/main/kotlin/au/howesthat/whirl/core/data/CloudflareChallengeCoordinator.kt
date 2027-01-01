package au.howesthat.whirl.core.data

import au.howesthat.whirl.core.network.ChallengeSolver
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

/**
 * Coordinates interactive Cloudflare challenge solving between network callers and the foreground UI.
 *
 * - If no UI is attached (e.g. a background WorkManager poll), [solve] returns `false` immediately.
 * - Concurrent challenged requests coalesce behind a single prompt and share its outcome.
 */
@Singleton
class CloudflareChallengeCoordinator @Inject constructor() : ChallengeSolver {

    data class ChallengeRequest(val url: String, val onResult: (Boolean) -> Unit)

    private val mutex = Mutex()
    private val generation = AtomicInteger(0)
    private val uiAvailable = AtomicBoolean(false)

    @Volatile
    private var lastSolved = false

    private val _pending = MutableStateFlow<ChallengeRequest?>(null)
    val pending: StateFlow<ChallengeRequest?> = _pending.asStateFlow()

    fun setUiAvailable(available: Boolean) {
        uiAvailable.set(available)
        if (!available) {
            _pending.getAndUpdate { null }?.onResult(false)
        }
    }

    override suspend fun solve(url: HttpUrl): Boolean {
        if (!uiAvailable.get()) return false
        val before = generation.get()
        return mutex.withLock {
            if (generation.get() != before) return@withLock lastSolved
            if (!uiAvailable.get()) return@withLock false
            val solved = suspendCancellableCoroutine { cont ->
                val completed = AtomicBoolean(false)
                lateinit var req: ChallengeRequest
                req = ChallengeRequest(url.toString()) { ok ->
                    if (completed.compareAndSet(false, true)) {
                        _pending.compareAndSet(req, null)
                        if (cont.isActive) cont.resume(ok)
                    }
                }
                _pending.value = req
                cont.invokeOnCancellation {
                    completed.set(true)
                    _pending.compareAndSet(req, null)
                }
            }
            lastSolved = solved
            generation.incrementAndGet()
            solved
        }
    }
}
