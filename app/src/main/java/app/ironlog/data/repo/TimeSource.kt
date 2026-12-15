package app.ironlog.data.repo

import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton

/** Wall clock, injectable so tests can pin time. Storage is epoch millis UTC + zone id (SPEC §4). */
interface TimeSource {
    fun now(): Long
    fun zone(): ZoneId
}

@Singleton
class SystemTimeSource @Inject constructor() : TimeSource {
    override fun now(): Long = System.currentTimeMillis()
    override fun zone(): ZoneId = ZoneId.systemDefault()
}
