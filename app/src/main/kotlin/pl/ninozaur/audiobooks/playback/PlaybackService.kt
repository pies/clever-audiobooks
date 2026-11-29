package pl.ninozaur.audiobooks.playback

import androidx.media3.session.MediaConstants
import android.app.PendingIntent
import android.content.Intent
import android.view.KeyEvent
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.CommandButton
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSession.MediaItemsWithStartPosition
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import java.time.LocalDate
import java.time.LocalTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.guava.future
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import pl.ninozaur.audiobooks.MainActivity
import pl.ninozaur.audiobooks.R
import pl.ninozaur.audiobooks.app
import pl.ninozaur.audiobooks.data.Book
import pl.ninozaur.audiobooks.data.Track
import pl.ninozaur.audiobooks.library.partTitles
import pl.ninozaur.audiobooks.library.AutoDownloadWorker
import pl.ninozaur.audiobooks.library.DownloadWorker
import pl.ninozaur.audiobooks.library.PauseMaps
import pl.ninozaur.audiobooks.library.authorKey
import pl.ninozaur.audiobooks.library.formatIndex
import pl.ninozaur.audiobooks.library.nextInSeries
import pl.ninozaur.audiobooks.library.normalizeTitle
import pl.ninozaur.audiobooks.library.searchBooks
import pl.ninozaur.audiobooks.library.shelves

/**
 * Plays books. A book is a playlist of its tracks; media ids are "book:<id>" for a whole book
 * (what the app and Android Auto ask to play) and "book:<id>:<track>" for queue items.
 * Around the player ([BookPlayer]: chapters, skips): smart rewind, the sleep timer (and the night
 * one), the per-book sound ([AudioEffects]), listening statistics, and Android Auto's library.
 */
class PlaybackService : MediaLibraryService() {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
  private lateinit var exo: ExoPlayer
  private lateinit var player: BookPlayer
  private lateinit var session: MediaLibrarySession
  private var saver: Job? = null
  private lateinit var sleep: SleepTimer
  private val effects = AudioEffects()
  private val db get() = app.db.books()
  private val settings get() = app.settings

  /** When the listener paused (0: playing, or a fresh book): for smart rewind. */
  private var pausedAt = 0L

  /** A seek to where another device left off: already saved, not a change of this device's. */
  private var syncedSeek = false

  /** Another device moved a book's place: if it's loaded here and paused, it goes there too. */
  private fun followSync() {
    scope.launch {
      pl.ninozaur.audiobooks.library.Sync.placeMoved.collect { id ->
        if (currentBookId() != id || player.isPlaying) return@collect
        val book = db.book(id) ?: return@collect
        if (book.trackIndex >= player.mediaItemCount) return@collect
        syncedSeek = true
        player.seekTo(book.trackIndex, book.positionMs)
        player.setPlaybackSpeed(book.speed)
        // Smart rewind on resuming counts from when it was played there.
        pausedAt = book.lastPlayedAt
      }
    }
  }
  /** Listening time not yet counted in the statistics. */
  private var listenTick = 0L
  private var loadedBook: Book? = null
  /** Android Auto's connections, which get their own buttons (speed, equaliser). */
  private val carControllers = mutableSetOf<MediaSession.ControllerInfo>()

  override fun attachBaseContext(base: android.content.Context) = super.attachBaseContext(pl.ninozaur.audiobooks.AppLanguage.wrap(base))

  override fun onCreate() {
    super.onCreate()
    // Shares are streamed over HTTP, with the login if the share has one; files and phone
    // folders go through the default sources.
    val http = OkHttpDataSource.Factory(
      pl.ninozaur.audiobooks.remote.WebDav.client.newBuilder().addInterceptor { chain ->
        val req = chain.request()
        val auth = app.settings.authFor(req.url.toString())
        chain.proceed(if (auth != null) req.newBuilder().header("Authorization", auth).build() else req)
      }.build()
    )
    exo = ExoPlayer.Builder(this)
      .setMediaSourceFactory(DefaultMediaSourceFactory(DefaultDataSource.Factory(this, http)))
      .setAudioAttributes(
        AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(),
        /* handleAudioFocus = */ true,
      )
      .setHandleAudioBecomingNoisy(true)
      .setWakeMode(C.WAKE_MODE_NETWORK)
      .build()
    player = BookPlayer(exo, settings)
    followSync()
    player.addListener(object : Player.Listener {
      override fun onIsPlayingChanged(isPlaying: Boolean) {
        savePosition()
        if (isPlaying) { listenTick = SystemClock.elapsedRealtime(); startSaver() } else { countListening(); saver?.cancel() }
      }

      override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        if (!playWhenReady) { pausedAt = System.currentTimeMillis(); pl.ninozaur.audiobooks.library.Sync.soon(this@PlaybackService); return }
        resumed()
      }

      override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        savePosition()
        player.refreshTitle()
        downloadAhead()
      }

      override fun onPlayerError(error: androidx.media3.common.PlaybackException) = playbackFailed(error)

      // Seeks, including the sleep timer's step back, are saved right away.
      override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) {
        if (reason == Player.DISCONTINUITY_REASON_SEEK) {
          if (syncedSeek) syncedSeek = false else savePosition()
          if (sleep.isRunning) sleep.noteInteraction()
          player.refreshTitle()
        }
      }

      override fun onPlaybackStateChanged(state: Int) {
        if (state == Player.STATE_ENDED) finished()
        // Playing again: the "can't reach" message goes.
        if (state == Player.STATE_READY && failure != null) {
          failure = null
          session.setPlaybackException(null)
        }
        // Some files have no length the scan can read ("Leviathan Falls"); the player knows it once loaded.
        if (state == Player.STATE_READY && exo.duration != C.TIME_UNSET) {
          val id = currentBookId() ?: return
          val idx = exo.currentMediaItemIndex
          val ms = exo.duration
          scope.launch { if (db.setUnknownDuration(id, idx, ms) > 0) db.sumDuration(id) }
        }
      }

      override fun onPlaybackParametersChanged(params: androidx.media3.common.PlaybackParameters) {
        val id = currentBookId() ?: return
        scope.launch { db.saveSpeed(id, params.speed) }
        publishButtons()
      }

      override fun onAudioSessionIdChanged(audioSessionId: Int) {
        loadedBook?.let { applyAudio(it) }
      }
    })
    val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
    sleep = SleepTimer(
      this, player, scope, ::publishSleep,
      chapterEnd = { player.chapterEndInFile() }, onAsleep = ::fellAsleep,
      nextPause = { track, from -> pausesOf(track)?.let { PauseMaps.nextPauseStart(it, from, 20_000) } },
      sentenceStart = { track, at -> pausesOf(track)?.let { PauseMaps.sentenceStart(it, at, 10_000) } },
    )
    session = MediaLibrarySession.Builder(this, player, Callback())
      .setSessionActivity(open)
      .setMediaButtonPreferences(mediaButtons())
      .build()
  }

  override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession = session

  /**
   * Stays in the foreground for a minute after the sleep timer paused playback: Android only lets
   * foreground apps read the accelerometer, and a shake then means "I'm still listening".
   */
  override fun onUpdateNotification(session: MediaSession, startInForegroundRequired: Boolean) {
    super.onUpdateNotification(session, startInForegroundRequired || (::sleep.isInitialized && sleep.inGrace))
  }

  override fun onTaskRemoved(rootIntent: Intent?) {
    if (!player.playWhenReady || player.mediaItemCount == 0) stopSelf()
  }

  override fun onDestroy() {
    sleep.release()
    countListening()
    runBlocking { savePositionNow() }
    effects.release()
    session.release()
    exo.release()
    scope.cancel()
    super.onDestroy()
  }

  private fun currentBookId(): Long? = player.currentMediaItem?.mediaId?.let { parseBookId(it) }

  private fun startSaver() {
    saver?.cancel()
    saver = scope.launch {
      while (isActive) {
        delay(1_000)
        player.refreshTitle()
        if (SystemClock.elapsedRealtime() - listenTick >= 30_000) countListening()
        if ((SystemClock.elapsedRealtime() / 1000) % 5 == 0L) savePositionNow()
      }
    }
  }

  /** Adds the listening time since the last count to today's statistics. */
  private fun countListening() {
    val id = currentBookId() ?: return
    val now = SystemClock.elapsedRealtime()
    val ms = now - listenTick
    listenTick = now
    if (ms in 1..10 * 60_000) scope.launch { db.addListening(LocalDate.now().toEpochDay(), id, ms) }
  }

  private fun savePosition(finished: Boolean = false) {
    scope.launch { savePositionNow(finished) }
  }

  private suspend fun savePositionNow(finished: Boolean = false) {
    val id = currentBookId() ?: return
    val idx = player.currentMediaItemIndex
    val pos = if (finished) 0L else player.currentPosition.coerceAtLeast(0)
    db.savePosition(id, if (finished) 0 else idx, pos, finished)
    app.settings.lastBookId = id
  }

  /**
   * Playback starts or resumes: step back for the time away (smart rewind), maybe start the night
   * sleep timer, and pick up chapters found since the book was loaded.
   */
  private fun resumed() {
    val away = if (pausedAt > 0) System.currentTimeMillis() - pausedAt else 0
    pausedAt = 0
    if (settings.smartRewind && away > 0) {
      val back = smartRewindMs(away)
      if (back > 0) {
        // Back to the start of a sentence, not into the middle of a word.
        val idx = player.currentMediaItemIndex
        val target = (player.currentPosition - back).coerceAtLeast(0)
        player.seekTo(idx, pausesOf(idx)?.let { PauseMaps.sentenceStart(it, target, 4_000) } ?: target)
      }
    }
    if (sleep.isRunning) sleep.noteInteraction()
    if (settings.nightTimer && !sleep.isRunning && inNight(LocalTime.now().let { it.hour * 60 + it.minute }, settings.nightFrom, settings.nightTo)) {
      startSleep(settings.sleepDurationMs)
    }
    val id = currentBookId() ?: return
    scope.launch {
      val chapters = db.chapters(id)
      if (chapters != player.chapters) player.chapters = chapters
    }
    downloadAhead()
  }

  // ---------- books on shares ----------
  private var failure: androidx.media3.common.PlaybackException? = null
  private var retriedTrack = -1
  private var retriedAt = 0L

  /**
   * Playing from a share failed. If the file is on the phone by now, or the share answers at its
   * other address, playback goes on from the same place; otherwise the phone, lock screen and car
   * say why, and the place is kept.
   */
  private fun playbackFailed(error: androidx.media3.common.PlaybackException) {
    val id = currentBookId() ?: return
    val idx = player.currentMediaItemIndex
    val pos = player.currentPosition.coerceAtLeast(0)
    scope.launch {
      savePositionNow()
      val book = db.book(id) ?: return@launch
      val tracks = db.tracks(id)
      val track = tracks.getOrNull(idx) ?: return@launch
      // Only network trouble with a share's book; anything else the player reports itself.
      if (!book.isRemote || error.errorCode !in 2000..2999) return@launch
      pl.ninozaur.audiobooks.remote.Shares.check()
      val playedFrom = player.currentMediaItem?.localConfiguration?.uri?.toString()
      val now = SystemClock.elapsedRealtime()
      val canTryAgain = pl.ninozaur.audiobooks.remote.streamUrl(track.playUri) != playedFrom
      if (canTryAgain && !(retriedTrack == idx && now - retriedAt < 60_000)) {
        retriedTrack = idx
        retriedAt = now
        val queue = queueFor(id) ?: return@launch
        player.setMediaItems(queue.mediaItems, idx, pos)
        player.prepare()
        player.play()
        return@launch
      }
      val share = pl.ninozaur.audiobooks.remote.Shares.serverFor(track.uri)?.name ?: getString(R.string.the_shared_folder)
      val onPhone = tracks.count { it.localUri != null }
      val message = getString(if (onPhone == 0) R.string.cant_reach_share else R.string.cant_reach_share_rest, share)
      failure = androidx.media3.common.PlaybackException(message, error, androidx.media3.common.PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)
      session.setPlaybackException(failure)
    }
  }

  /**
   * A book playing from a share is downloaded as the user chose in Settings: the whole book
   * (on WiFi, the file playing now first), or the next hour of it; or nothing.
   */
  private fun downloadAhead() {
    val mode = settings.fromShare
    if (mode == "stream") return
    val id = currentBookId() ?: return
    val idx = player.currentMediaItemIndex
    val pos = player.currentPosition.coerceAtLeast(0)
    scope.launch {
      val book = db.book(id) ?: return@launch
      if (!book.isRemote) return@launch
      val tracks = db.tracks(id)
      if (tracks.all { it.localUri != null }) return@launch
      if (mode == "book") {
        DownloadWorker.enqueue(this@PlaybackService, id, from = idx, unmetered = true)
        return@launch
      }
      // The files covering the next hour, from the one playing now.
      var left = 60 * 60_000L + pos
      var last = idx
      for (t in tracks.filter { it.idx >= idx }) {
        last = t.idx
        left -= t.durationMs.coerceAtLeast(1)
        if (left <= 0) break
      }
      if (tracks.filter { it.idx in idx..last }.any { it.localUri == null }) {
        DownloadWorker.enqueue(this@PlaybackService, id, from = idx, until = last)
      }
    }
  }

  /** The book played to its end: finished, and the next in its series goes on the bedside table. */
  private fun finished() {
    val id = currentBookId() ?: return
    scope.launch {
      savePositionNow(finished = true)
      db.markFinished(id)
      val book = db.book(id) ?: return@launch
      nextInSeries(app.db, book)?.let { next ->
        db.setStarred(next.id, true)
        AutoDownloadWorker.start(this@PlaybackService)
      }
    }
  }

  /** The sleep timer stopped playback: remember where the listener last did something, if it's well before. */
  private fun fellAsleep(track: Int, positionMs: Long) {
    val id = currentBookId() ?: return
    val nowTrack = player.currentMediaItemIndex
    val gap = if (nowTrack == track) player.currentPosition - positionMs else Long.MAX_VALUE
    // "Go back" lands at the start of the sentence the listener was last awake for.
    val at = pausesOf(track)?.let { PauseMaps.sentenceStart(it, positionMs, 15_000) } ?: positionMs
    scope.launch { db.setAsleep(id, if (gap > 2 * 60_000) track else null, if (gap > 2 * 60_000) at else null) }
  }

  // ---------- pauses (sentence starts) ----------
  private var tracksNow: List<Track> = emptyList()

  /** The pause map of a file of the book playing, if it has been made. */
  private fun pausesOf(track: Int): List<pl.ninozaur.audiobooks.library.Pause>? =
    tracksNow.getOrNull(track)?.let { PauseMaps.cached(this, it.uri) }

  /** Makes the pause maps of a book's files on the phone, the one playing first (under a second an hour). */
  private fun preparePauses(tracks: List<Track>, from: Int) {
    scope.launch(kotlinx.coroutines.Dispatchers.IO) {
      for (t in tracks.drop(from) + tracks.take(from)) runCatching { PauseMaps.forTrack(this@PlaybackService, t) }
    }
  }

  /** The queue for a book, starting where the listener left off (a little before, after time away). */
  private suspend fun queueFor(bookId: Long): MediaItemsWithStartPosition? {
    val book = db.book(bookId) ?: return null
    val tracks = db.tracks(bookId)
    if (tracks.isEmpty()) return null
    val away = if (book.lastPlayedAt > 0) System.currentTimeMillis() - book.lastPlayedAt else 0
    val back = if (settings.smartRewind) smartRewindMs(away) else RESUME_REWIND_MS
    val idx = book.trackIndex.coerceIn(0, tracks.size - 1)
    tracksNow = tracks
    val target = (book.positionMs - back).coerceAtLeast(0)
    val start = if (back > 0) PauseMaps.cached(this, tracks[idx].uri)?.let { PauseMaps.sentenceStart(it, target, 4_000) } ?: target else target
    preparePauses(tracks, idx)
    pausedAt = 0
    loadedBook = book
    player.bookTitle = book.title
    player.chapters = db.chapters(bookId)
    player.setPlaybackSpeed(book.speed)
    applyAudio(book)
    val names = partTitles(tracks.map { it.title })
    return MediaItemsWithStartPosition(tracks.mapIndexed { i, t -> trackItem(book, t, names[i]) }, idx, start)
  }

  // ---------- sound ----------
  /** The book's sound options (its own over the defaults). */
  private fun applyAudio(book: Book) {
    val sound = Sound.forBook(book.audio, settings)
    effects.apply(exo.audioSessionId, sound)
    exo.skipSilenceEnabled = sound[SoundOption.SKIP] > 0
    publishExtras()
    publishButtons()
  }

  /** Changes one sound option for the current book (keeping its other choices). */
  private fun setBookSound(change: (Sound) -> Sound) {
    val id = currentBookId() ?: return
    scope.launch {
      val book = db.book(id) ?: return@launch
      val own = Sound.fromJson(book.audio) ?: Sound(emptyMap())
      val effective = Sound.forBook(book.audio, settings)
      val changed = change(effective)
      val updated = Sound(own.levels + SoundOption.entries.filter { changed[it] != effective[it] }.associateWith { changed[it] })
      db.setAudio(id, updated.toJson())
      reloadAudio()
    }
  }

  private suspend fun reloadAudio() {
    val id = currentBookId() ?: loadedBook?.id ?: return
    db.book(id)?.let { loadedBook = it; applyAudio(it) }
  }

  // ---------- sleep ----------
  /** Starts the sleep timer with the user's settings. */
  private fun startSleep(durationMs: Long) {
    val s = app.settings
    s.sleepDurationMs = durationMs
    sleep.fadeMs = s.sleepFadeMs
    sleep.rewindMs = s.sleepRewindMs
    sleep.shakeToExtend = s.shakeToExtend
    sleep.start(durationMs)
  }

  private fun publishSleep() {
    publishExtras()
    publishButtons()
  }

  /** Tells controllers (the app's screens) the sleep timer's time left and the book's sound. */
  private fun publishExtras() {
    if (!::session.isInitialized) return
    session.setSessionExtras(Bundle().apply {
      sleep.remainingMs?.let { putLong(EXTRA_SLEEP_LEFT, it) }
      loadedBook?.let { b ->
        putString(EXTRA_SOUND, Sound.forBook(b.audio, settings).toJson())
        putBoolean(EXTRA_SOUND_OWN, b.audio != null)
      }
    })
  }

  /** The moon in the notification and on the lock screen: starts the last timer, or starts it over. */
  private fun sleepButton() = CommandButton.Builder(CommandButton.ICON_UNDEFINED)
    .setCustomIconResId(R.drawable.ic_bedtime)
    .setDisplayName(
      sleep.takeIf { ::sleep.isInitialized && it.isRunning }?.remainingMs?.let { getString(R.string.sleep_in_min_restart, (it / 60_000 + 1).toInt()) }
        ?: getString(R.string.sleep_timer)
    )
    .setSessionCommand(SessionCommand(CMD_SLEEP_TOGGLE, Bundle.EMPTY))
    .build()

  /** In the car: speed, clear speech on/off, and louder in steps, each a tap; no sleep timer. */
  private fun carButtons(): List<CommandButton> {
    val sound = Sound.forBook(loadedBook?.audio, settings)
    return listOf(
      CommandButton.Builder(CommandButton.ICON_UNDEFINED).setCustomIconResId(R.drawable.ic_speed)
        .setDisplayName(getString(R.string.car_speed, "%.2gx".format(player.playbackParameters.speed)))
        .setSessionCommand(SessionCommand(CMD_SPEED_CYCLE, Bundle.EMPTY)).build(),
      CommandButton.Builder(CommandButton.ICON_UNDEFINED).setCustomIconResId(R.drawable.ic_equalizer)
        .setDisplayName(getString(R.string.car_clear_speech, getString(SoundOption.SPEECH.label(sound[SoundOption.SPEECH]))))
        .setSessionCommand(SessionCommand(CMD_SPEECH_TOGGLE, Bundle.EMPTY)).build(),
      CommandButton.Builder(CommandButton.ICON_UNDEFINED).setCustomIconResId(R.drawable.ic_volume_up)
        .setDisplayName(getString(R.string.car_louder, getString(SoundOption.LOUDER.label(sound[SoundOption.LOUDER]))))
        .setSessionCommand(SessionCommand(CMD_LOUDER_CYCLE, Bundle.EMPTY)).build(),
    )
  }

  /**
   * Skip back and forward where previous and next would be, then the sleep timer, or the car's
   * buttons while a car is connected. The notification, the lock screen and Android Auto all show
   * the system's one media session, which follows these.
   */
  private fun mediaButtons(): List<CommandButton> {
    val back = settings.skipBackMs
    val forward = settings.skipForwardMs
    return listOf(
      CommandButton.Builder(skipIcon(back, back = true)).setPlayerCommand(Player.COMMAND_SEEK_BACK)
        .setDisplayName(getString(R.string.back_s, (back / 1000).toInt())).setSlots(CommandButton.SLOT_BACK).build(),
      CommandButton.Builder(skipIcon(forward, back = false)).setPlayerCommand(Player.COMMAND_SEEK_FORWARD)
        .setDisplayName(getString(R.string.forward_s, (forward / 1000).toInt())).setSlots(CommandButton.SLOT_FORWARD).build(),
    ) + if (carControllers.isEmpty()) listOf(sleepButton()) else carButtons()
  }

  private fun skipIcon(ms: Long, back: Boolean) = when (ms) {
    10_000L -> if (back) CommandButton.ICON_SKIP_BACK_10 else CommandButton.ICON_SKIP_FORWARD_10
    15_000L -> if (back) CommandButton.ICON_SKIP_BACK_15 else CommandButton.ICON_SKIP_FORWARD_15
    30_000L -> if (back) CommandButton.ICON_SKIP_BACK_30 else CommandButton.ICON_SKIP_FORWARD_30
    else -> if (back) CommandButton.ICON_SKIP_BACK else CommandButton.ICON_SKIP_FORWARD
  }

  private fun publishButtons() {
    if (!::session.isInitialized) return
    session.setMediaButtonPreferences(mediaButtons())
  }

  // ---------- Android Auto's library ----------
  /**
   * The car's book browser. The four sections are Android Auto's tabs (with icons); the bedside
   * table and recent books are cover grids, the rest lists. Each book shows how far it's been
   * listened to, and an author's series are folders of their own, in order.
   */
  private suspend fun children(parentId: String): List<MediaItem> {
    suspend fun withProgress(books: List<Book>): List<MediaItem> {
      val played = db.library().associate { it.book.id to it.playedMs }
      return books.map { bookItem(it, played[it.id]) }
    }
    return when {
      parentId == ROOT -> listOf(
        folder(BEDSIDE, getString(R.string.home_title), icon = R.drawable.ic_bedtime, playables = GRID),
        folder(RECENT, getString(R.string.car_recent), icon = R.drawable.ic_tab_recent, playables = GRID),
        folder(AUTHORS, getString(R.string.car_authors), icon = R.drawable.ic_tab_authors, folders = LIST),
        folder(ALL, getString(R.string.car_all), icon = R.drawable.ic_tab_all, playables = LIST),
      )
      // Books that can play now first: ones on a share that's out of reach go last.
      parentId == BEDSIDE -> withProgress(db.books().filter { it.starred }.sortedByDescending { it.lastPlayedAt }.sortedBy { !app.playableNow(it) })
      parentId == RECENT -> withProgress(db.recent(10).sortedBy { !app.playableNow(it) })
      parentId == ALL -> withProgress(db.books())
      parentId == AUTHORS -> shelves(db.library()).map {
        folder("$AUTHOR${authorKey(it.author)}", it.author, "${it.count} books", folders = LIST, playables = LIST)
      }
      parentId.startsWith(AUTHOR) -> {
        val key = parentId.removePrefix(AUTHOR)
        shelves(db.library()).firstOrNull { authorKey(it.author) == key }?.let { shelf ->
          shelf.series.map { (name, books) -> folder("$SERIES$key|$name", name, "${books.size} books", playables = LIST) } +
            shelf.others.map { bookItem(it.book, it.playedMs) }
        }.orEmpty()
      }
      parentId.startsWith(SERIES) -> {
        val (key, name) = parentId.removePrefix(SERIES).split('|', limit = 2).let { it[0] to it.getOrElse(1) { "" } }
        shelves(db.library()).firstOrNull { authorKey(it.author) == key }?.series?.firstOrNull { it.first == name }?.second
          ?.map { bookItem(it.book, it.playedMs) }.orEmpty()
      }
      else -> emptyList()
    }
  }


  private inner class Callback : MediaLibrarySession.Callback {
    override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
      val commands = MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS.buildUpon()
      listOf(CMD_SLEEP_TOGGLE, CMD_SLEEP_SET, CMD_SLEEP_OFF, CMD_SOUND_SET, CMD_SPEECH_TOGGLE, CMD_LOUDER_CYCLE, CMD_SPEED_CYCLE, CMD_AUDIO_REFRESH)
        .forEach { commands.add(SessionCommand(it, Bundle.EMPTY)) }
      val result = MediaSession.ConnectionResult.AcceptedResultBuilder(session).setAvailableSessionCommands(commands.build())
      val car = controller.packageName in CAR_PACKAGES
      // The system's session (notification, lock screen, car) has no previous/next chapter, so
      // the skip buttons take those places; chapters stay on the app's player screen.
      if (car || session.isMediaNotificationController(controller)) {
        result.setAvailablePlayerCommands(
          MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS.buildUpon().removeAll(
            Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
          ).build()
        )
      }
      if (car) {
        carControllers += controller
        scope.launch { publishButtons() }
      }
      return result.setMediaButtonPreferences(mediaButtons()).build()
    }

    override fun onDisconnected(session: MediaSession, controller: MediaSession.ControllerInfo) {
      if (carControllers.remove(controller)) publishButtons()
    }

    // Headset and steering-wheel next/previous skip forward/back too.
    override fun onMediaButtonEvent(session: MediaSession, controller: MediaSession.ControllerInfo, intent: Intent): Boolean {
      val key = androidx.core.content.IntentCompat.getParcelableExtra(intent, Intent.EXTRA_KEY_EVENT, KeyEvent::class.java) ?: return false
      val skip = when (key.keyCode) {
        KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> player::seekForward
        KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD, KeyEvent.KEYCODE_MEDIA_REWIND -> player::seekBack
        else -> return false
      }
      if (key.action == KeyEvent.ACTION_DOWN && key.repeatCount == 0) skip()
      return true
    }

    override fun onCustomCommand(
      session: MediaSession, controller: MediaSession.ControllerInfo, command: SessionCommand, args: Bundle,
    ): ListenableFuture<SessionResult> {
      when (command.customAction) {
        CMD_SLEEP_TOGGLE -> if (sleep.isRunning) sleep.extend() else startSleep(app.settings.sleepDurationMs)
        CMD_SLEEP_SET -> startSleep(args.getLong(EXTRA_SLEEP_DURATION, app.settings.sleepDurationMs))
        CMD_SLEEP_OFF -> sleep.cancel()
        // The book's own sound (JSON of levels), or none: the defaults again.
        CMD_SOUND_SET -> {
          val id = currentBookId()
          val json = args.getString(EXTRA_SOUND)
          if (id != null) scope.launch { db.setAudio(id, json); reloadAudio() }
        }
        CMD_SPEECH_TOGGLE -> setBookSound { s ->
          s.with(SoundOption.SPEECH, if (s[SoundOption.SPEECH] > 0) 0 else settings.soundLevel(SoundOption.SPEECH))
        }
        CMD_LOUDER_CYCLE -> setBookSound { s -> s.with(SoundOption.LOUDER, (s[SoundOption.LOUDER] + 1) % (SoundOption.LOUDER.max + 1)) }
        CMD_SPEED_CYCLE -> {
          val now = player.playbackParameters.speed
          player.setPlaybackSpeed(CAR_SPEEDS.firstOrNull { it > now + 0.01f } ?: CAR_SPEEDS.first())
        }
        CMD_AUDIO_REFRESH -> scope.launch { reloadAudio() }
      }
      return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
    }

    override fun onGetLibraryRoot(
      session: MediaLibrarySession, browser: MediaSession.ControllerInfo, params: LibraryParams?,
    ): ListenableFuture<LibraryResult<MediaItem>> =
      Futures.immediateFuture(LibraryResult.ofItem(folder(ROOT, getString(R.string.car_root)), params))

    override fun onGetChildren(
      session: MediaLibrarySession, browser: MediaSession.ControllerInfo, parentId: String,
      page: Int, pageSize: Int, params: LibraryParams?,
    ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = scope.future {
      LibraryResult.ofItemList(ImmutableList.copyOf(children(parentId)), params)
    }

    override fun onGetItem(
      session: MediaLibrarySession, browser: MediaSession.ControllerInfo, mediaId: String,
    ): ListenableFuture<LibraryResult<MediaItem>> = scope.future {
      val book = parseBookId(mediaId)?.let { db.book(it) }
      if (book == null) LibraryResult.ofError(LibraryResult.RESULT_ERROR_BAD_VALUE) else LibraryResult.ofItem(bookItem(book), null)
    }

    // Search in the car: titles, authors and series.
    override fun onSearch(
      session: MediaLibrarySession, browser: MediaSession.ControllerInfo, query: String, params: LibraryParams?,
    ): ListenableFuture<LibraryResult<Void>> = scope.future {
      session.notifySearchResultChanged(browser, query, searchBooks(db.books(), query).size, params)
      LibraryResult.ofVoid()
    }

    override fun onGetSearchResult(
      session: MediaLibrarySession, browser: MediaSession.ControllerInfo, query: String, page: Int, pageSize: Int, params: LibraryParams?,
    ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = scope.future {
      LibraryResult.ofItemList(ImmutableList.copyOf(searchBooks(db.books(), query).map { bookItem(it) }), params)
    }

    /**
     * Controllers send bare "book:<id>" items; expand them to the book's tracks and position.
     * Voice ("play The Long Earth") sends a search instead: the best match plays, or the last book.
     */
    override fun onSetMediaItems(
      mediaSession: MediaSession, controller: MediaSession.ControllerInfo, mediaItems: MutableList<MediaItem>,
      startIndex: Int, startPositionMs: Long,
    ): ListenableFuture<MediaItemsWithStartPosition> = scope.future {
      savePositionNow()
      val first = mediaItems.firstOrNull()
      val query = first?.requestMetadata?.searchQuery
      val id = first?.mediaId?.let { parseBookId(it) }
        ?: query?.let { q -> if (q.isBlank()) app.settings.lastBookId.takeIf { it > 0 } else searchBooks(db.books(), q).firstOrNull()?.id }
      // A book you start goes on the bedside table (until you take it off).
      id?.let { db.setStarred(it, true); AutoDownloadWorker.start(this@PlaybackService) }
      id?.let { queueFor(it) } ?: MediaItemsWithStartPosition(mediaItems, startIndex, startPositionMs)
    }

    /** Bluetooth "play" or the system's resume card, with nothing loaded: continue the last book. */
    override fun onPlaybackResumption(
      mediaSession: MediaSession, controller: MediaSession.ControllerInfo, isForPlayback: Boolean,
    ): ListenableFuture<MediaItemsWithStartPosition> = scope.future {
      val id = app.settings.lastBookId.takeIf { it > 0 } ?: db.recent(1).firstOrNull()?.id
      id?.let { queueFor(it) } ?: throw UnsupportedOperationException("Nothing to resume")
    }
  }

  /**
   * A folder in the car's browser. [folders] and [playables] say how Android Auto lays out what's
   * inside it (list or grid); [icon] shows on its tab.
   */
  private fun folder(id: String, title: String, subtitle: String? = null, icon: Int? = null, folders: Int? = null, playables: Int? = null) =
    MediaItem.Builder()
      .setMediaId(id)
      .setMediaMetadata(
        MediaMetadata.Builder().setTitle(title).setSubtitle(subtitle).setIsBrowsable(true).setIsPlayable(false)
          .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_AUDIO_BOOKS)
          .apply { icon?.let { setArtworkUri(Uri.parse("android.resource://$packageName/$it")) } }
          .setExtras(Bundle().apply {
            folders?.let { putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE, it) }
            playables?.let { putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE, it) }
          })
          .build()
      ).build()

  /**
   * A book in the car's lists, with how far it's been listened to ([playedMs], when known: Android
   * Auto draws it as a bar, and marks finished books); one on a share out of reach says it plays on
   * the home WiFi only.
   */
  private fun bookItem(book: Book, playedMs: Long? = null) = MediaItem.Builder()
    .setMediaId("book:${book.id}")
    .setMediaMetadata(
      MediaMetadata.Builder().setTitle(book.title).setArtist(book.author).setAlbumTitle(book.title)
        .setSubtitle(
          (if (app.playableNow(book)) "" else getString(R.string.home_wifi_only)) +
            (book.series?.let { s -> s + (book.seriesIndex?.let { " #${formatIndex(it)}" } ?: "") } ?: book.author.orEmpty())
        )
        .setExtras(Bundle().apply {
          val fraction = if (book.durationMs > 0 && playedMs != null) (playedMs.toDouble() / book.durationMs).coerceIn(0.0, 1.0) else null
          putInt(MediaConstants.EXTRAS_KEY_COMPLETION_STATUS, when {
            book.finished -> MediaConstants.EXTRAS_VALUE_COMPLETION_STATUS_FULLY_PLAYED
            (playedMs ?: 0) > 0 || book.lastPlayedAt > 0 -> MediaConstants.EXTRAS_VALUE_COMPLETION_STATUS_PARTIALLY_PLAYED
            else -> MediaConstants.EXTRAS_VALUE_COMPLETION_STATUS_NOT_PLAYED
          })
          if (!book.finished && fraction != null && fraction > 0) putDouble(MediaConstants.EXTRAS_KEY_COMPLETION_PERCENTAGE, fraction)
        })
        .setArtworkUri(CoverProvider.uriFor(this, book))
        .setIsBrowsable(false).setIsPlayable(true)
        .setMediaType(MediaMetadata.MEDIA_TYPE_AUDIO_BOOK).build()
    ).build()

  private fun trackItem(book: Book, track: Track, name: String = track.title) = MediaItem.Builder()
    .setMediaId("book:${book.id}:${track.idx}")
    .setUri(Uri.parse(pl.ninozaur.audiobooks.remote.streamUrl(track.playUri)))
    .setMediaMetadata(
      MediaMetadata.Builder()
        .setTitle(name)
        .setArtist(book.author)
        .setAlbumTitle(book.title)
        .setDisplayTitle(book.title)
        .setSubtitle(name)
        .setArtworkUri(CoverProvider.uriFor(this, book))
        .setTrackNumber(track.idx + 1)
        .setMediaType(MediaMetadata.MEDIA_TYPE_AUDIO_BOOK_CHAPTER)
        .build()
    ).build()

  companion object {
    const val CMD_SLEEP_TOGGLE = "sleep.toggle"
    const val CMD_SLEEP_SET = "sleep.set"
    const val CMD_SLEEP_OFF = "sleep.off"
    /** Set the current book's own sound (EXTRA_SOUND: JSON of levels, or none for the defaults). */
    const val CMD_SOUND_SET = "sound.set"
    const val CMD_SPEECH_TOGGLE = "sound.speech"
    const val CMD_LOUDER_CYCLE = "sound.louder"
    const val CMD_SPEED_CYCLE = "speed.cycle"
    /** Settings changed: apply the book's sound again. */
    const val CMD_AUDIO_REFRESH = "audio.refresh"
    const val EXTRA_SLEEP_DURATION = "duration"
    const val EXTRA_SLEEP_LEFT = "sleepLeft"
    /** The current book's sound in effect (JSON of levels), and whether it has its own. */
    const val EXTRA_SOUND = "sound"
    const val EXTRA_SOUND_OWN = "soundOwn"
    const val RESUME_REWIND_MS = 3_000L
    private val CAR_SPEEDS = listOf(0.9f, 1f, 1.1f, 1.2f, 1.3f, 1.5f, 1.75f, 2f)
    private val CAR_PACKAGES = setOf("com.google.android.projection.gearhead", "com.google.android.apps.automotive.media")
    private const val ROOT = "root"
    private const val BEDSIDE = "bedside"
    private const val RECENT = "recent"
    private const val AUTHORS = "authors"
    private const val AUTHOR = "author:"
    private const val SERIES = "series:"
    private const val LIST = MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM
    private const val GRID = MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM
    private const val ALL = "all"

    fun parseBookId(mediaId: String): Long? = mediaId.split(':').takeIf { it.size >= 2 && it[0] == "book" }?.get(1)?.toLongOrNull()
  }
}
