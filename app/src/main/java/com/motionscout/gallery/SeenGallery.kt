package com.motionscout.gallery

import com.motionscout.detect.AppClass
import kotlinx.serialization.Serializable
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Phase 7 (D-050): the families a match must share. The detector may call one object by neighbouring names over time
 * (a car, then a truck); a family groups the names it swaps between. [of] gives UNKNOWN no family, so a known
 * family seen earlier on the track is kept; [UNKNOWN] is for a track that never had one (review D-053: unknown movers
 * are captured, so they must be deduplicated too, among themselves).
 */
enum class ClassFamily {
    PERSON, VEHICLE, ANIMAL, BIRD, AIRCRAFT, WATERCRAFT, OTHER, UNKNOWN;

    companion object {
        fun of(c: AppClass?): ClassFamily? = when (c) {
            AppClass.PERSON -> PERSON
            AppClass.CAR, AppClass.BICYCLE, AppClass.MOTORCYCLE, AppClass.BUS, AppClass.TRUCK, AppClass.TRAILER -> VEHICLE
            AppClass.DOG, AppClass.CAT, AppClass.OTHER_ANIMAL, AppClass.FISH -> ANIMAL
            AppClass.BIRD -> BIRD
            AppClass.AIRPLANE, AppClass.HELICOPTER, AppClass.DRONE -> AIRCRAFT
            AppClass.BOAT -> WATERCRAFT
            AppClass.FLOATING_PLANT, AppClass.OTHER -> OTHER
            AppClass.UNKNOWN, null -> null
        }
    }
}

object Vec {
    fun normalized(v: FloatArray): FloatArray {
        var s = 0.0
        for (x in v) s += x.toDouble() * x
        val n = sqrt(s)
        if (n < 1e-12) return v.copyOf()
        return FloatArray(v.size) { (v[it] / n).toFloat() }
    }

    /** Cosine of two L2-normalised vectors (their dot product). */
    fun cosine(a: FloatArray, b: FloatArray): Double {
        require(a.size == b.size) { "sizes ${a.size} vs ${b.size}" }
        var s = 0.0
        for (i in a.indices) s += a[i].toDouble() * b[i]
        return s
    }

    fun toBytes(v: FloatArray): ByteArray = java.nio.ByteBuffer.allocate(4 * v.size).order(java.nio.ByteOrder.LITTLE_ENDIAN).also { b -> v.forEach { b.putFloat(it) } }.array()
    fun fromBytes(b: ByteArray): FloatArray { val bb = java.nio.ByteBuffer.wrap(b).order(java.nio.ByteOrder.LITTLE_ENDIAN); return FloatArray(b.size / 4) { bb.getFloat() } }
}

data class GalleryConfig(
    /**
     * Cosine of the averaged embeddings at or above which two tracks may be one object. Measured on the public clips
     * (models/embed_study.py, D-050; 33 vehicle tracks): at 0.75 the halves of one track match in 79 %, different
     * vehicles in 1.8 % (5.6 % within one clip). The spatio-temporal gate below removes most of the rest.
     */
    val minCosine: Double = 0.75,
    /** Crops averaged per track: the largest ones seen (single crops 0.5 s apart: median cosine 0.64; averaged: 0.88). */
    val bestSamples: Int = 5,
    /** A track is compared with the gallery once it has this many crops (and again when it has [bestSamples]). */
    val minSamples: Int = 3,
    /** Crops smaller than this (work px, shorter side) are not embedded: a few pixels carry no appearance. */
    val minSidePx: Double = 6.0,
    /** A crop must stay this far (work px) from the frame edge: a cut-off object looks different. */
    val edgeMarginPx: Double = 1.0,
    /** A track is embedded at most every this many frames, at most [perFrame] tracks per frame. */
    val everyFrames: Int = 2,
    val perFrame: Int = 2,
    /**
     * Spatio-temporal gate, in frame widths: the new track must be within [baseReach] + max([maxSpeed],
     * [speedFactor]·|v|)·Δt of where the gallery entry was last seen, moved on by its last velocity for at most
     * [predictS]. A position the camera chain lost (a restart without bridge, an app restart) is not gated.
     */
    val baseReach: Double = 0.1,
    val maxSpeed: Double = 0.5,
    val speedFactor: Double = 2.0,
    val predictS: Double = 1.0,
    /**
     * An entry stops following its track once the tracker has not seen it for this many frames (its object has left or
     * is hidden): another track may then be that object again. Review of the first replay (D-050): the tracker keeps a
     * LOST track for 2 s, and while it did the object that came back was refused as "in view".
     */
    val releaseLostFrames: Int = 5,
    /** "Allow re-capture after N minutes" (Mark's setting); null = never within the session (default). */
    val recaptureAfterMin: Int? = null,
)

/** What auto-capture may do with a track. */
enum class DedupStatus { NEW, CAPTURED_BEFORE, PENDING }

/** The gallery's lookup for auto-capture (Phase 6's AutoCapture). */
fun interface DedupCheck { fun status(trackId: Int): DedupStatus }

/** One captured object. Positions in frame widths (x and y), velocity in frame widths per second. */
class Seen(
    val key: String,
    val session: Long,
    var trackId: Int,
    val family: ClassFamily,
    var cls: AppClass,
    var embedding: FloatArray?,
    var samples: Int,
    var cx: Double, var cy: Double, var w: Double, var h: Double,
    var vx: Double, var vy: Double,
    var lastTimeNs: Long,
    var positionKnown: Boolean,
    var capturedFile: String?,
    var capturedWallMs: Long,
) {
    /** The live track this entry follows now (null: none in view). */
    var liveTrack: Int? = trackId
    /** That track was seen in the last frame: the object is in view now, so another track is another object. */
    var liveSeen: Boolean = true
    /**
     * Loaded from the store after an app restart: its [trackId] belongs to the old process, whose ids the new tracker
     * hands out again, so it must not re-link by id (review), only by a match.
     */
    var fromStore: Boolean = false
}

/** Persistence (Room on the phone, a list in tests). Calls may block: SeenGallery calls them on its own thread. */
interface GalleryStore {
    fun load(session: Long): List<Seen>
    fun save(s: Seen)
    fun clear(session: Long)
}

class MemoryStore : GalleryStore {
    val rows = LinkedHashMap<String, Seen>()
    override fun load(session: Long) = rows.values.filter { it.session == session }
    override fun save(s: Seen) { rows[s.key] = s }
    override fun clear(session: Long) { rows.values.removeAll { it.session == session } }
}

/**
 * Per-track appearance: the [GalleryConfig.bestSamples] largest crops' embeddings and their mean (L2-normalised).
 */
class AppearanceBank(private val cfgOf: () -> GalleryConfig) {
    constructor(cfg: GalleryConfig = GalleryConfig()) : this({ cfg })
    private val cfg get() = cfgOf()
    private class Sample(val area: Double, val v: FloatArray)
    private class Bank { val samples = ArrayList<Sample>(); var lastFrame = Long.MIN_VALUE; var mean: FloatArray? = null; var added = 0 }
    private val banks = HashMap<Int, Bank>()

    /** Would a crop of this [area] (px²) at [frame] improve track [id]'s embedding? */
    fun wants(id: Int, area: Double, frame: Long): Boolean {
        val b = banks[id] ?: return true
        if (frame - b.lastFrame < cfg.everyFrames) return false
        return b.samples.size < cfg.bestSamples || area > b.samples.minOf { it.area } * 1.1
    }

    fun samples(id: Int): Int = banks[id]?.samples?.size ?: 0
    /** Crops added to track [id] over its life (kept or not). */
    fun added(id: Int): Int = banks[id]?.added ?: 0

    fun add(id: Int, area: Double, v: FloatArray, frame: Long) {
        val b = banks.getOrPut(id) { Bank() }
        b.lastFrame = frame; b.added++
        b.samples += Sample(area, Vec.normalized(v))
        if (b.samples.size > cfg.bestSamples) b.samples.remove(b.samples.minBy { it.area })
        val dim = b.samples[0].v.size
        val m = FloatArray(dim)
        for (s in b.samples) for (i in 0 until dim) m[i] += s.v[i]
        b.mean = Vec.normalized(m)
    }

    fun embedding(id: Int): FloatArray? = banks[id]?.mean

    /** Drop the banks of tracks that are gone. */
    fun retain(alive: Set<Int>) { banks.keys.retainAll(alive) }
    fun clear() = banks.clear()
}

/** A live track as the gallery sees it each frame (work px; the frame is [frameW] wide). */
class GalleryTrack(val id: Int, val cls: AppClass?, val x: Double, val y: Double, val w: Double, val h: Double, val vx: Double, val vy: Double, val seen: Boolean,
                   /** Frames since the tracker last saw it (Phase 4 keeps a LOST track up to 60 frames). */
                   val lostFrames: Int = 0)

@Serializable
data class GallerySummary(
    val session: Long,
    val entries: Int,
    val loaded: Int,
    val embedded: Long,
    val embedMsMedian: Double?,
    val checks: Long,
    val matched: Long,
    /** Why the closest candidate of a check was not a match: "appearance", "position", "family", "in view". */
    val refused: Map<String, Long>,
    /** Tracks auto-capture left alone because they matched a captured object. */
    val skippedCaptured: Long,
    val bestCosines: List<Double>,
    val recaptureAfterMin: Int?,
    val lastError: String?,
    val recentChecks: List<String> = emptyList(),
)

/**
 * Phase 7 (D-050): "never check the same object twice". Captured objects with their appearance (a track's mean
 * embedding), class family, last place, velocity and time. A new track that has enough crops is compared with them:
 * same family, cosine ≥ [GalleryConfig.minCosine], and it could have got there (spatio-temporal gate). A match links the
 * track to the entry, and auto-capture skips it ([status]). Entries follow the camera ([onFrame]'s homography) while
 * their object is out of view, so a pan or a zoom does not break the gate. Thread-safe (motion thread, embed thread).
 */
class SeenGallery(
    @Volatile var cfg: GalleryConfig = GalleryConfig(),
    private val store: GalleryStore? = null,
    private val wallMs: () -> Long = System::currentTimeMillis,
    session: Long = wallMs(),
) : DedupCheck {
    var session: Long = session; private set
    val bank = AppearanceBank { cfg } // follows cfg (Phase 8: the thermal policy slows the crops)
    private val entries = ArrayList<Seen>()
    /** Track id → decided status (NEW after a check without a match; CAPTURED_BEFORE when linked). */
    private val decided = HashMap<Int, DedupStatus>()
    private val checkedAt = HashMap<Int, Int>()
    private val families = HashMap<Int, ClassFamily>()
    private var lastTracks: Map<Int, GalleryTrack> = emptyMap()
    private var lastFrameW = 1.0
    private var lastTimeNs = 0L
    private var loaded = 0
    private var checks = 0L; private var matched = 0L; private var embedded = 0L
    /** Tracks auto-capture asked about and left alone as captured before. */
    private val skippedTracks = HashSet<Int>()
    private val refused = LinkedHashMap<String, Long>()
    private val bestCosines = ArrayDeque<Double>()
    private val embedMs = ArrayDeque<Double>()
    /** The last checks, for the export: "#track FAMILY n<crops>: matched #entry cos … / closest #… refused: …". */
    private val recent = ArrayDeque<String>()
    @Volatile var lastError: String? = null

    /**
     * Entries of the current session from the store (after an app restart their positions are unknown). The store is
     * read outside the lock, so the motion thread does not wait on the database (review); a reset meanwhile wins.
     */
    fun load() {
        val s = store ?: return
        val sess = synchronized(this) { session }
        val rows = try { s.load(sess) } catch (e: Exception) { lastError = "load: ${e.javaClass.simpleName}: ${e.message}"; return }
        synchronized(this) {
            if (session != sess) return
            for (r in rows) { r.positionKnown = false; r.liveTrack = null; r.fromStore = true }
            val known = entries.map { it.key }.toHashSet()
            entries.addAll(0, rows.filter { it.key !in known }); loaded = rows.size
        }
    }

    /** Session reset (Mark's button): a new session; the old one's entries are deleted from the store. */
    @Synchronized fun reset(newSession: Long = wallMs()) {
        val old = session
        try { store?.clear(old) } catch (e: Exception) { lastError = "clear: ${e.javaClass.simpleName}: ${e.message}" }
        session = newSession
        entries.clear(); decided.clear(); checkedAt.clear(); bank.clear(); loaded = 0; skippedTracks.clear(); recent.clear()
    }

    @Synchronized fun entries(): List<Seen> = entries.toList()

    override fun status(trackId: Int): DedupStatus {
        val st = synchronized(this) {
            val e = entries.firstOrNull { it.liveTrack == trackId }
            when {
                e != null -> if (recaptureAllowed(e)) DedupStatus.NEW else DedupStatus.CAPTURED_BEFORE
                decided[trackId] == DedupStatus.NEW -> DedupStatus.NEW
                // Nothing it could be: no need to wait for its crops. Only entries out of view, of its family, that could
                // have got to where the track is now (review of the first replay: waiting on every track cost captures).
                entries.none { couldBe(it, trackId) } -> DedupStatus.NEW
                else -> DedupStatus.PENDING
            }
        }
        if (st == DedupStatus.CAPTURED_BEFORE) synchronized(this) { skippedTracks += trackId }
        return st
    }

    private fun couldBe(e: Seen, trackId: Int): Boolean {
        if (e.embedding == null || e.liveTrack != null) return false
        val fam = families[trackId]
        if (fam != null && e.family != fam) return false
        val t = lastTracks[trackId] ?: return true
        return plausible(e, Query(e.family, e.embedding!!, (t.x + t.w / 2) / lastFrameW, (t.y + t.h / 2) / lastFrameW, lastTimeNs))
    }

    private fun recaptureAllowed(e: Seen): Boolean {
        val n = cfg.recaptureAfterMin ?: return false
        return wallMs() - e.capturedWallMs >= n * 60_000L
    }

    /**
     * Motion thread, every frame: [camera] moves the entries out of view (null: the chain broke), live linked tracks
     * update their entry, finished tracks release theirs. Returns the tracks that want a crop embedded now.
     */
    @Synchronized fun onFrame(tracks: List<GalleryTrack>, camera: DoubleArray?, restarted: Boolean, frameW: Int, frameH: Int, timeNs: Long, frameNo: Long): List<GalleryTrack> {
        val alive = tracks.map { it.id }.toHashSet()
        lastTracks = tracks.associateBy { it.id }; lastFrameW = frameW.toDouble(); lastTimeNs = timeNs
        for (t in tracks) {
            val f = ClassFamily.of(t.cls) ?: if (t.cls == AppClass.UNKNOWN && t.id !in families) ClassFamily.UNKNOWN else null
            f?.let { families[t.id] = it }
        }
        families.keys.retainAll(alive); decided.keys.retainAll(alive); checkedAt.keys.retainAll(alive)
        bank.retain(alive)
        val byId = tracks.associateBy { it.id }
        for (e in entries) {
            val live = e.liveTrack
            if (live != null) {
                val t = byId[live]
                if (t == null || t.lostFrames > cfg.releaseLostFrames) e.liveTrack = null
            } else if (!e.fromStore) byId[e.trackId]?.let { t -> if (t.seen) e.liveTrack = t.id } // its own track found it again (ids are not reused within a process)
            e.liveSeen = e.liveTrack?.let { byId[it]?.seen } == true
            // Not seen this frame (out of view, or its track is coasting): its last place follows the camera. (Review:
            // a track coasting for up to [GalleryConfig.releaseLostFrames] frames left its entry in older coordinates.)
            if (!e.liveSeen) {
                if (restarted || camera == null) e.positionKnown = false
                else if (e.positionKnown) warp(e, camera, frameW.toDouble())
            }
        }
        for (t in tracks) {
            val e = entries.firstOrNull { it.liveTrack == t.id } ?: continue
            if (!t.seen) continue
            e.cx = (t.x + t.w / 2) / frameW; e.cy = (t.y + t.h / 2) / frameW; e.w = t.w / frameW; e.h = t.h / frameW
            e.vx = t.vx / frameW; e.vy = t.vy / frameW; e.lastTimeNs = timeNs; e.positionKnown = true
            t.cls?.let { e.cls = it }
            // A better appearance from the track it follows (the bank makes a new array on each crop): stored at once.
            // (Review: it was stored only at shutdown, so a killed app lost it.)
            bank.embedding(t.id)?.let { m -> if (m !== e.embedding && bank.samples(t.id) >= e.samples) { e.embedding = m; e.samples = bank.samples(t.id); persist(e) } }
        }
        val want = tracks.filter { t ->
            t.seen && min(t.w, t.h) >= cfg.minSidePx && t.x >= cfg.edgeMarginPx && t.y >= cfg.edgeMarginPx &&
                t.x + t.w <= frameW - cfg.edgeMarginPx && t.y + t.h <= frameH - cfg.edgeMarginPx && bank.wants(t.id, t.w * t.h, frameNo)
        }
        return want.sortedBy { bank.samples(it.id) }.take(cfg.perFrame)
    }

    /** Embed thread (or inline): a crop's embedding for [t], then the check if it is due. */
    @Synchronized fun addEmbedding(t: GalleryTrack, v: FloatArray, frameW: Int, timeNs: Long, frameNo: Long, ms: Double = Double.NaN) {
        bank.add(t.id, t.w * t.h, v, frameNo); embedded++
        if (!ms.isNaN()) { embedMs.addLast(ms); while (embedMs.size > 200) embedMs.removeFirst() }
        if (entries.any { it.liveTrack == t.id }) return
        val n = bank.samples(t.id)
        val last = checkedAt[t.id] ?: 0
        // Review: a check that cannot run yet (no class family) no longer counts as done, so the next crop tries again.
        if (n >= cfg.minSamples && (last == 0 || (n >= cfg.bestSamples && last < cfg.bestSamples)) && check(t, frameW, timeNs))
            checkedAt[t.id] = n
    }

    /** [t]'s family: its class's, else the one its track had earlier, else UNKNOWN for an unknown mover; null: no class yet. */
    private fun familyOf(t: GalleryTrack): ClassFamily? =
        ClassFamily.of(t.cls) ?: families[t.id] ?: if (t.cls == AppClass.UNKNOWN) ClassFamily.UNKNOWN else null

    /** One comparison of track [t] (enough crops) with the entries; links it on a match. False: not possible yet. */
    private fun check(t: GalleryTrack, frameW: Int, timeNs: Long): Boolean {
        val emb = bank.embedding(t.id) ?: return false
        val fam = familyOf(t) ?: return false
        checks++
        val q = Query(fam, emb, (t.x + t.w / 2) / frameW, (t.y + t.h / 2) / frameW, timeNs)
        val r = match(q)
        r.bestCosine?.let { bestCosines.addLast(Math.round(it * 1000) / 1000.0); while (bestCosines.size > 50) bestCosines.removeFirst() }
        recent.addLast(String.format(java.util.Locale.US, "#%d %s n%d: %s", t.id, fam, bank.samples(t.id),
            r.entry?.let { "matched #%d cos %.3f".format(java.util.Locale.US, it.trackId, r.cosine) }
                ?: r.closestTrack?.let { "closest #%d cos %.3f refused: %s".format(java.util.Locale.US, it, r.bestCosine, r.refused) } ?: "no entry of its family"))
        while (recent.size > 30) recent.removeFirst()
        val e = r.entry
        if (e != null) {
            matched++
            e.liveTrack = t.id; e.trackId = t.id; e.fromStore = false
            decided[t.id] = DedupStatus.CAPTURED_BEFORE
        } else {
            r.refused?.let { refused.merge(it, 1L, Long::plus) }
            decided[t.id] = DedupStatus.NEW
        }
        return true
    }

    class Query(val family: ClassFamily, val embedding: FloatArray, val cx: Double, val cy: Double, val timeNs: Long)
    class Match(val entry: Seen?, val cosine: Double?, val bestCosine: Double?, val refused: String?, val closestTrack: Int? = null)

    /** Pure matching rule (also what the synthetic tests call): the most similar entry that passes every gate. */
    @Synchronized fun match(q: Query): Match {
        var best: Seen? = null; var bestCos = Double.NEGATIVE_INFINITY
        var closest = Double.NEGATIVE_INFINITY; var why: String? = null; var closestTrack: Int? = null
        for (e in entries) {
            // Review: a row stored by another model (another size) is skipped; Vec.cosine would throw on the embed thread.
            val emb = e.embedding?.takeIf { it.size == q.embedding.size } ?: continue
            val c = Vec.cosine(q.embedding, emb)
            val reason = when {
                e.family != q.family -> "family"
                // Its own track sees it now: another track is another object. A track unseen for a few frames may have
                // been split by the tracker (replay review): its object can match a new track.
                e.liveTrack != null && e.liveSeen -> "in view"
                c < cfg.minCosine -> "appearance"
                !plausible(e, q) -> "position"
                else -> null
            }
            if (e.family == q.family && c > closest) { closest = c; why = reason; closestTrack = e.trackId }
            if (reason == null && c > bestCos) { best = e; bestCos = c }
        }
        return Match(best, best?.let { bestCos }, closest.takeIf { it.isFinite() }, if (best == null) why else null, closestTrack)
    }

    /** Could the entry's object have got from its last place to [q]'s in the time between? */
    fun plausible(e: Seen, q: Query): Boolean {
        if (!e.positionKnown) return true
        val dt = max(0.0, (q.timeNs - e.lastTimeNs) / 1e9)
        val tp = min(dt, cfg.predictS)
        val px = e.cx + e.vx * tp; val py = e.cy + e.vy * tp
        val speed = max(cfg.maxSpeed, cfg.speedFactor * hypot(e.vx, e.vy))
        return hypot(q.cx - px, q.cy - py) <= cfg.baseReach + speed * dt
    }

    /**
     * Auto-capture saved track [trackId]: a new entry with its current appearance and place (or, if it was linked to
     * an entry whose re-capture time had come, that entry renewed).
     */
    @Synchronized fun onCaptured(t: GalleryTrack, frameW: Int, timeNs: Long, file: String? = null): Seen {
        val fam = familyOf(t) ?: ClassFamily.OTHER
        entries.firstOrNull { it.liveTrack == t.id }?.let { old -> entries.remove(old) }
        val e = Seen("$session-${t.id}-$timeNs", session, t.id, fam, t.cls ?: AppClass.OTHER, bank.embedding(t.id), bank.samples(t.id),
            (t.x + t.w / 2) / frameW, (t.y + t.h / 2) / frameW, t.w / frameW, t.h / frameW, t.vx / frameW, t.vy / frameW,
            timeNs, true, file, wallMs())
        entries += e
        decided[t.id] = DedupStatus.CAPTURED_BEFORE
        persist(e)
        return e
    }

    /** The saved file's name, once the saver has it. */
    @Synchronized fun onSaved(trackId: Int, file: String) {
        entries.lastOrNull { it.trackId == trackId }?.let { it.capturedFile = file; persist(it) }
    }

    /** Store every linked entry once more (at shutdown; improvements are stored as they happen). */
    @Synchronized fun flush() { for (e in entries) if (e.liveTrack != null) persist(e) }

    private fun persist(e: Seen) {
        try { store?.save(e) } catch (ex: Exception) { lastError = "save: ${ex.javaClass.simpleName}: ${ex.message}" }
    }

    private fun warp(e: Seen, hm: DoubleArray, frameW: Double) {
        val x = e.cx * frameW; val y = e.cy * frameW
        val d = hm[6] * x + hm[7] * y + hm[8]
        if (kotlin.math.abs(d) < 1e-9) { e.positionKnown = false; return }
        val nx = (hm[0] * x + hm[1] * y + hm[2]) / d; val ny = (hm[3] * x + hm[4] * y + hm[5]) / d
        val s = sqrt(kotlin.math.abs(hm[0] * hm[4] - hm[1] * hm[3]))
        e.cx = nx / frameW; e.cy = ny / frameW; e.w *= s; e.h *= s
        e.vx *= s; e.vy *= s
    }

    @Synchronized fun summary(): GallerySummary {
        val ms = embedMs.sorted()
        return GallerySummary(session, entries.size, loaded, embedded, if (ms.isEmpty()) null else ms[ms.size / 2], checks, matched,
            LinkedHashMap(refused), skippedTracks.size.toLong(), bestCosines.toList(), cfg.recaptureAfterMin, lastError, recent.toList())
    }
}
