package de.sparkarmy.data.cache

import com.github.benmanes.caffeine.cache.Caffeine
import com.github.benmanes.caffeine.cache.Scheduler
import kotlinx.coroutines.runBlocking
import java.time.Duration
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.withLock


/**
 * Changed: entries are deleted after [maxAge], as they contain personal data (GDPR). The scheduler
 * makes that happen on time, by default Caffeine only cleans up when the cache is used.
 */
abstract class CacheView<K : Any, V>(maximumSize: Long, maxAge: Duration = Duration.ofHours(1)) {
    private val lock = ReentrantReadWriteLock()
    private val cache = Caffeine.newBuilder()
        .maximumSize(maximumSize)
        .expireAfterWrite(maxAge)
        .scheduler(Scheduler.systemScheduler())
        .build<K, V>()

    protected abstract suspend fun load(key: K): V?

    protected fun put(key: K, value: V & Any) = write {
        cache.put(key, value)
    }

    /** Added: forgets an entry, e.g. when the data of a user is erased. */
    fun remove(key: K) = write {
        cache.invalidate(key)
    }

    context(_: CacheManager)
    operator fun set(key: K, value: V & Any) = put(key, value)

    operator fun contains(key: K): Boolean = read {
        cache.getIfPresent(key) != null
    }

    suspend fun getById(key: K): V? {
        read {
            val cached = cache.getIfPresent(key)
            if (cached != null) return cached
        }

        val loaded = load(key) ?: return null
        put(key, loaded)
        return loaded
    }

    fun getByIdBlocking(key: K): V? = runBlocking { getById(key) }

    private inline fun <T> read(action: () -> T): T = lock.readLock().withLock(action)
    private inline fun <T> write(action: () -> T): T = lock.writeLock().withLock(action)
}

interface CacheManager