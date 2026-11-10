package com.arkster.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.arkster.app.BuildConfig
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import com.arkster.app.ui.ChapterEditorScreen
import com.arkster.app.ui.ChapterLoadErrorScreen
import com.arkster.app.ui.AuthorPageScreen
import com.arkster.app.ui.HomeScreen
import com.arkster.app.ui.LegalContent
import com.arkster.app.ui.LegalDocumentScreen
import com.arkster.app.ui.MetadataSearchDialog
import com.arkster.app.ui.NovelDetailScreen
import com.arkster.app.ui.ReaderScreen
import com.arkster.app.ui.SettingsScreen
import com.arkster.app.ui.SplashScreen
import com.arkster.app.ui.FictionBrowseScreen
import com.arkster.app.data.AppDatabase
import com.arkster.app.data.ArcEntity
import com.arkster.app.data.AuthorEntity
import com.arkster.app.data.ChapterLoadResult
import com.arkster.app.data.ChapterOverrideEntity
import com.arkster.app.data.DatabaseDowngradeException
import com.arkster.app.data.decideStaleNovels
import com.arkster.app.data.GoogleBooksMetadataProvider
import com.arkster.app.data.NovelMetadataCandidate
import com.arkster.app.data.ReadingProgressEntity
import com.arkster.app.data.ScannerImpl
import com.arkster.app.data.NovelEntity
import com.arkster.app.data.ChapterEntity
import com.arkster.app.data.PreferencesManager
import com.arkster.app.data.Theme
import com.arkster.app.data.NovelStatus
import com.arkster.app.data.TextChapterContentRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

sealed class Screen {
    object Home : Screen()
    data class NovelDetail(val novel: NovelEntity) : Screen()
    data class Reader(val novelId: String, val chapter: ChapterEntity, val content: String) : Screen()
    // Shown instead of Reader when a chapter's file can't be read at all (see
    // ChapterLoadResult.Failed), so a read failure is never rendered as an empty chapter.
    data class ChapterLoadError(val novelId: String, val chapter: ChapterEntity) : Screen()
    data class ChapterEditor(val novel: NovelEntity) : Screen()
    // Carries the previous screen so onBack can return to wherever the tap into the
    // author page came from (fiction page byline or chapter page's "About the author"
    // card) instead of always landing back on Home.
    data class Author(val authorId: String, val from: Screen) : Screen()
    object Settings : Screen()
    object FictionBrowse : Screen()
    object PrivacyPolicy : Screen()
    object TermsAndConditions : Screen()
}

// Drives the "Fetch info" dialog from NovelDetailScreen. Idle = dialog hidden.
sealed class MetadataSearchState {
    object Idle : MetadataSearchState()
    data class Loading(val novel: NovelEntity) : MetadataSearchState()
    data class Results(val novel: NovelEntity, val candidates: List<NovelMetadataCandidate>) : MetadataSearchState()
    data class Error(val novel: NovelEntity, val message: String) : MetadataSearchState()
}

// Warm, sepia-toned reading theme - lower contrast than pure light/dark, meant to
// be easier on the eyes for long reading sessions (a common e-reader "paper" mode).
//
// NOTE: primaryContainer/onPrimaryContainer are explicitly set here too. Every other
// role above overrides lightColorScheme()'s default, but these two were left out -
// so anything using them (e.g. HomeScreen's "Browse All Novels" card) fell back to
// Material3's stock light-purple/dark-purple pair, which clashes with this warm/sepia
// palette and is what made that button look inconsistent with the rest of the theme.
private fun warmPaperColorScheme() = lightColorScheme(
    primary = Color(0xFF8B5E34),
    onPrimary = Color(0xFFFFFBF5),
    primaryContainer = Color(0xFFD9BE97),
    onPrimaryContainer = Color(0xFF3E2C1C),
    background = Color(0xFFF5ECD9),
    onBackground = Color(0xFF3E2C1C),
    surface = Color(0xFFF0E4CB),
    onSurface = Color(0xFF3E2C1C),
    surfaceVariant = Color(0xFFE6D7B8),
    onSurfaceVariant = Color(0xFF4E3B26)
)

private fun colorSchemeFor(theme: Theme) = when (theme) {
    Theme.LIGHT -> lightColorScheme()
    Theme.DARK -> darkColorScheme()
    Theme.WARM_PAPER -> warmPaperColorScheme()
}

class MainActivity : ComponentActivity() {

    private val novels = mutableStateListOf<NovelEntity>()
    private val chapters = mutableStateListOf<ChapterEntity>() // overrides already applied
    private val arcs = mutableStateListOf<ArcEntity>()
    private val recentlyRead = mutableStateListOf<NovelEntity>()
    private val inProgressNovels = mutableStateListOf<NovelEntity>()
    private val overriddenChapterIds = mutableStateOf<Set<String>>(emptySet())
    private val arcStartChapterIds = mutableStateOf<Set<String>>(emptySet())
    // Author of the fiction currently open in the reader, resolved once when entering
    // Screen.Reader (see the two entry points below) rather than looked up reactively
    // per-recomposition - it doesn't change across a Previous/Next hop within the same
    // fiction, only when a *different* fiction's reader is opened. Null covers both
    // "not resolved yet" and "this fiction has no linked author" (see NovelEntity.authorId).
    private val readerAuthor = mutableStateOf<AuthorEntity?>(null)
    // Backs Screen.Author - reloaded via LaunchedEffect whenever the authorId changes,
    // same "state lives in the Activity, screen just renders it" pattern as chapters/arcs.
    private val authorPageAuthor = mutableStateOf<AuthorEntity?>(null)
    private val authorPageNovels = mutableStateListOf<NovelEntity>()
    private val currentScreen = mutableStateOf<Screen>(Screen.Home)
    // Gates the branded splash (see SplashScreen.kt) shown for a moment on every
    // cold launch before the real UI (Home, or wherever currentScreen already
    // points) becomes visible. Lives here rather than as a Screen case since it's
    // not a navigable destination - nothing ever sets currentScreen back to it.
    private val showSplash = mutableStateOf(true)
    private val currentTheme = mutableStateOf(Theme.LIGHT)
    private val scanProgress = mutableStateOf<Pair<Int, Int>?>(null)  // (current, total) or null if not scanning
    private val scanMessage = mutableStateOf("")
    private val metadataSearchState = mutableStateOf<MetadataSearchState>(MetadataSearchState.Idle)
    private lateinit var db: AppDatabase
    private lateinit var scanner: ScannerImpl
    private lateinit var prefsManager: PreferencesManager
    private lateinit var contentRepo: TextChapterContentRepository
    // Stateless, can't throw, needs no Context - constructed eagerly rather than
    // alongside the other services in onCreate's try/catch.
    private val metadataProvider = GoogleBooksMetadataProvider()

    private val pickFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        uri?.let { selectedUri ->
            contentResolver.takePersistableUriPermission(selectedUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            lifecycleScope.launch {
                // Release the previously-persisted grant (if any) before overwriting it
                // below. Android caps persisted URI grants per app (OEM-dependent,
                // commonly low hundreds), and without this every re-pick of the library
                // folder accumulates one permanent, never-released grant - eventually
                // takePersistableUriPermission throws a SecurityException with no visible
                // cause. The old value has to be read before setLibraryUri overwrites it,
                // and only released if it's a different URI (re-picking the same folder
                // must not drop the grant just taken above).
                val oldUri = prefsManager.libraryUri.first()
                if (oldUri != null && oldUri != selectedUri.toString()) {
                    try {
                        contentResolver.releasePersistableUriPermission(
                            Uri.parse(oldUri),
                            Intent.FLAG_GRANT_READ_URI_PERMISSION
                        )
                    } catch (_: SecurityException) {
                        // Grant was already gone - nothing to clean up.
                    }
                }
                prefsManager.setLibraryUri(selectedUri.toString())
                startScan(selectedUri)
            }
        }
    }

    private suspend fun startScan(treeUri: Uri) {
        // startScan runs unattended on every app launch once a library folder has been
        // picked once (see the libraryUri.collect below), with no user interaction in
        // between. ScannerImpl already fails soft on SAF errors (revoked permissions,
        // deleted folders, etc), but this wraps the whole thing defensively too - a
        // stray DB exception here should never be allowed to crash the app on startup;
        // worst case the user sees a stale/partial library and can retry from Settings.
        // Tracks which novel IDs this scan pass found, so onScanCompleted below can remove
        // DB rows (and their cascaded arcs/chapters/overrides/progress) for novels whose
        // folder is gone - see bugs.md Bug 4 and Bug 5. A novel is marked seen the moment
        // its folder shows up in the listing (onNovelFolderSeen), BEFORE any I/O that can
        // fail for it - otherwise a novel that throws while its metadata/cover is read, or
        // while it's merged/upserted, would look identical to a deleted one and be
        // cascade-deleted along with its manual chapter edits and reading progress.
        val seenNovelIds = mutableSetOf<String>()
        // True only when this pass actually found an authors/ folder. When false, this pass
        // never got to look (transient SAF issue), so it must not be read as "the authors
        // were deleted" - see onAuthorsDiscovered and the authorId merge below.
        var authorsFolderFound = false
        // Shown after the scan if cleanup was deliberately skipped (see onScanCompleted).
        var cleanupNote: String? = null
        try {
            scanner.scanRoot(treeUri,
                onNovelFolderSeen = { novelId -> seenNovelIds.add(novelId) },
                onDiscovered = { scanned, novelFolder ->
                    try {
                        // scanRoot builds a fresh NovelEntity every scan - pageSize and
                        // readingStatus are always defaults on it, and description/genres/
                        // publishedDate/author come from this novel's metadata.json if one
                        // exists (readLocalMetadata in ScannerImpl), null otherwise. Upsert()
                        // REPLACEs the whole row, so without carrying values over from the
                        // existing row, a rescan would silently wipe pageSize/readingStatus,
                        // and - once a remote "Fetch info" lookup has actually run for this
                        // novel (existing.metadataFetchedAt != null) - would let a rescan
                        // clobber that curated remote data with an empty/stale local
                        // metadata.json. Before any remote fetch, prefer this scan's freshly
                        // read metadata.json values (so editing the file and rescanning
                        // actually takes effect), falling back to whatever was already saved
                        // only for fields this scan didn't find a value for.
                        //
                        // authorId is only conditionally carried over (unlike the free-text
                        // `author` right next to it): ScannerImpl resolves it fresh every
                        // scan from that scan's authors/ folder contents (see "Linking a
                        // fiction to an author" in AUTHOR_PAGE_AND_CHAPTER_REDESIGN.md). When
                        // that scan actually found authors/, a null `scanned.authorId` means
                        // "this scan looked and the link no longer resolves" (the
                        // authors/<id>.json was deleted or renamed), so it wins outright -
                        // falling back to `existing.authorId` would make a link permanent
                        // after its source file is gone. When the scan did NOT find authors/
                        // at all, it never got to look: a null `scanned.authorId` then says
                        // nothing about the link, so keep the existing one rather than
                        // silently dropping a working author card until the next scan that
                        // reaches authors/.
                        val existing = db.novelDao().findById(scanned.id)
                        val novel = if (existing != null) {
                            val remoteFetched = existing.metadataFetchedAt != null
                            scanned.copy(
                                pageSize = existing.pageSize,
                                readingStatus = existing.readingStatus,
                                author = scanned.author ?: existing.author,
                                authorId = if (authorsFolderFound) scanned.authorId else (scanned.authorId ?: existing.authorId),
                                description = if (remoteFetched) existing.description else (scanned.description ?: existing.description),
                                genres = if (remoteFetched) existing.genres else (scanned.genres ?: existing.genres),
                                remoteCoverUrl = existing.remoteCoverUrl,
                                publishedDate = if (remoteFetched) existing.publishedDate else (scanned.publishedDate ?: existing.publishedDate),
                                externalSourceUrl = existing.externalSourceUrl,
                                metadataFetchedAt = existing.metadataFetchedAt
                            )
                        } else scanned
                        db.novelDao().upsert(novel)
                        seenNovelIds.add(novel.id)
                        withContext(Dispatchers.Main) {
                            val idx = novels.indexOfFirst { it.id == novel.id }
                            if (idx >= 0) novels[idx] = novel else novels.add(novel)
                        }
                        // Scan this novel's chapters/arcs using the folder scanRoot already
                        // resolved, instead of re-listing the root and searching by name again.
                        scanner.scanChaptersForNovel(novelFolder, novel.id, db) { message ->
                            withContext(Dispatchers.Main) {
                                scanMessage.value = "Scanning ${novel.title}: $message"
                            }
                        }
                    } catch (e: Exception) {
                        withContext(Dispatchers.Main) {
                            scanMessage.value = "Skipped ${scanned.title}: ${e.message}"
                        }
                    }
                },
                onAuthorsDiscovered = { discoveredAuthors, found ->
                    authorsFolderFound = found
                    // Same diff-and-remove pattern scanChaptersForNovel already uses for
                    // arcs: upsert everything this scan found under authors/, then drop
                    // any previously-known author row that scan didn't see this time
                    // (its authors/<id>.json was deleted or renamed). Only when authors/
                    // was actually found - an empty list from a folder that couldn't be
                    // found must never be read as "delete every known author".
                    if (found) {
                        val seenIds = discoveredAuthors.map { it.id }.toSet()
                        discoveredAuthors.forEach { db.authorDao().upsert(it) }
                        db.authorDao().all().filter { it.id !in seenIds }.forEach { stale ->
                            db.authorDao().delete(stale.id)
                        }
                    }
                },
                onScanCompleted = { sawAnyNovelFolders ->
                    // See bugs.md Bug 4 (this used to be a `novels.clear()` in Settings'
                    // onRescan) and Bug 5. Deleting a novel row cascades to its arcs,
                    // chapters, chapter_overrides and reading_progress - none of which a
                    // rescan can regenerate - so one pass is not allowed to be proof of
                    // deletion on its own: a SAF provider may return a partial or empty
                    // listing. decideStaleNovels (unit-tested) skips cleanup entirely on an
                    // empty listing over a non-empty library, and otherwise only deletes a
                    // novel that was also missing on the previous completed scan.
                    val decision = decideStaleNovels(
                        sawAnyNovelFolders = sawAnyNovelFolders,
                        dbNovelIds = db.novelDao().all().map { it.id },
                        seenNovelIds = seenNovelIds,
                        pendingMissing = loadPendingMissingNovelIds()
                    )
                    if (decision.skipped) {
                        cleanupNote = "Scan found no novel folders, but the library isn't " +
                            "empty - skipped cleanup this pass to avoid losing data. " +
                            "Rescan to retry."
                    } else {
                        decision.deleteNow.forEach { db.novelDao().delete(it) }
                        savePendingMissingNovelIds(decision.pendingNext)
                        if (decision.deleteNow.isNotEmpty()) {
                            withContext(Dispatchers.Main) {
                                novels.removeAll { it.id in decision.deleteNow }
                            }
                        }
                        if (decision.pendingNext.isNotEmpty()) {
                            cleanupNote = "${decision.pendingNext.size} novel(s) not found this " +
                                "scan - will be removed if still missing next scan."
                        }
                    }
                },
                onProgress = { current, total, message ->
                    withContext(Dispatchers.Main) {
                        scanProgress.value = Pair(current, total)
                        scanMessage.value = message
                    }
                }
            )
            refreshRecentlyRead()
            withContext(Dispatchers.Main) {
                scanProgress.value = null
                scanMessage.value = cleanupNote ?: ""
            }
        } catch (e: Exception) {
            withContext(Dispatchers.Main) {
                scanProgress.value = null
                scanMessage.value = "Library scan failed: ${e.message}"
            }
        }
    }

    // Loads the raw scanned chapters for a novel and applies any saved chapter_overrides
    // (title/position) on top, so every screen downstream sees the "effective" chapter
    // list rather than raw scan data.
    private suspend fun loadNovelDetails(novel: NovelEntity) {
        val raw = db.chapterDao().forNovel(novel.id)
        val overrides = db.chapterOverrideDao().forNovel(novel.id)
        val overridesByChapterId = overrides.associateBy { it.chapterId }
        val rawIndexById = raw.withIndex().associate { (i, c) -> c.id to i }

        val effective = raw
            .map { chapter ->
                val override = overridesByChapterId[chapter.id]
                if (override?.titleOverride != null) chapter.copy(title = override.titleOverride) else chapter
            }
            .sortedBy { chapter -> overridesByChapterId[chapter.id]?.positionOverride ?: rawIndexById[chapter.id] ?: 0 }

        chapters.clear()
        chapters.addAll(effective)
        arcs.clear()
        arcs.addAll(db.arcDao().forNovel(novel.id))
        overriddenChapterIds.value = overridesByChapterId.keys
        arcStartChapterIds.value = overrides.filter { it.isArcStart }.map { it.chapterId }.toSet()
    }

    // Loads the AuthorEntity + every novel linked to it (NovelDao.byAuthor) for
    // Screen.Author. A missing/unknown authorId (author.json removed since the fiction
    // page or reader last resolved it) just leaves authorPageAuthor null - AuthorPage's
    // caller below treats that as "nothing to show" rather than crashing, same
    // never-fail-on-missing-optional-metadata guarantee the rest of the app follows.
    private suspend fun loadAuthorPage(authorId: String) {
        authorPageAuthor.value = db.authorDao().findById(authorId)
        authorPageNovels.clear()
        authorPageNovels.addAll(db.novelDao().byAuthor(authorId))
    }

    // Diffs the editor's edited chapter list against the raw scanned chapters and
    // persists per-chapter overrides only where something actually changed. If an edit
    // matches the scanned default again, any stale override for that chapter is removed
    // instead of being kept around with stale values.
    private suspend fun saveChapterEdits(novel: NovelEntity, edited: List<ChapterEntity>, arcStartIds: Set<String>) {
        val raw = db.chapterDao().forNovel(novel.id) // natural scan order, no overrides
        val rawById = raw.associateBy { it.id }
        val rawIndexById = raw.withIndex().associate { (i, c) -> c.id to i }

        edited.forEachIndexed { index, chapter ->
            val original = rawById[chapter.id] ?: return@forEachIndexed
            val titleOverride = if (chapter.title != original.title) chapter.title else null
            val positionOverride = if (index != rawIndexById[chapter.id]) index else null
            val isArcStart = chapter.id in arcStartIds

            if (titleOverride != null || positionOverride != null || isArcStart) {
                db.chapterOverrideDao().upsert(
                    ChapterOverrideEntity(
                        id = UUID.nameUUIDFromBytes("override:${chapter.id}".toByteArray()).toString(),
                        chapterId = chapter.id,
                        titleOverride = titleOverride,
                        positionOverride = positionOverride,
                        isArcStart = isArcStart
                    )
                )
            } else {
                db.chapterOverrideDao().delete(chapter.id)
            }
        }
        loadNovelDetails(novel)
    }

    // Novel ids that were missing from the most recently completed scan but not yet
    // deleted - see decideStaleNovels. Persisted (not in-memory) because this app scans
    // once per launch: a purely in-memory set would mean a genuinely deleted folder only
    // disappears after two scans in the same session. Stored as a plain string set; ids
    // that no longer exist in the DB are simply ignored.
    private fun loadPendingMissingNovelIds(): Set<String> =
        getSharedPreferences(SCAN_PREFS, MODE_PRIVATE)
            .getStringSet(PENDING_MISSING_KEY, emptySet())
            ?.toSet()
            ?: emptySet()

    private fun savePendingMissingNovelIds(ids: Set<String>) {
        getSharedPreferences(SCAN_PREFS, MODE_PRIVATE)
            .edit()
            .putStringSet(PENDING_MISSING_KEY, ids)
            .apply()
    }

    // Loads a chapter's text and opens the reader on it. A read failure (lost SAF
    // permission, provider hiccup, file moved or deleted) goes to ChapterLoadError - with
    // a retry - instead of opening the reader on an empty chapter that looks exactly like
    // a genuinely empty file, and against which reading progress would then be saved.
    private suspend fun openChapter(novelId: String, chapter: ChapterEntity) {
        currentScreen.value = when (val result = contentRepo.getTextContent(chapter.sourcePath)) {
            is ChapterLoadResult.Ok -> Screen.Reader(novelId, chapter, result.content.body)
            is ChapterLoadResult.Failed -> Screen.ChapterLoadError(novelId, chapter)
        }
    }

    private suspend fun saveReadingProgress(novelId: String, chapterId: String, progress: Float) {
        db.readingProgressDao().upsert(
            ReadingProgressEntity(
                novelId = novelId,
                chapterId = chapterId,
                position = progress,
                positionType = "PERCENTAGE",
                updatedAt = System.currentTimeMillis()
            )
        )
        refreshRecentlyRead()
    }

    private suspend fun refreshRecentlyRead() {
        val ids = db.readingProgressDao().recentNovelIds()
        val byId = novels.associateBy { it.id }
        recentlyRead.clear()
        recentlyRead.addAll(ids.mapNotNull { byId[it] })
        
        // Also refresh in-progress novels
        val inProgress = db.novelDao().byStatus("IN_PROGRESS")
        inProgressNovels.clear()
        inProgressNovels.addAll(inProgress)
    }

    // Kicks off a "Fetch info" search for one novel. User-triggered only (see
    // NovelDetailScreen's info action) - never called automatically during a scan.
    private fun fetchMetadataFor(novel: NovelEntity) {
        metadataSearchState.value = MetadataSearchState.Loading(novel)
        lifecycleScope.launch {
            try {
                val results = metadataProvider.search(novel.title)
                metadataSearchState.value = MetadataSearchState.Results(novel, results)
            } catch (e: Exception) {
                metadataSearchState.value = MetadataSearchState.Error(novel, "Couldn't reach the metadata source: ${e.message}")
            }
        }
    }

    // Persists a user-confirmed match and refreshes every in-memory copy of this novel
    // (the library list and, if it's the screen currently on screen, NovelDetail) so the
    // new info shows up immediately without navigating away and back.
    private fun applyMetadata(novel: NovelEntity, candidate: NovelMetadataCandidate) {
        lifecycleScope.launch {
            try {
                db.novelDao().updateMetadata(
                    novelId = novel.id,
                    description = candidate.description,
                    genres = candidate.categories.joinToString(", ").ifBlank { null },
                    remoteCoverUrl = candidate.thumbnailUrl,
                    publishedDate = candidate.publishedDate,
                    externalSourceUrl = candidate.infoLink,
                    fetchedAt = System.currentTimeMillis()
                )
                val updated = db.novelDao().findById(novel.id) ?: return@launch
                val idx = novels.indexOfFirst { it.id == updated.id }
                if (idx >= 0) novels[idx] = updated
                val screen = currentScreen.value
                if (screen is Screen.NovelDetail && screen.novel.id == updated.id) {
                    currentScreen.value = Screen.NovelDetail(updated)
                }
                metadataSearchState.value = MetadataSearchState.Idle
            } catch (e: Exception) {
                metadataSearchState.value = MetadataSearchState.Error(novel, "Couldn't save the fetched info: ${e.message}")
            }
        }
    }

    // Shared fallback UI for anything that throws before/while the real screen renders.
    // Pulled out so BOTH the service-construction guard, the setContent guard, and the
    // saved-crash check below can show the same "here's exactly what broke" screen
    // instead of a silent process death - a stack trace on-screen beats needing
    // adb/logcat to debug a phone-only crash report.
    private fun renderCrashScreen(title: String, details: String) {
        setContent {
            MaterialTheme {
                androidx.compose.foundation.layout.Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp)
                ) {
                    Text(title, style = MaterialTheme.typography.titleLarge)
                    // Same BuildConfig.VERSION_NAME used in Settings' About line -
                    // worth having on a crash report screen specifically, since "what
                    // version were they on" is the first thing a bug report needs.
                    Text(
                        "ARKster v${BuildConfig.VERSION_NAME}",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                    androidx.compose.foundation.lazy.LazyColumn(modifier = Modifier.padding(top = 16.dp)) {
                        item {
                            Text(details, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
    }

    private fun renderCrashScreen(e: Throwable) {
        renderCrashScreen(
            "ARKster failed to start",
            (e::class.java.name + ": " + e.message) + "\n\n" +
                e.stackTrace.take(30).joinToString("\n") { "  at $it" }
        )
    }

    companion object {
        private const val CRASH_PREFS = "arkster_crash_info"
        private const val CRASH_KEY = "last_crash"
        private const val SCAN_PREFS = "arkster_scan_state"
        private const val PENDING_MISSING_KEY = "pending_missing_novel_ids"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Safety net of last resort. The try/catch blocks below only catch exceptions
        // thrown synchronously on THIS call stack - they cannot catch anything thrown
        // inside a lifecycleScope.launch { } coroutine body (theme.collect, libraryUri.
        // collect, etc.), since those run on their own dispatcher and throw well after
        // the launch{} call that started them has already returned. An uncaught
        // exception there crashes the process instantly with nothing on screen and
        // nothing catchable here - which is exactly what "opens and immediately exits,
        // no error screen" looks like. Installing a global handler is the only way to
        // observe it: it can't stop the crash (the process still has to die), but it
        // persists the trace first so the NEXT launch can show it.
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                getSharedPreferences(CRASH_PREFS, MODE_PRIVATE).edit()
                    .putString(
                        CRASH_KEY,
                        "ARKster v${BuildConfig.VERSION_NAME}\n\n" +
                            (throwable::class.java.name + ": " + throwable.message) + "\n\n" +
                            throwable.stackTrace.take(30).joinToString("\n") { "  at $it" }
                    )
                    .commit() // commit(), not apply() - must be on disk before the process dies
            } catch (_: Throwable) {
                // Never let the crash handler itself throw and mask the original crash.
            }
            previousHandler?.uncaughtException(thread, throwable)
        }

        // If the previous launch crashed, show that trace now instead of trying to
        // start normally again (which would likely just crash the same way a second
        // time with nothing new learned).
        val crashPrefs = getSharedPreferences(CRASH_PREFS, MODE_PRIVATE)
        val lastCrash = crashPrefs.getString(CRASH_KEY, null)
        if (lastCrash != null) {
            crashPrefs.edit().remove(CRASH_KEY).apply()
            renderCrashScreen("ARKster crashed last time it opened", lastCrash)
            return
        }

        // AppDatabase.create() (and the other service objects below) are the very first
        // things onCreate does, before setContent ever runs. Room.databaseBuilder(...).build()
        // in particular locates its generated *_Impl class via reflection at *runtime*, not
        // a compile-time link - a stale/corrupted incremental kapt cache (common after a CI
        // rebuild) can compile clean and still throw the instant this line runs, taking the
        // whole app down before a single frame is drawn - "installs fine, crashes on open,
        // never even shows a screen". Wrapping this means a failure here shows an error
        // screen with the real exception instead of a silent, undebuggable instant crash.
        try {
            db = AppDatabase.create(this)
            scanner = ScannerImpl(this)
            prefsManager = PreferencesManager(this)
            contentRepo = TextChapterContentRepository(this)
        } catch (e: DatabaseDowngradeException) {
            // Room refusing to open a database written by a newer version of the app - not
            // the "crashed before drawing a single frame" failure the catch-all below is
            // for. The message is already user-facing (AppDatabase.create()), so show it
            // directly instead of a class-name-plus-stack-trace screen.
            renderCrashScreen("Can't open your library", e.message ?: "")
            return
        } catch (e: Throwable) {
            renderCrashScreen(e)
            return
        }

        // Restore saved library URI and auto-scan. This runs unattended on every launch
        // once a library has been picked once, before the user has touched anything -
        // startScan() already fails soft internally, but this outer catch is the last
        // line of defense so that literally nothing thrown on this path (a malformed
        // saved URI via Uri.parse, an unexpected DB error, etc) can crash the app on
        // startup. An uncaught exception here previously did exactly that.
        lifecycleScope.launch {
            prefsManager.libraryUri.collect { uri ->
                if (uri != null && novels.isEmpty()) {
                    try {
                        startScan(Uri.parse(uri))
                    } catch (e: Exception) {
                        scanProgress.value = null
                        scanMessage.value = "Couldn't load your library: ${e.message}"
                    }
                }
            }
        }

        // Watch theme preference
        lifecycleScope.launch {
            prefsManager.theme.collect { theme ->
                currentTheme.value = theme
            }
        }

        // Everything from here down (status-bar theming, HomeScreen and its new
        // empty-library state, etc.) is new UI code that runs on literally every cold
        // launch, before the user touches anything - and unlike the service construction
        // above, it was NOT guarded. The first composition pass of setContent() runs
        // synchronously on this call stack, so any exception thrown while building this
        // tree (a bad Icon reference, a null somewhere in HomeScreen, etc.) was previously
        // propagating straight past this function and crashing the process outright, with
        // no on-screen trace to debug from. Wrapping it surfaces the same diagnostic
        // screen as the guard above instead of a silent crash.
        try {
            renderMainContent()
        } catch (e: Throwable) {
            renderCrashScreen(e)
        }
    }

    private fun renderMainContent() {
        setContent {
            val colorScheme = colorSchemeFor(currentTheme.value)
            MaterialTheme(colorScheme = colorScheme) {
                // The activity's manifest theme is static (always light), so without this
                // the system status bar icons stay dark-on-dark whenever the user picks
                // the Dark theme in Settings, and dark-on-light for Warm Paper's lower
                // contrast background - both unreadable. Recompute on every theme change
                // instead of once, since currentTheme can change at runtime.
                val view = LocalView.current

                if (showSplash.value) {
                    // Splash always renders on its own solid-black canvas (see
                    // SplashScreen.kt) regardless of the selected reader theme, so force
                    // light/white status bar icons here rather than deriving them from
                    // colorScheme.background like the real content below does, and paint
                    // the status bar itself black to match that canvas (see the SideEffect
                    // below for why statusBarColor needs to be set explicitly at all).
                    SideEffect {
                        WindowCompat.getInsetsController(window, view).isAppearanceLightStatusBars = false
                        window.statusBarColor = Color.Black.toArgb()
                    }
                    SplashScreen(onFinished = { showSplash.value = false })
                    return@MaterialTheme
                }

                // The manifest's android:theme is a fixed system light theme, so its
                // statusBarColor default never tracks Light/Dark/Warm Paper - the status
                // bar stayed one fixed color while everything below it changed, sticking
                // out against every theme but the one that happened to match the default.
                // Painting it with the resolved background on every theme change (not just
                // fixing the icon color above) makes the status bar read as part of the
                // app's surface instead of a leftover system chrome strip.
                SideEffect {
                    WindowCompat.getInsetsController(window, view).isAppearanceLightStatusBars =
                        colorScheme.background.luminance() > 0.5f
                    window.statusBarColor = colorScheme.background.toArgb()
                }

                // The manifest's android:theme is a fixed system light theme (needed before
                // Compose ever runs), and MaterialTheme's colorScheme only styles the widgets
                // that explicitly read it - it does NOT paint the window/root background for
                // you. Without an explicit background here, any area not covered by a themed
                // widget (status bar edge-to-edge gaps, screen transition frames, etc.) shows
                // the underlying light window background regardless of Dark/Warm Paper being
                // selected - the theme "not applying evenly" that users see when switching
                // themes. Painting the root with the resolved background fixes that.
                //
                // Surface (not a plain Column + .background()) is required here, not just
                // for the paint: Surface is what sets LocalContentColor to `contentColor`
                // for everything composed inside it. A plain Column().background(...) paints
                // the background fine but never touches LocalContentColor, which is left at
                // its hardcoded default (black) - so every Text()/Icon() below that doesn't
                // pass an explicit `color` renders black regardless of theme. That was
                // invisible in Light/Warm Paper (black-on-light already looks intentional)
                // but unreadable in Dark theme (black-on-near-black). Routing the whole tree
                // through Surface fixes it for every screen at once instead of patching each
                // Text() call individually.
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = colorScheme.background,
                    contentColor = colorScheme.onBackground
                ) {
                Column(
                    modifier = Modifier.fillMaxSize()
                ) {
                    val savedUri = prefsManager.libraryUri.collectAsState(initial = null)

                    when (currentScreen.value) {
                        is Screen.Home -> {
                            HomeScreen(
                                novels = novels,
                                inProgressNovels = inProgressNovels,
                                onNovelClick = { novel ->
                                    lifecycleScope.launch {
                                        loadNovelDetails(novel)
                                        currentScreen.value = Screen.NovelDetail(novel)
                                    }
                                },
                                onContinueReading = { novel ->
                                    lifecycleScope.launch {
                                        val lastProgress = db.readingProgressDao().forNovel(novel.id)
                                        if (lastProgress != null) {
                                            val chapter = db.chapterDao().findById(lastProgress.chapterId)
                                            if (chapter != null) {
                                                // "Continue Reading" used to jump straight into
                                                // Screen.Reader without ever calling
                                                // loadNovelDetails(), unlike every other path into
                                                // the reader - so `chapters`/`arcs` could still hold
                                                // a *different* novel's data (or be empty) here.
                                                // That was harmless before Stage 3, since ReaderScreen
                                                // didn't read them; now Previous/Next need the
                                                // correctly-scoped chapter list to compute neighbors.
                                                loadNovelDetails(novel)
                                                readerAuthor.value = novel.authorId?.let { db.authorDao().findById(it) }
                                                openChapter(novel.id, chapter)
                                            }
                                        } else {
                                            loadNovelDetails(novel)
                                            currentScreen.value = Screen.NovelDetail(novel)
                                        }
                                    }
                                },
                                onBrowseClick = { currentScreen.value = Screen.FictionBrowse },
                                onSettingsClick = { currentScreen.value = Screen.Settings },
                                onSearch = { query ->
                                    if (query.isNotEmpty()) {
                                        currentScreen.value = Screen.FictionBrowse
                                    }
                                },
                                onSelectFolderClick = { pickFolder.launch(null) }
                            )
                        }

                        is Screen.FictionBrowse -> {
                            FictionBrowseScreen(
                                novels = novels,
                                onNovelSelected = { novel ->
                                    lifecycleScope.launch {
                                        loadNovelDetails(novel)
                                        currentScreen.value = Screen.NovelDetail(novel)
                                    }
                                },
                                onBack = { currentScreen.value = Screen.Home }
                            )
                        }

                        is Screen.NovelDetail -> {
                            val novel = (currentScreen.value as Screen.NovelDetail).novel
                            NovelDetailScreen(
                                novel = novel,
                                chapters = chapters,
                                arcs = arcs,
                                overriddenChapterIds = overriddenChapterIds.value,
                                onBack = { currentScreen.value = Screen.Home },
                                onChapterSelected = { chapter ->
                                    lifecycleScope.launch {
                                        // Mark novel as IN_PROGRESS when starting to read
                                        db.novelDao().updateReadingStatus(novel.id, NovelStatus.IN_PROGRESS.name)
                                        refreshRecentlyRead()
                                        readerAuthor.value = novel.authorId?.let { db.authorDao().findById(it) }
                                        openChapter(novel.id, chapter)
                                    }
                                },
                                onResizePages = { pageSize ->
                                    lifecycleScope.launch {
                                        db.novelDao().updatePageSize(novel.id, pageSize)
                                    }
                                },
                                onEditClick = { currentScreen.value = Screen.ChapterEditor(novel) },
                                onFetchInfoClick = { fetchMetadataFor(novel) },
                                onAuthorClick = {
                                    val authorId = novel.authorId
                                    if (authorId != null) {
                                        currentScreen.value = Screen.Author(authorId, from = currentScreen.value)
                                    }
                                }
                            )
                        }

                        is Screen.Reader -> {
                            val reader = currentScreen.value as Screen.Reader
                            // `chapters`/`arcs` are scoped to whichever novel was last loaded via
                            // loadNovelDetails() - both paths that create Screen.Reader now call
                            // it first (see onContinueReading/onChapterSelected above), so this is
                            // safe to read directly rather than re-querying the DB here.
                            val novel = novels.firstOrNull { it.id == reader.novelId }
                            val currentIndex = chapters.indexOfFirst { it.id == reader.chapter.id }
                            val previousChapter = chapters.getOrNull(currentIndex - 1).takeIf { currentIndex > 0 }
                            val nextChapter = chapters.getOrNull(currentIndex + 1).takeIf { currentIndex >= 0 }
                            val arcTitle = reader.chapter.arcId?.let { arcId -> arcs.firstOrNull { it.id == arcId }?.name }
                            // Arc cover -> fiction cover -> null (renders the placeholder) - see
                            // bugs.md Bug 3b. Resolved here rather than in ReaderScreen so it stays
                            // decoupled from ArcEntity/NovelEntity, same rationale as novelTitle/arcTitle.
                            val readerCoverUri = reader.chapter.arcId
                                ?.let { arcId -> arcs.firstOrNull { it.id == arcId }?.coverUri }
                                ?: novel?.coverUri
                            ReaderScreen(
                                chapter = reader.chapter,
                                content = reader.content,
                                appTheme = currentTheme.value,
                                novelTitle = novel?.title,
                                arcTitle = arcTitle,
                                coverUri = readerCoverUri,
                                author = readerAuthor.value,
                                onBack = { progress ->
                                    lifecycleScope.launch {
                                        saveReadingProgress(reader.novelId, reader.chapter.id, progress)
                                        currentScreen.value = Screen.Home
                                    }
                                },
                                onBackToFiction = { progress ->
                                    if (novel != null) {
                                        lifecycleScope.launch {
                                            saveReadingProgress(reader.novelId, reader.chapter.id, progress)
                                            currentScreen.value = Screen.NovelDetail(novel)
                                        }
                                    }
                                },
                                onPrevious = previousChapter?.let { prev ->
                                    { progress: Float ->
                                        lifecycleScope.launch {
                                            saveReadingProgress(reader.novelId, reader.chapter.id, progress)
                                            openChapter(reader.novelId, prev)
                                        }
                                    }
                                },
                                onNext = nextChapter?.let { next ->
                                    { progress: Float ->
                                        lifecycleScope.launch {
                                            saveReadingProgress(reader.novelId, reader.chapter.id, progress)
                                            openChapter(reader.novelId, next)
                                        }
                                    }
                                },
                                onAuthorClick = {
                                    val authorId = readerAuthor.value?.id
                                    if (authorId != null) {
                                        currentScreen.value = Screen.Author(authorId, from = currentScreen.value)
                                    }
                                }
                            )
                        }

                        is Screen.ChapterLoadError -> {
                            val screen = currentScreen.value as Screen.ChapterLoadError
                            ChapterLoadErrorScreen(
                                chapterTitle = screen.chapter.title,
                                onRetry = {
                                    lifecycleScope.launch { openChapter(screen.novelId, screen.chapter) }
                                },
                                onBack = {
                                    val novel = novels.firstOrNull { it.id == screen.novelId }
                                    currentScreen.value =
                                        if (novel != null) Screen.NovelDetail(novel) else Screen.Home
                                }
                            )
                        }

                        is Screen.ChapterEditor -> {
                            val novel = (currentScreen.value as Screen.ChapterEditor).novel
                            ChapterEditorScreen(
                                chapters = chapters,
                                initialArcStartIds = arcStartChapterIds.value,
                                onSave = { updatedChapters, arcStartIds ->
                                    saveChapterEdits(novel, updatedChapters, arcStartIds)
                                },
                                onBack = { currentScreen.value = Screen.NovelDetail(novel) }
                            )
                        }

                        is Screen.Author -> {
                            val screen = currentScreen.value as Screen.Author
                            // Reload whenever the authorId changes (tapping into a
                            // different author's page while one is already showing isn't
                            // a real path today, but this keeps the screen correct if it
                            // ever is) - not on every recomposition.
                            LaunchedEffect(screen.authorId) {
                                loadAuthorPage(screen.authorId)
                            }
                            val author = authorPageAuthor.value
                            if (author != null) {
                                AuthorPageScreen(
                                    author = author,
                                    novels = authorPageNovels,
                                    onBack = { currentScreen.value = screen.from },
                                    onNovelClick = { novel ->
                                        lifecycleScope.launch {
                                            loadNovelDetails(novel)
                                            currentScreen.value = Screen.NovelDetail(novel)
                                        }
                                    }
                                )
                            }
                        }

                        is Screen.Settings -> {
                            SettingsScreen(
                                currentTheme = currentTheme.value,
                                hasLibrary = savedUri.value != null,
                                onThemeSelected = { theme ->
                                    lifecycleScope.launch {
                                        prefsManager.setTheme(theme)
                                    }
                                },
                                onRescan = {
                                    val currentUri = savedUri.value
                                    if (currentUri != null) {
                                        lifecycleScope.launch {
                                            // No novels.clear() here - see bugs.md Bug 4.
                                            // startScan's onScanCompleted now reconciles
                                            // stale novels against the DB once the scan
                                            // actually finishes, instead of blanking the
                                            // visible library up front and hoping the scan
                                            // fully repopulates it.
                                            startScan(Uri.parse(currentUri))
                                        }
                                    } else {
                                        // No library selected yet - "Rescan" would previously
                                        // silently do nothing here. Send the user to the
                                        // picker instead.
                                        pickFolder.launch(null)
                                    }
                                },
                                onPrivacyPolicy = { currentScreen.value = Screen.PrivacyPolicy },
                                onTermsAndConditions = { currentScreen.value = Screen.TermsAndConditions },
                                onBack = { currentScreen.value = Screen.Home }
                            )
                        }

                        is Screen.PrivacyPolicy -> {
                            LegalDocumentScreen(
                                title = "Privacy Policy",
                                sections = LegalContent.privacyPolicy,
                                onBack = { currentScreen.value = Screen.Settings }
                            )
                        }

                        is Screen.TermsAndConditions -> {
                            LegalDocumentScreen(
                                title = "Terms & Conditions",
                                sections = LegalContent.termsAndConditions,
                                onBack = { currentScreen.value = Screen.Settings }
                            )
                        }
                    }
                }
                }

                // The lookup runs on lifecycleScope, so it outlives the fiction page it was
                // started from. This dialog is a top-level overlay, not scoped to that page:
                // without a check, tapping "Fetch info", backing out (or dismissing the
                // loading dialog) and opening another fiction made the result pop up over
                // whatever was on screen - and tapping a candidate then wrote the fetched
                // info onto the ORIGINAL novel (state.novel), with nothing visible to say so.
                // Results/Error are therefore only shown, and only applied, while that same
                // novel's page is the current screen; otherwise they are silently dropped.
                // Loading has no apply action to misattribute, so it's always safe to show.
                val detailNovelId = (currentScreen.value as? Screen.NovelDetail)?.novel?.id
                when (val state = metadataSearchState.value) {
                    is MetadataSearchState.Loading -> {
                        MetadataSearchDialog(
                            novelTitle = state.novel.title,
                            isLoading = true,
                            errorMessage = null,
                            candidates = emptyList(),
                            onCandidateSelected = {},
                            onDismiss = { metadataSearchState.value = MetadataSearchState.Idle }
                        )
                    }
                    is MetadataSearchState.Results -> {
                        if (state.novel.id == detailNovelId) {
                            MetadataSearchDialog(
                                novelTitle = state.novel.title,
                                isLoading = false,
                                errorMessage = null,
                                candidates = state.candidates,
                                onCandidateSelected = { candidate -> applyMetadata(state.novel, candidate) },
                                onDismiss = { metadataSearchState.value = MetadataSearchState.Idle }
                            )
                        } else {
                            LaunchedEffect(state) { metadataSearchState.value = MetadataSearchState.Idle }
                        }
                    }
                    is MetadataSearchState.Error -> {
                        if (state.novel.id == detailNovelId) {
                            MetadataSearchDialog(
                                novelTitle = state.novel.title,
                                isLoading = false,
                                errorMessage = state.message,
                                candidates = emptyList(),
                                onCandidateSelected = {},
                                onDismiss = { metadataSearchState.value = MetadataSearchState.Idle }
                            )
                        } else {
                            LaunchedEffect(state) { metadataSearchState.value = MetadataSearchState.Idle }
                        }
                    }
                    is MetadataSearchState.Idle -> {}
                }
            }
        }
    }
}
