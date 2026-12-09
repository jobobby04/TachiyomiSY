package eu.kanade.tachiyomi.data.sync

import eu.kanade.domain.sync.SyncPreferences

/**
 * SY-specific file
 */
internal enum class ApplyOutcome(val isSettled: Boolean) {
    NOTHING_TO_APPLY(true),
    APPLIED(true),
    RESTORE_FAILED(false),
    NOT_WRITTEN(false),
}

/**
 * A server that merges answers with every category of a manga, so none means it has none. A backup merged on the device,
 * and a server that cannot keep the fields an upload leaves out, also have none for a manga last uploaded by a device
 * that does not sync categories.
 */
internal fun answerListsEveryMangaCategory(
    protocolV2: Boolean,
    syncsCategories: Boolean,
    serverFeatures: Set<String>,
    serverKnownFieldKinds: Set<String>,
): Boolean =
    protocolV2 &&
        syncsCategories &&
        FEATURE_ONLY_LISTED_CATEGORIES_CLEAR in serverFeatures &&
        KNOWN_FIELDS_KIND_MANGA in serverKnownFieldKinds

internal fun SyncPreferences.recordUnappliedMergeAnswer(cursor: Long) {
    fullSyncRequested.set(true)
    syncCursor.set(cursor)
}

/** The record is written first: a sync cut short in between stays flagged for a full sync, which settles it again. */
internal fun SyncPreferences.settleMergeAnswer(outcome: ApplyOutcome, fullRequested: Boolean, settings: SettingsRecord? = null) {
    if (!outcome.isSettled) return
    settings?.let(::setSyncedSettings)
    fullSyncRequested.set(fullRequested)
}
