package atrapos.dmach.db

import android.database.sqlite.SQLiteConstraintException
import atrapos.dmach.data.Channel
import atrapos.dmach.data.Effects
import atrapos.dmach.data.InstrumentPreset
import atrapos.dmach.data.Patch
import atrapos.dmach.data.Performance
import atrapos.dmach.data.PresetInfo
import atrapos.dmach.data.SharedLfo
import atrapos.dmach.data.Steps
import atrapos.dmach.data.Swing
import atrapos.dmach.data.Tempo
import atrapos.dmach.data.defaultBassChannel
import atrapos.dmach.data.defaultSynthChannel
import atrapos.dmach.data.withCurrentControlLayout
import atrapos.dmach.patch.PresetEntry
import kotlinx.collections.immutable.toPersistentList
import kotlinx.collections.immutable.toPersistentSet
import kotlinx.coroutines.Dispatchers.Default
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.SetSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

class PatchRepository(
    private val patchDao: suspend () -> PatchDao
) {
    constructor(dao: PatchDao) : this({ dao })

    private val unsavedPatch = MutableStateFlow<Patch?>(null)
    private val patchMutex = Mutex()
    private var observedEntity: PatchEntity? = null
    private var observedPatch: Patch? = null
    private var lastSavedPatch: Patch? = null
    private var baseline: Patch? = null
    private var audioGeneration = 0L
    private var explicitLoads = 0L

    // Captured under patchMutex with the patch. Even a same-name reload ends an editor session.
    private val revisions = MutableStateFlow(0L)
    internal val draftRevision: Long get() = revisions.value

    // Capture the immutable content on the UI click. Validate against a locked snapshot before use.
    internal val workingPatch: Patch? get() = unsavedPatch.value

    @Volatile
    internal var fullLoadSource = 0L
        private set

    private fun advanceFullLoad() {
        fullLoadSource = draftRevision + 1
        revisions.value = fullLoadSource
    }

    internal suspend fun currentDraft(): Pair<Patch, Long> = patchMutex.withLock {
        checkNotNull(unsavedPatch.value) to draftRevision
    }

    private val recalledInstruments = MutableSharedFlow<Triple<Patch, Int, Long>>(extraBufferCapacity = 1)
    val recalledSoundNames = MutableStateFlow<Map<Int, String>>(emptyMap())
    val instrumentRecalls = recalledInstruments.asSharedFlow()

    suspend fun recallInstrument(preset: InstrumentPreset) = withContext(IO) {
        unsavedPatch()
        patchMutex.withLock {
            val updated = preset.applyTo(unsavedPatch())
            unsavedPatch.value = updated
            recalledSoundNames.value = recalledSoundNames.value + (preset.channel to preset.title)
            revisions.value++
            recalledInstruments.emit(Triple(updated, preset.channel, draftRevision))
        }
    }

    suspend fun snapshotWorkingPatch() = withContext(IO) {
        patchMutex.withLock {
            val existing = patchDao().findPatch("Untitled", PatchBank.USER)
            val working = unsavedPatch.value ?: run {
                // Navigation can restore the browser before the machine subscribes.
                val saved = checkNotNull(patchDao().getActivePatch()) { "No active preset" }.toPatch()
                restoreSavedPatch(saved)
                // Leave the previous browser session's recovery copy available for explicit load.
                if (existing != null) return@withLock
                saved
            }
            // A clean launch or a change of selected voice must not overwrite the recovery preset.
            if (existing != null && !hasUnsavedChangesLocked()) return@withLock
            val snapshot = working.toEntity("Untitled", PatchBank.USER).copy(
                id = existing?.id,
                active = existing?.active ?: false,
                savedOrder = existing?.savedOrder ?: 0L
            )
            if (snapshot != existing) patchDao().internalReplacePatch(snapshot)
            if (lastSavedPatch?.title == "Untitled" && lastSavedPatch?.bank == PatchBank.USER) {
                lastSavedPatch = snapshot.toPatch()
            }
        }
    }

    suspend fun hasUnsavedChanges(): Boolean {
        unsavedPatch()
        return patchMutex.withLock { hasUnsavedChangesLocked() }
    }

    private suspend fun hasUnsavedChangesLocked(): Boolean {
        val working = unsavedPatch()
        val saved = baseline ?: return false
        if (working === saved) return false
        // Compare effective values without rewriting legacy fields in the saved or working patch.
        val modal = working.effects.modal
        val lfos = working.performance.lfos.mapIndexed { index, lfo ->
            val seed = saved.performance.lfos[index].seed
            val defaultSeed = index + 1
            if (lfo.seed != seed && (lfo.seed ?: defaultSeed) == (seed ?: defaultSeed)) {
                lfo.copy(seed = seed)
            } else {
                lfo
            }
        }
        return working.copy(
            title = saved.title,
            selectedChannel = saved.selectedChannel,
            effects = if (modal.echo == 0 && modal.rememberedPitch != saved.effects.modal.rememberedPitch) {
                working.effects.copy(modal = modal.copy(rememberedPitch = saved.effects.modal.rememberedPitch))
            } else {
                working.effects
            },
            performance = working.performance.copy(lfos = lfos),
            channels = working.channels.mapIndexed { index, channel ->
                channel.copy(selectedSetting = saved.channels[index].selectedSetting)
            }.toPersistentList()
        ) != saved
    }

    fun presetEntries(): Flow<List<PresetEntry>> = flow {
        emitAll(patchDao().getPresetEntries())
    }
        .distinctUntilChanged()
        .map { rows -> rows.map { PresetEntry(it.title, it.bank, it.swing, it.tempo, it.steps) } }

    fun presetInfo(): Flow<PresetInfo> = presetInfoWithSource().map { it.first }.distinctUntilChanged()

    internal fun presetInfoWithSource(): Flow<Pair<PresetInfo, Long>> = unsavedPatch
        .filterNotNull()
        .combine(revisions) { _, _ ->
            patchMutex.withLock {
                val current = checkNotNull(unsavedPatch.value)
                PresetInfo(current.title, current.tempo, current.swing, current.bank) to draftRevision
            }
        }
        .distinctUntilChanged()

    suspend fun updatePatch(update: (Patch) -> Patch): Patch {
        // Initialization publishes under patchMutex; never wait for it while
        // holding that mutex. Re-read inside the lock to retain newer edits.
        unsavedPatch()
        return patchMutex.withLock {
            update(checkNotNull(unsavedPatch.value)).also { unsavedPatch.value = it }
        }
    }

    // A native capture can finish after a replacement draft was selected. Validate
    // inside the same critical section as the write, including same-name reloads.
    internal suspend fun updateDraft(source: Long?, update: (Patch) -> Patch?): Patch? {
        unsavedPatch()
        return patchMutex.withLock {
            if (source != null && source != draftRevision) return@withLock null
            update(checkNotNull(unsavedPatch.value))?.also { unsavedPatch.value = it }
        }
    }

    suspend fun unsavedPatch(): Patch = unsavedPatch.filterNotNull().first()

    suspend fun updateLfo(
        source: Long,
        index: Int,
        edit: (SharedLfo) -> SharedLfo,
        send: (SharedLfo) -> Unit
    ): Performance? = patchMutex.withLock {
        if (source != draftRevision) return@withLock null
        val patch = checkNotNull(unsavedPatch.value)
        val current = patch.performance.lfos[index]
        val lfo = edit(current)
        if (lfo == current) return@withLock null
        val lfos = patch.performance.lfos.toMutableList().apply { set(index, lfo) }
        val performance = patch.performance.copy(lfos = lfos)
        // Do not allow recall between validation and the synchronous native send.
        send(lfo)
        unsavedPatch.value = patch.copy(performance = performance)
        performance
    }

    fun activePatch(): Flow<Patch> = activePatchWithSource().map { it.first }

    fun activePatchWithSource(): Flow<Pair<Patch, Long>> = flow {
        emitAll(patchDao().observeActivePatchExists())
    }
        .filter { it }
        .map {
            patchMutex.withLock {
                // An earlier save notification may arrive after a subsequent load.
                // Read the current active row while holding the working-copy lock.
                val entity = patchDao().getActivePatch()
                    ?: return@withLock Triple(
                        audioGeneration,
                        explicitLoads,
                        checkNotNull(unsavedPatch.value) to draftRevision
                    )
                val saved = if (entity == observedEntity) {
                    checkNotNull(observedPatch)
                } else {
                    entity.toPatch().also {
                        observedPatch = it
                        observedEntity = entity
                    }
                }
                // Reobserving the same saved preset must not discard the working copy.
                if (lastSavedPatch != saved) {
                    restoreSavedPatch(saved)
                }
                Triple(audioGeneration, explicitLoads, checkNotNull(unsavedPatch.value) to draftRevision)
            }
        }
        // Draft snapshots and saves update metadata, not the running audio graph.
        .distinctUntilChanged { old, new -> old.first == new.first && old.second == new.second }
        .map { it.third }

    private fun restoreSavedPatch(saved: Patch) {
        if (unsavedPatch.value != null) advanceFullLoad()
        baseline = saved
        lastSavedPatch = saved
        unsavedPatch.value = saved
        recalledSoundNames.value = emptyMap()
        audioGeneration++
    }

    // Null means the selection committed. Otherwise the caller must prompt for this bank.
    internal suspend fun selectIfClean(title: String, bank: String): String? = withContext(IO) {
        unsavedPatch()
        patchMutex.withLock {
            if (hasUnsavedChangesLocked()) return@withLock unsavedPatch().bank
            check(selectLocked(title, bank) > 0) { "Preset not found: $bank/$title" }
            null
        }
    }

    suspend fun selectPatch(title: String, bank: String): Int = withContext(IO) {
        patchMutex.withLock { selectLocked(title, bank) }
    }

    private suspend fun selectLocked(title: String, bank: String): Int {
        val entity = patchDao().findPatch(title, bank) ?: return 0
        val patch = entity.toPatch()
        val selected = patchDao().selectPatch(title, bank)
        if (selected > 0) {
            // Explicit loads reset the working copy and baseline in either bank,
            // including when the same saved preset is selected again.
            // Selection flips only the active flag. The observer still compares every column.
            observedEntity = if (entity.active) entity else entity.copy(active = true)
            observedPatch = patch
            baseline = patch
            lastSavedPatch = patch
            unsavedPatch.value = patch
            recalledSoundNames.value = emptyMap()
            explicitLoads++
            advanceFullLoad()
        }
        return selected
    }

    suspend fun deletePatch(title: String, bank: String): Int = withContext(IO) {
        unsavedPatch()
        patchMutex.withLock {
            if (bank == PatchBank.USER && (title == "init" || title == "Untitled")) return@withLock 0
            val target = patchDao().findPatch(title, bank) ?: return@withLock 0
            val working = unsavedPatch()
            val keepDraft = target.active && hasUnsavedChangesLocked()
            val fallback = if (target.active) {
                checkNotNull(patchDao().findPatch("init", PatchBank.USER)).toPatch()
            } else {
                null
            }
            val deleted = patchDao().deletePatchWithFallback(title, bank)
            if (deleted > 0 && fallback != null) {
                baseline = fallback
                lastSavedPatch = fallback
                unsavedPatch.value = if (keepDraft) {
                    working.copy(title = "Untitled", bank = PatchBank.USER)
                } else {
                    fallback
                }
                recalledSoundNames.value = emptyMap()
                explicitLoads++
                advanceFullLoad()
            }
            deleted
        }
    }

    suspend fun importPatch(patch: Patch): String = withContext(IO) {
        patchMutex.withLock {
            val base = patch.title.trim().takeUnless { it == "init" || it == "Untitled" } ?: "Imported patch"
            patchDao().importPatch(patch.toEntity(base, PatchBank.USER).copy(active = false))
        }
    }

    suspend fun insertPatch(title: String, bank: String = PatchBank.USER): Boolean = withContext(IO) {
        unsavedPatch()
        patchMutex.withLock {
            require(bank == PatchBank.USER || bank == PatchBank.FACTORY)
            val patch = unsavedPatch().toEntity(PatchBank.saveTitle(title, bank), bank)
            val inserted = try {
                patchDao().insertPatch(patch) != 0L
            } catch (_: SQLiteConstraintException) {
                false
            }
            if (inserted) {
                val saved = patch.toPatch()
                baseline = saved
                lastSavedPatch = saved
                unsavedPatch.value = saved
            }
            inserted
        }
    }

    suspend fun replacePatch(title: String, bank: String): Long = withContext(IO) {
        unsavedPatch()
        patchMutex.withLock {
            val patch = unsavedPatch().toEntity(PatchBank.saveTitle(title, bank), bank)
            val replaced = patchDao().replacePatch(patch)
            if (replaced > 0) {
                val saved = patch.toPatch()
                baseline = saved
                lastSavedPatch = saved
                unsavedPatch.value = saved
            }
            replaced
        }
    }

    companion object {
        suspend fun PatchEntity.toPatch(): Patch = withContext(Default) {
            val savedSequence = Json.decodeFromString(ListSerializer(Int.serializer()), sequence)
            val storedSteps = if (savedSequence.size == Patch.GROUPS * Patch.STEPS) Patch.STEPS else Patch.PAGE_STEPS
            val savedChannels = Json.decodeFromString(ListSerializer(Channel.serializer()), channels)
            Patch(
                title = title,
                // Expand each existing voice group independently; append empty steps.
                // The database row changes only when the user explicitly saves it.
                sequence = List(Patch.GROUPS * Patch.STEPS) { index ->
                    val step = index % Patch.STEPS
                    if (step < storedSteps) {
                        val value = savedSequence.getOrElse((index / Patch.STEPS) * storedSteps + step) { 0 }
                        if (savedChannels.size < 8 && index >= 2 * Patch.STEPS) value and 1 else value
                    } else {
                        0
                    }
                }.toPersistentList(),
                mutedChannels = Json.decodeFromString(SetSerializer(Int.serializer()), muted).toPersistentSet(),
                channels = (
                    (
                        if (savedChannels.size == 6) {
                            savedChannels + defaultBassChannel()
                        } else {
                            savedChannels
                        }
                        ).let { if (it.size == 7) it + defaultSynthChannel() else it }
                    ).map { it.withPlateauSend(it.plateauSend).withCurrentControlLayout(tempo) }.toPersistentList(),
                selectedChannel = selected.takeIf { it in 0 until Patch.CHANNELS } ?: 0,
                tempo = Tempo(tempo),
                swing = Swing(swing.coerceIn(0, 50)),
                steps = Steps(steps),
                bank = bank,
                effects = Json.decodeFromString<Effects>(effects),
                performance = Json.decodeFromString<Performance>(performance).withChordRepresentatives()
            )
        }

        suspend fun Patch.toEntity(title: String, bank: String = this.bank): PatchEntity = withContext(Default) {
            PatchEntity(
                id = null,
                title = title,
                sequence = Json.encodeToString(ListSerializer(Int.serializer()), sequence),
                muted = Json.encodeToString(SetSerializer(Int.serializer()), mutedChannels),
                channels = Json.encodeToString(ListSerializer(Channel.serializer()), channels),
                selected = selectedChannel,
                tempo = tempo.value,
                swing = swing.value,
                steps = steps.value,
                active = true,
                bank = bank,
                effects = Json.encodeToString(Effects.serializer(), effects),
                performance = Json.encodeToString(Performance.serializer(), performance)
            )
        }
    }
}
