package com.enwave.music.player

import com.enwave.music.data.MetadataSanitizer
import com.enwave.music.model.PlaybackSessionKind
import com.enwave.music.model.QueueEntry
import com.enwave.music.model.QueueOrigin
import com.enwave.music.model.RecommendationMode
import com.enwave.music.model.RepeatMode
import com.enwave.music.model.ShuffleMode
import com.enwave.music.model.SleepTimerOption
import com.enwave.music.model.TrackItem
import com.enwave.music.model.TrackSource
import kotlin.random.Random

/**
 * Pure Kotlin queue state machine implementing PRD Stage A1 invariants:
 * - Distinct queueEntryId per entry + explicit QueueOrigin (MANUAL, COLLECTION, AUTOPLAY).
 * - Single search result tap preserves waiting MANUAL entries and drops old COLLECTION/AUTOPLAY.
 * - Play All search results separates 30s previews from full-length tracks.
 * - Play Next inserts immediately after active track; Add to Queue inserts after existing MANUAL
 *   entries and before COLLECTION/AUTOPLAY while keeping relative order.
 * - Disabling Auto-Play or changing RecommendationMode cancels pending fetches via generation
 *   and removes ONLY upcoming AUTOPLAY entries without interrupting playback or manual items.
 * - Guards prevent Auto-Play from ever prepending ahead of user choices, or firing on live
 *   streams, RepeatMode.ONE, or SleepTimerOption.END_OF_TRACK.
 */
class QueueEngine(private val random: Random = Random.Default) {

    private var nextEntrySeq: Long = 1L

    private val _entries = mutableListOf<QueueEntry>()
    val entries: List<QueueEntry> get() = _entries.toList()

    private val _historyStack = mutableListOf<TrackItem>()
    val historyStack: List<TrackItem> get() = _historyStack.toList()

    var currentIndex: Int = -1
        private set

    var generation: Long = 0L
        private set

    var shuffleMode: ShuffleMode = ShuffleMode.OFF
        private set

    var flowFallbackNotice: String? = null
        private set

    val flowAvailable: Boolean
        get() = isFlowAvailableFor(upcomingCollectionEntries)

    val shuffleEnabled: Boolean
        get() = shuffleMode != ShuffleMode.OFF

    private var originalCollectionOrder: List<String> = emptyList()

    var repeatMode: RepeatMode = RepeatMode.OFF
        private set

    var autoPlayEnabled: Boolean = true
        private set

    /**
     * A4: Starting Wave activates continuation for THIS session only without flipping global autoPlayEnabled.
     */
    var sessionAutoPlayOverride: Boolean = false
        private set

    val effectiveAutoPlayEnabled: Boolean
        get() = autoPlayEnabled || sessionAutoPlayOverride

    var sessionKind: PlaybackSessionKind = PlaybackSessionKind.STANDARD
        private set

    var sessionSeedLabel: String? = null
        private set

    var sessionSeedArtistNorm: String? = null
        private set

    var candidatesExhausted: Boolean = false
        private set

    var recommendationMode: RecommendationMode = RecommendationMode.BALANCED
        private set

    var sleepTimerOption: SleepTimerOption = SleepTimerOption.OFF
        private set

    val currentEntry: QueueEntry?
        get() = _entries.getOrNull(currentIndex)

    val currentTrack: TrackItem?
        get() = currentEntry?.track

    val tracks: List<TrackItem>
        get() = _entries.map { it.track }

    val upcomingEntries: List<QueueEntry>
        get() = if (currentIndex in _entries.indices && currentIndex + 1 < _entries.size) {
            _entries.subList(currentIndex + 1, _entries.size).toList()
        } else {
            emptyList()
        }

    val upcomingCollectionEntries: List<QueueEntry>
        get() = upcomingEntries.filter { it.origin == QueueOrigin.COLLECTION }

    fun newEntry(track: TrackItem, origin: QueueOrigin, reason: String? = null): QueueEntry {
        return QueueEntry(
            queueEntryId = "qe-${nextEntrySeq++}",
            track = track,
            origin = origin,
            reason = reason
        )
    }

    fun bumpGeneration(): Long {
        generation++
        candidatesExhausted = false
        return generation
    }

    fun markCandidatesExhausted() {
        candidatesExhausted = true
    }

    data class AlgorithmicSessionStartResult(
        val generation: Long,
        val keptCurrentTrackWithoutRestart: Boolean,
        val replacedCollectionCount: Int,
        val previousUpcomingSnapshot: List<QueueEntry>,
        val entries: List<QueueEntry>
    )

    /**
     * Unified A4 entry point for Mulai Wave, Radio Lagu, and Radio Artis:
     * - Strictly distinct from live radio broadcasts (isLive == true).
     * - Preserves waiting MANUAL entries in all cases.
     * - For Radio Lagu (preserveCurrentIfSameTrack = true): if seedTrack is ALREADY active,
     *   continues without restarting from 0ms!
     * - If starting from a collection with remaining COLLECTION tracks, records previousUpcomingSnapshot
     *   and replacedCollectionCount so caller can notify the user and offer "Urungkan".
     * - For WAVE: enables sessionAutoPlayOverride = true WITHOUT mutating global autoPlayEnabled!
     * - Rejects duplicate track IDs / workKeys inside the initial batch.
     */
    fun startAlgorithmicSession(
        kind: PlaybackSessionKind,
        seedTrack: TrackItem,
        seedLabel: String? = null,
        seedArtistName: String? = null,
        initialBatch: List<Pair<TrackItem, String?>> = emptyList(),
        preserveCurrentIfSameTrack: Boolean = false
    ): AlgorithmicSessionStartResult {
        val prevUpcoming = upcomingEntries
        val replacedCollectionCount = prevUpcoming.count { it.origin == QueueOrigin.COLLECTION }
        val preservedManual = extractWaitingManualEntries()
        val sameTrackActive = preserveCurrentIfSameTrack &&
            currentIndex in _entries.indices &&
            currentTrack?.id == seedTrack.id

        val newGen = bumpGeneration()
        sessionKind = kind
        sessionSeedLabel = seedLabel ?: when (kind) {
            PlaybackSessionKind.WAVE -> "Wave Personal"
            PlaybackSessionKind.TRACK_RADIO -> "Radio · ${seedTrack.title}"
            PlaybackSessionKind.ARTIST_RADIO -> "Radio · ${seedArtistName ?: seedTrack.artist}"
            PlaybackSessionKind.STANDARD -> null
        }
        sessionSeedArtistNorm = seedArtistName?.let { MetadataSanitizer.extractPrimaryArtist(it) }
            ?.takeIf { it.isNotBlank() }
            ?: MetadataSanitizer.extractPrimaryArtist(seedTrack.artist).takeIf { it.isNotBlank() }

        // Mulai Wave activates continuation for this session only without changing global autoPlayEnabled
        sessionAutoPlayOverride = (kind == PlaybackSessionKind.WAVE ||
            kind == PlaybackSessionKind.TRACK_RADIO ||
            kind == PlaybackSessionKind.ARTIST_RADIO)

        val seenIds = HashSet<String>()
        val seenWorks = HashSet<String>()
        fun claimTrack(t: TrackItem): Boolean {
            if (t.isLive || t.source == TrackSource.ITUNES_PREVIEW) return false
            if (!seenIds.add(t.id)) return false
            val wk = workKeyOf(t)
            if (wk.isNotEmpty() && !seenWorks.add(wk)) return false
            return true
        }
        claimTrack(seedTrack)
        preservedManual.forEach {
            seenIds.add(it.track.id)
            val wk = workKeyOf(it.track)
            if (wk.isNotEmpty()) seenWorks.add(wk)
        }

        val radioAutoEntries = initialBatch
            .filter { (t, _) -> claimTrack(t) }
            .map { (t, reason) -> newEntry(t, QueueOrigin.AUTOPLAY, reason) }

        if (sameTrackActive) {
            val from = currentIndex + 1
            if (from < _entries.size) {
                _entries.subList(from, _entries.size).clear()
            }
            _entries.addAll(preservedManual)
            _entries.addAll(radioAutoEntries)
        } else {
            val prevTrack = currentTrack
            if (prevTrack != null && prevTrack.id != seedTrack.id) {
                pushHistory(prevTrack)
            }
            _entries.clear()
            _entries.add(newEntry(seedTrack, QueueOrigin.AUTOPLAY, seedLabel))
            _entries.addAll(preservedManual)
            _entries.addAll(radioAutoEntries)
            currentIndex = 0
        }
        originalCollectionOrder = emptyList()

        return AlgorithmicSessionStartResult(
            generation = newGen,
            keptCurrentTrackWithoutRestart = sameTrackActive,
            replacedCollectionCount = replacedCollectionCount,
            previousUpcomingSnapshot = prevUpcoming,
            entries = entries
        )
    }

    fun pushHistory(track: TrackItem) {
        if (_historyStack.lastOrNull()?.id != track.id) {
            _historyStack.add(track)
            if (_historyStack.size > 50) _historyStack.removeAt(0)
        }
    }

    fun popHistory(): TrackItem? = _historyStack.removeLastOrNull()

    fun setCurrentIndex(newIndex: Int, pushPreviousToHistory: Boolean) {
        if (newIndex !in _entries.indices) return
        val prev = _entries.getOrNull(currentIndex)?.track
        if (pushPreviousToHistory && prev != null && newIndex != currentIndex) {
            pushHistory(prev)
        }
        currentIndex = newIndex
    }

    fun replaceTrackAt(index: Int, updated: TrackItem) {
        if (index in _entries.indices) {
            _entries[index] = _entries[index].copy(track = updated)
        }
    }

    private fun extractWaitingManualEntries(): List<QueueEntry> {
        if (currentIndex !in _entries.indices || currentIndex + 1 >= _entries.size) {
            return emptyList()
        }
        return _entries.subList(currentIndex + 1, _entries.size)
            .filter { it.origin == QueueOrigin.MANUAL }
    }

    /**
     * Tapping a single search result:
     * Plays ONLY the selected track, preserves waiting MANUAL choices, and drops old COLLECTION/AUTOPLAY.
     */
    fun playSingleFromSearch(track: TrackItem): List<QueueEntry> {
        val prevTrack = currentTrack
        if (prevTrack != null && prevTrack.id != track.id) {
            pushHistory(prevTrack)
        }
        val preservedManual = extractWaitingManualEntries()
        bumpGeneration()
        sessionKind = PlaybackSessionKind.STANDARD
        sessionSeedLabel = null
        sessionSeedArtistNorm = null
        sessionAutoPlayOverride = false
        _entries.clear()
        _entries.add(newEntry(track, QueueOrigin.MANUAL))
        _entries.addAll(preservedManual)
        currentIndex = 0
        return entries
    }

    /**
     * Applies a cross-device handoff snapshot preserving the track ID and manual queue entries.
     * Returns true if the active track changed, or false if the same track was already open
     * (in which case only the waiting manual queue is synchronized without restarting playback).
     */
    fun applyRemoteHandoff(
        track: TrackItem,
        remoteManualEntries: List<QueueEntry>,
        kind: PlaybackSessionKind = PlaybackSessionKind.STANDARD,
        seed: String? = null
    ): Boolean {
        sessionKind = kind
        sessionSeedLabel = seed
        sessionAutoPlayOverride = kind != PlaybackSessionKind.STANDARD
        sessionSeedArtistNorm = if (sessionAutoPlayOverride) {
            MetadataSanitizer.extractPrimaryArtist(seed?.substringAfter(" · ") ?: track.artist)
        } else null
        val sanitizedManual = remoteManualEntries.map { entry ->
            if (entry.queueEntryId.isNotBlank()) entry.copy(origin = QueueOrigin.MANUAL)
            else newEntry(entry.track, QueueOrigin.MANUAL)
        }
        val sameTrackOpen = currentTrack?.id == track.id && currentIndex in _entries.indices
        if (sameTrackOpen) {
            // Preserve current entry & non-manual context; replace waiting manual entries with synced manual queue
            val current = _entries[currentIndex]
            val tailNonManual = if (currentIndex + 1 < _entries.size) {
                _entries.subList(currentIndex + 1, _entries.size).filter { it.origin != QueueOrigin.MANUAL }
            } else emptyList()
            val prefix = if (currentIndex > 0) _entries.subList(0, currentIndex).toList() else emptyList()
            _entries.clear()
            _entries.addAll(prefix)
            _entries.add(current)
            _entries.addAll(sanitizedManual)
            _entries.addAll(tailNonManual)
            return false
        }

        val prevTrack = currentTrack
        if (prevTrack != null && prevTrack.id != track.id) {
            pushHistory(prevTrack)
        }
        bumpGeneration()
        _entries.clear()
        _entries.add(newEntry(track, QueueOrigin.MANUAL))
        _entries.addAll(sanitizedManual)
        currentIndex = 0
        return true
    }

    /**
     * Tapping "Putar semua hasil":
     * Plays the visible list in order, separating 30-second previews from full-length tracks.
     */
    fun playSearchResults(
        visibleTracks: List<TrackItem>,
        startIndex: Int = 0,
        shuffle: Boolean = false
    ): List<QueueEntry> {
        if (visibleTracks.isEmpty()) return emptyList()
        val safeStart = startIndex.coerceIn(0, visibleTracks.lastIndex)
        val selected = visibleTracks[safeStart]
        val fullTracks = visibleTracks.filter { it.source != TrackSource.ITUNES_PREVIEW }

        val targetList: List<TrackItem>
        val targetStartIdx: Int
        if (fullTracks.isNotEmpty() && selected.source != TrackSource.ITUNES_PREVIEW) {
            targetList = fullTracks
            targetStartIdx = fullTracks.indexOfFirst { it.id == selected.id }.coerceAtLeast(0)
        } else if (fullTracks.isNotEmpty()) {
            // User clicked Play All while first item happened to be a preview: play only full-length items
            targetList = fullTracks
            targetStartIdx = 0
        } else {
            // Only previews exist
            targetList = visibleTracks
            targetStartIdx = safeStart
        }
        return playCollection(targetList, targetStartIdx, shuffle)
    }

    /**
     * Tapping a track in a playlist, album, or catalog:
     * Starts from the chosen index, preserves waiting MANUAL entries right after the chosen track,
     * and continues the collection in order or shuffled.
     */
    fun playCollection(
        tracks: List<TrackItem>,
        startIndex: Int = 0,
        shuffle: Boolean = false
    ): List<QueueEntry> {
        if (tracks.isEmpty()) return emptyList()
        val safeStart = startIndex.coerceIn(0, tracks.lastIndex)
        val prevTrack = currentTrack
        if (prevTrack != null && prevTrack.id != tracks[safeStart].id) {
            pushHistory(prevTrack)
        }
        val preservedManual = extractWaitingManualEntries()
        bumpGeneration()
        sessionKind = PlaybackSessionKind.STANDARD
        sessionSeedLabel = null
        sessionSeedArtistNorm = null
        sessionAutoPlayOverride = false

        val nextList = mutableListOf<QueueEntry>()
        val nextStartIdx: Int
        val allCollectionEntries = tracks.map { newEntry(it, QueueOrigin.COLLECTION) }
        originalCollectionOrder = allCollectionEntries.map { it.queueEntryId }

        if (shuffle && tracks.size > 1) {
            if (shuffleMode == ShuffleMode.OFF) shuffleMode = ShuffleMode.STANDARD
            val chosenEntry = allCollectionEntries[safeStart]
            val restEntries = allCollectionEntries.filterIndexed { i, _ -> i != safeStart }
            val orderedRest = reorderCollectionEntries(
                entries = restEntries,
                mode = shuffleMode,
                prevArtistNorm = (preservedManual.lastOrNull()?.track ?: chosenEntry.track)
                    .artist.let { MetadataSanitizer.extractPrimaryArtist(it) },
                prevWorkKey = workKeyOf(preservedManual.lastOrNull()?.track ?: chosenEntry.track)
            )
            nextList.add(chosenEntry)
            nextList.addAll(preservedManual)
            nextList.addAll(orderedRest)
            nextStartIdx = 0
        } else {
            if (shuffle && shuffleMode == ShuffleMode.OFF) shuffleMode = ShuffleMode.STANDARD
            for (i in 0..safeStart) {
                nextList.add(allCollectionEntries[i])
            }
            nextStartIdx = safeStart
            nextList.addAll(preservedManual)
            for (i in (safeStart + 1) until allCollectionEntries.size) {
                nextList.add(allCollectionEntries[i])
            }
        }

        _entries.clear()
        _entries.addAll(nextList)
        currentIndex = nextStartIdx
        return entries
    }

    /**
     * Inserts right after the active track ("Putar berikutnya").
     * Returns insertion index, or null if queue was empty (caller should start playback).
     */
    fun enqueueNext(track: TrackItem): Int? {
        if (_entries.isEmpty() || currentIndex !in _entries.indices) {
            return null
        }
        val insertIdx = (currentIndex + 1).coerceAtMost(_entries.size)
        _entries.add(insertIdx, newEntry(track, QueueOrigin.MANUAL))
        return insertIdx
    }

    /**
     * Adds after existing upcoming MANUAL entries and before COLLECTION/AUTOPLAY ("Tambah ke antrean").
     * Preserves relative order of all other entries.
     * Returns insertion index, or null if queue was empty (caller should start playback).
     */
    fun enqueueManual(track: TrackItem): Int? {
        if (_entries.isEmpty() || currentIndex !in _entries.indices) {
            return null
        }
        var insertIdx = currentIndex + 1
        while (insertIdx < _entries.size && _entries[insertIdx].origin == QueueOrigin.MANUAL) {
            insertIdx++
        }
        _entries.add(insertIdx, newEntry(track, QueueOrigin.MANUAL))
        return insertIdx
    }

    /**
     * Prepends a track popped from history at index 0 and sets currentIndex = 0.
     */
    fun prependFromHistory(track: TrackItem): QueueEntry {
        val entry = newEntry(track, QueueOrigin.MANUAL)
        _entries.add(0, entry)
        currentIndex = 0
        return entry
    }

    /**
     * Removes a single queue entry by its unique queueEntryId (allowing duplicate manual tracks
     * to be deleted one by one). Returns removed index or null if not found / currently playing.
     */
    fun removeEntryById(queueEntryId: String): Int? {
        val idx = _entries.indexOfFirst { it.queueEntryId == queueEntryId }
        if (idx !in _entries.indices || idx == currentIndex) return null
        _entries.removeAt(idx)
        if (idx < currentIndex) currentIndex--
        return idx
    }

    fun removeAt(absoluteIndex: Int): Boolean {
        if (absoluteIndex !in _entries.indices || absoluteIndex == currentIndex) return false
        _entries.removeAt(absoluteIndex)
        if (absoluteIndex < currentIndex) currentIndex--
        return true
    }

    /**
     * Clears all upcoming entries after currentIndex. Returns removed start index and count.
     */
    fun clearUpcoming(): Int {
        if (currentIndex !in _entries.indices) return 0
        val from = currentIndex + 1
        if (from >= _entries.size) return 0
        val removed = _entries.size - from
        _entries.subList(from, _entries.size).clear()
        bumpGeneration()
        return removed
    }

    fun clearAll() {
        bumpGeneration()
        _entries.clear()
        currentIndex = -1
    }

    /**
     * Removes ONLY upcoming AUTOPLAY entries without disturbing current track, MANUAL, or COLLECTION.
     * Returns indices removed (in descending order, safe for ExoPlayer.removeMediaItem(idx)).
     */
    fun removeUpcomingAutoPlay(): List<Int> {
        if (currentIndex !in _entries.indices) return emptyList()
        val removedDescending = mutableListOf<Int>()
        for (i in _entries.lastIndex downTo (currentIndex + 1)) {
            if (_entries[i].origin == QueueOrigin.AUTOPLAY) {
                _entries.removeAt(i)
                removedDescending.add(i)
            }
        }
        return removedDescending
    }

    /**
     * Disabling Auto-Play: active track keeps playing, pending fetches are invalidated via generation,
     * and ONLY unplayed AUTOPLAY recommendations are removed.
     */
    fun setAutoPlayEnabled(enabled: Boolean): List<Int> {
        autoPlayEnabled = enabled
        if (!enabled) {
            sessionKind = PlaybackSessionKind.STANDARD
            sessionSeedLabel = null
            sessionSeedArtistNorm = null
            sessionAutoPlayOverride = false
        }
        return if (!enabled) {
            bumpGeneration()
            removeUpcomingAutoPlay()
        } else {
            emptyList()
        }
    }

    /**
     * Changing RecommendationMode: recalculates ONLY the upcoming AUTOPLAY section,
     * keeping active track, position, MANUAL, and COLLECTION completely intact.
     * Returns removed autoplay indices (descending) if mode changed.
     */
    fun setRecommendationMode(mode: RecommendationMode): Pair<Boolean, List<Int>> {
        if (mode == recommendationMode) return false to emptyList()
        recommendationMode = mode
        bumpGeneration()
        val removed = removeUpcomingAutoPlay()
        return true to removed
    }

    fun setRepeatMode(mode: RepeatMode) {
        repeatMode = mode
    }

    fun setSleepTimerOption(option: SleepTimerOption) {
        sleepTimerOption = option
    }

    fun toggleShuffle(): List<QueueEntry> = cycleShuffleMode()

    fun cycleShuffleMode(): List<QueueEntry> = setShuffleMode(shuffleMode.next(flowAvailable = flowAvailable))

    /**
     * A3 Smart Shuffle + B3 Flow Ordering:
     * - Shuffles ONLY upcoming COLLECTION entries (never active track, history, MANUAL, or AUTOPLAY).
     * - Never injects new recommendations into the collection.
     * - SMART mode spreads same-artist entries & identical works; single-artist albums keep all entries.
     * - FLOW mode orders verified tempo+energy gradually (never guesses BPM from title);
     *   if verified data is insufficient, falls back to SMART with an explicit explanation notice.
     * - Switching to OFF restores remaining waiting COLLECTION entries to their original relative order
     *   WITHOUT resurrecting deleted entries and while preserving newly inserted MANUAL entries.
     */
    fun setShuffleMode(mode: ShuffleMode): List<QueueEntry> {
        val prevMode = shuffleMode
        if (mode == prevMode) return upcomingEntries
        flowFallbackNotice = null

        if (currentIndex in _entries.indices && currentIndex + 1 < _entries.size) {
            val upcoming = _entries.subList(currentIndex + 1, _entries.size).toList()
            val manual = upcoming.filter { it.origin == QueueOrigin.MANUAL }
            val collection = upcoming.filter { it.origin == QueueOrigin.COLLECTION }
            val autoPlay = upcoming.filter { it.origin == QueueOrigin.AUTOPLAY }

            // Capture original collection order before first shuffle if not already recorded
            if (prevMode == ShuffleMode.OFF && collection.isNotEmpty()) {
                val existingIds = originalCollectionOrder.toSet()
                val missing = collection.map { it.queueEntryId }.filter { it !in existingIds }
                if (originalCollectionOrder.isEmpty()) {
                    originalCollectionOrder = collection.map { it.queueEntryId }
                } else if (missing.isNotEmpty()) {
                    originalCollectionOrder = originalCollectionOrder + missing
                }
            }

            shuffleMode = mode

            val anchorTrack = manual.lastOrNull()?.track ?: currentTrack
            val orderedCollection = when (mode) {
                ShuffleMode.OFF -> restoreOriginalCollectionOrder(collection)
                ShuffleMode.STANDARD, ShuffleMode.SMART -> reorderCollectionEntries(
                    entries = collection,
                    mode = mode,
                    prevArtistNorm = anchorTrack?.artist?.let { MetadataSanitizer.extractPrimaryArtist(it) },
                    prevWorkKey = anchorTrack?.let { workKeyOf(it) }
                )
                ShuffleMode.FLOW -> {
                    val (ordered, usedFlow) = flowOrderEntries(
                        entries = collection,
                        anchorTrack = anchorTrack,
                        prevArtistNorm = anchorTrack?.artist?.let { MetadataSanitizer.extractPrimaryArtist(it) },
                        prevWorkKey = anchorTrack?.let { workKeyOf(it) },
                        random = random
                    )
                    if (!usedFlow) {
                        flowFallbackNotice = "Flow butuh metadata tempo & energi terverifikasi; memakai Smart Shuffle."
                    }
                    ordered
                }
            }

            _entries.subList(currentIndex + 1, _entries.size).clear()
            _entries.addAll(manual)
            _entries.addAll(orderedCollection)
            _entries.addAll(autoPlay)
        } else {
            shuffleMode = mode
            if (mode == ShuffleMode.FLOW) {
                flowFallbackNotice = "Flow butuh metadata tempo & energi terverifikasi; memakai Smart Shuffle."
            }
        }
        return upcomingEntries
    }

    private fun restoreOriginalCollectionOrder(currentCollection: List<QueueEntry>): List<QueueEntry> {
        if (currentCollection.size <= 1 || originalCollectionOrder.isEmpty()) return currentCollection
        val orderMap = HashMap<String, Int>(originalCollectionOrder.size)
        originalCollectionOrder.forEachIndexed { idx, id -> orderMap[id] = idx }
        return currentCollection.withIndex()
            .sortedWith(compareBy<IndexedValue<QueueEntry>> {
                orderMap[it.value.queueEntryId] ?: Int.MAX_VALUE
            }.thenBy { it.index })
            .map { it.value }
    }

    private fun workKeyOf(track: TrackItem): String =
        track.workKey?.takeIf { it.isNotBlank() } ?: MetadataSanitizer.computeWorkKey(track.title, track.artist)

    private fun reorderCollectionEntries(
        entries: List<QueueEntry>,
        mode: ShuffleMode,
        prevArtistNorm: String?,
        prevWorkKey: String?
    ): List<QueueEntry> {
        if (entries.size <= 1) return entries
        return when (mode) {
            ShuffleMode.OFF -> restoreOriginalCollectionOrder(entries)
            ShuffleMode.STANDARD -> entries.shuffled(random)
            ShuffleMode.SMART -> smartShuffleEntries(entries, prevArtistNorm, prevWorkKey, random)
            ShuffleMode.FLOW -> flowOrderEntries(entries, null, prevArtistNorm, prevWorkKey, random).first
        }
    }

    companion object {
        fun hasVerifiedAudioFeatures(track: TrackItem): Boolean {
            val f = track.audioFeatures ?: return false
            val bpm = f.tempoBpm ?: return false
            val energy = f.energy ?: return false
            val src = f.source?.trim()?.lowercase().orEmpty()
            val srcOk = src.isNotEmpty() && !src.contains("guess") && !src.contains("title")
            return srcOk && bpm.isFinite() && bpm in 40.0..240.0 && energy.isFinite() && energy in 0.0..1.0
        }

        fun isFlowAvailableFor(entries: List<QueueEntry>): Boolean {
            if (entries.size < 3) return false
            val verified = entries.count { hasVerifiedAudioFeatures(it.track) }
            return verified >= 3 && (verified.toDouble() / entries.size.toDouble()) >= 0.60
        }

        /**
         * B3: Gradual tempo + energy ordering across verified collection entries.
         * Falls back identically to Smart Shuffle when verified coverage is insufficient.
         */
        fun flowOrderEntries(
            entries: List<QueueEntry>,
            anchorTrack: TrackItem? = null,
            prevArtistNorm: String? = null,
            prevWorkKey: String? = null,
            random: Random = Random.Default
        ): Pair<List<QueueEntry>, Boolean> {
            if (entries.size <= 1 || !isFlowAvailableFor(entries)) {
                return smartShuffleEntries(entries, prevArtistNorm, prevWorkKey, random) to false
            }

            val verified = entries.filter { hasVerifiedAudioFeatures(it.track) }.toMutableList()
            val unverified = entries.filter { !hasVerifiedAudioFeatures(it.track) }

            val result = ArrayList<QueueEntry>(entries.size)
            var curBpm: Double
            var curEnergy: Double
            var lastArtist = prevArtistNorm.orEmpty()

            if (anchorTrack != null && hasVerifiedAudioFeatures(anchorTrack)) {
                val f = anchorTrack.audioFeatures!!
                curBpm = f.tempoBpm!!
                curEnergy = f.energy!!
            } else {
                verified.sortBy { it.track.audioFeatures?.tempoBpm ?: 120.0 }
                val first = verified.removeAt(0)
                val f = first.track.audioFeatures!!
                curBpm = f.tempoBpm!!
                curEnergy = f.energy!!
                lastArtist = MetadataSanitizer.extractPrimaryArtist(first.track.artist)
                result.add(first)
            }

            while (verified.isNotEmpty()) {
                var bestIdx = 0
                var bestCost = Double.POSITIVE_INFINITY
                for (i in verified.indices) {
                    val cand = verified[i]
                    val f = cand.track.audioFeatures!!
                    val bpm = f.tempoBpm!!
                    val energy = f.energy!!
                    val candArtist = MetadataSanitizer.extractPrimaryArtist(cand.track.artist)
                    val artistPenalty = if (lastArtist.isNotEmpty() && candArtist == lastArtist) 0.22 else 0.0
                    val cost = 0.65 * (kotlin.math.abs(bpm - curBpm) / 60.0) +
                        0.35 * kotlin.math.abs(energy - curEnergy) +
                        artistPenalty
                    if (cost < bestCost) {
                        bestCost = cost
                        bestIdx = i
                    }
                }
                val chosen = verified.removeAt(bestIdx)
                val f = chosen.track.audioFeatures!!
                curBpm = f.tempoBpm!!
                curEnergy = f.energy!!
                lastArtist = MetadataSanitizer.extractPrimaryArtist(chosen.track.artist)
                result.add(chosen)
            }

            if (unverified.isNotEmpty()) {
                val lastWk = result.lastOrNull()?.track?.let {
                    it.workKey?.takeIf { wk -> wk.isNotBlank() } ?: MetadataSanitizer.computeWorkKey(it.title, it.artist)
                }
                result.addAll(
                    smartShuffleEntries(
                        unverified,
                        lastArtist.takeIf { it.isNotBlank() },
                        lastWk,
                        random
                    )
                )
            }

            return result to true
        }
        /**
         * Deterministic artist-spreading and work-spreading Smart Shuffle (PRD A3):
         * - Starts from a seeded random permutation so ties stay genuinely varied.
         * - Greedily avoids repeating the previous primary artist whenever an alternative exists,
         *   and spreads identical workKeys apart.
         * - Prioritizes artists with the highest remaining count among valid candidates so a dominant
         *   artist never piles up consecutively at the tail.
         * - Preserves the exact multiset of queueEntryIds (0 dropped entries even for 1-artist albums).
         */
        fun smartShuffleEntries(
            entries: List<QueueEntry>,
            prevArtistNorm: String? = null,
            prevWorkKey: String? = null,
            random: Random = Random.Default
        ): List<QueueEntry> {
            if (entries.size <= 1) return entries.toList()
            val remaining = entries.shuffled(random).toMutableList()
            val artistOf = HashMap<String, String>(remaining.size)
            val workOf = HashMap<String, String>(remaining.size)
            val remainingArtistCounts = HashMap<String, Int>()
            for (e in remaining) {
                val a = MetadataSanitizer.extractPrimaryArtist(e.track.artist)
                val w = e.track.workKey?.takeIf { it.isNotBlank() }
                    ?: MetadataSanitizer.computeWorkKey(e.track.title, e.track.artist)
                artistOf[e.queueEntryId] = a
                workOf[e.queueEntryId] = w
                remainingArtistCounts[a] = (remainingArtistCounts[a] ?: 0) + 1
            }

            val result = ArrayList<QueueEntry>(remaining.size)
            var lastArtist = prevArtistNorm.orEmpty()
            var lastWork = prevWorkKey.orEmpty()

            while (remaining.isNotEmpty()) {
                var bestIdx = -1
                var bestTier = -1 // 2: diff artist & diff work, 1: diff artist or diff work, 0: fallback
                var bestArtistCount = -1

                for (i in remaining.indices) {
                    val cand = remaining[i]
                    val a = artistOf[cand.queueEntryId].orEmpty()
                    val w = workOf[cand.queueEntryId].orEmpty()
                    val diffArtist = lastArtist.isEmpty() || a.isEmpty() || a != lastArtist
                    val diffWork = lastWork.isEmpty() || w.isEmpty() || w != lastWork
                    val tier = when {
                        diffArtist && diffWork -> 3
                        diffArtist -> 2
                        diffWork -> 1
                        else -> 0
                    }
                    val count = remainingArtistCounts[a] ?: 1
                    if (tier > bestTier || (tier == bestTier && count > bestArtistCount)) {
                        bestTier = tier
                        bestArtistCount = count
                        bestIdx = i
                    }
                }

                val chosen = remaining.removeAt(bestIdx.coerceAtLeast(0))
                val chosenArtist = artistOf[chosen.queueEntryId].orEmpty()
                val chosenWork = workOf[chosen.queueEntryId].orEmpty()
                remainingArtistCounts[chosenArtist] = ((remainingArtistCounts[chosenArtist] ?: 1) - 1).coerceAtLeast(0)
                result.add(chosen)
                lastArtist = chosenArtist
                lastWork = chosenWork
            }
            return result
        }
    }

    /**
     * Guard: Auto-Play must NEVER add tracks on live streams, Repeat ONE, END_OF_TRACK timer, or when disabled.
     */
    fun canAppendAutoPlay(): Boolean {
        val cur = currentTrack ?: return false
        if (!effectiveAutoPlayEnabled) return false
        if (candidatesExhausted) return false
        if (cur.isLive) return false
        if (repeatMode == RepeatMode.ONE) return false
        if (sleepTimerOption == SleepTimerOption.END_OF_TRACK) return false
        return true
    }

    fun shouldPrefetchAutoPlay(): Boolean {
        if (!canAppendAutoPlay()) return false
        val remaining = _entries.size - 1 - currentIndex
        return remaining <= 2
    }

    /**
     * Appends Auto-Play / Wave / Radio recommendations at the END of the queue (never ahead of user choices).
     * Rejects stale responses whose generation or seedTrackId no longer match, and prevents duplicate
     * entries from concurrent or overlapping requests!
     */
    fun appendAutoPlay(
        expectedGeneration: Long,
        expectedSeedTrackId: String,
        recommendations: List<Pair<TrackItem, String?>>
    ): List<QueueEntry> {
        if (expectedGeneration != generation) return emptyList()
        if (currentTrack?.id != expectedSeedTrackId) return emptyList()
        if (!canAppendAutoPlay()) return emptyList()

        val existingIds = _entries.map { it.track.id }.toHashSet()
        val existingWorks = _entries.mapNotNull { workKeyOf(it.track).takeIf { w -> w.isNotEmpty() } }.toHashSet()

        val added = mutableListOf<QueueEntry>()
        for ((track, reason) in recommendations) {
            if (track.isLive || track.source == TrackSource.ITUNES_PREVIEW) continue
            if (!existingIds.add(track.id)) continue
            val wk = workKeyOf(track)
            if (wk.isNotEmpty() && !existingWorks.add(wk)) continue
            added.add(newEntry(track, QueueOrigin.AUTOPLAY, reason))
        }
        if (added.isEmpty()) return emptyList()

        _entries.addAll(added)
        return added
    }

    /**
     * Replaces a single upcoming AUTOPLAY row in place (used by "Ganti lagu").
     * Returns absolute index if replaced, null otherwise.
     */
    fun replaceAutoPlayEntry(
        queueEntryId: String,
        replacement: TrackItem,
        reason: String?
    ): Int? {
        val idx = _entries.indexOfFirst { it.queueEntryId == queueEntryId }
        if (idx !in _entries.indices || idx <= currentIndex) return null
        if (_entries[idx].origin != QueueOrigin.AUTOPLAY) return null
        _entries[idx] = _entries[idx].copy(track = replacement, reason = reason)
        return idx
    }

    /**
     * Restores a previous snapshot (used by Undo when clearing upcoming or replacing queue).
     */
    fun restoreUpcoming(previousUpcoming: List<QueueEntry>) {
        if (currentIndex !in _entries.indices) return
        val from = currentIndex + 1
        if (from < _entries.size) {
            _entries.subList(from, _entries.size).clear()
        }
        _entries.addAll(previousUpcoming)
        bumpGeneration()
    }

    /**
     * Restores a full persisted session (PRD A2), keeping exact queueEntryIds, order,
     * duplicate manual entries, repeat/recommendation/autoPlay settings, and bumping nextEntrySeq
     * past any restored numeric qe-N suffixes so future IDs never collide.
     */
    fun restoreSession(plan: RestoredSessionPlan) {
        bumpGeneration()
        _entries.clear()
        _entries.addAll(plan.entries)
        currentIndex = plan.currentIndex.coerceIn(0, (_entries.size - 1).coerceAtLeast(0))
        repeatMode = plan.repeatMode
        recommendationMode = plan.recommendationMode
        autoPlayEnabled = plan.autoPlayEnabled
        sessionKind = PlaybackSessionKind.fromWire(plan.sessionKind)
        sessionSeedLabel = plan.sessionSeedLabel
        sessionAutoPlayOverride = sessionKind != PlaybackSessionKind.STANDARD
        shuffleMode = ShuffleMode.fromWire(plan.shuffleMode)
        originalCollectionOrder = plan.entries
            .filter { it.origin == QueueOrigin.COLLECTION }
            .map { it.queueEntryId }

        var maxSeq = nextEntrySeq
        for (e in plan.entries) {
            val num = e.queueEntryId.removePrefix("qe-").toLongOrNull()
            if (num != null && num >= maxSeq) {
                maxSeq = num + 1L
            }
        }
        nextEntrySeq = maxSeq
    }
}
