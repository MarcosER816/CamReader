package com.motionscout.gallery

import com.motionscout.detect.AppClass

/** Phase 7 (D-050): [SeenGallery]'s entries in Room (one row per captured object, per session). */
class RoomGalleryStore(private val db: SeenDatabase) : GalleryStore {
    override fun load(session: Long): List<Seen> = db.seen().bySession(session).mapNotNull { r ->
        val fam = runCatching { ClassFamily.valueOf(r.family) }.getOrNull() ?: return@mapNotNull null
        Seen(r.key, r.session, r.trackId, fam, runCatching { AppClass.valueOf(r.cls) }.getOrDefault(AppClass.OTHER),
            r.embedding.takeIf { it.isNotEmpty() }?.let(Vec::fromBytes), r.samples, r.cx, r.cy, r.w, r.h, r.vx, r.vy,
            r.lastTimeNs, false, r.capturedFile, r.capturedWallMs)
    }

    override fun save(s: Seen) = db.seen().put(toEntity(s))
    override fun clear(session: Long) { db.seen().clearSession(session) }

    companion object {
        fun toEntity(s: Seen) = SeenEntity(s.key, s.session, s.trackId, s.family.name, s.cls.name, s.embedding?.let(Vec::toBytes) ?: ByteArray(0),
            s.samples, s.cx, s.cy, s.w, s.h, s.vx, s.vy, s.lastTimeNs, s.capturedFile, s.capturedWallMs)
    }
}

/**
 * Writes on [executor] (Room must not run on the main or motion thread); [load] runs where it is called (call it on
 * [executor] too). Rows are copied when queued, so later changes to an entry do not race the write.
 */
class AsyncGalleryStore(private val inner: GalleryStore, private val executor: java.util.concurrent.Executor, private val onError: (String) -> Unit = {}) : GalleryStore {
    override fun load(session: Long): List<Seen> = inner.load(session)
    override fun save(s: Seen) {
        val copy = Seen(s.key, s.session, s.trackId, s.family, s.cls, s.embedding?.copyOf(), s.samples, s.cx, s.cy, s.w, s.h, s.vx, s.vy,
            s.lastTimeNs, s.positionKnown, s.capturedFile, s.capturedWallMs)
        executor.execute { try { inner.save(copy) } catch (e: Exception) { onError("save: ${e.javaClass.simpleName}: ${e.message}") } }
    }
    override fun clear(session: Long) = executor.execute { try { inner.clear(session) } catch (e: Exception) { onError("clear: ${e.javaClass.simpleName}: ${e.message}") } }
}
