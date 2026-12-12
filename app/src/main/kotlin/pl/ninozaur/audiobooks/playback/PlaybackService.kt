package pl.ninozaur.audiobooks.playback

import pl.ninozaur.libs.sound.smartRewindMs

import pl.ninozaur.audiobooks.Trail
import android.app.PendingIntent
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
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
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.guava.future
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import pl.ninozaur.audiobooks.MainActivity
import pl.ninozaur.audiobooks.R
import pl.ninozaur.audiobooks.app
import pl.ninozaur.audiobooks.data.Book
import pl.ninozaur.audiobooks.data.Track
import pl.ninozaur.audiobooks.library.AutoDownloadWorker
import pl.ninozaur.audiobooks.library.DownloadWorker
import pl.ninozaur.audiobooks.library.PauseMaps
import pl.ninozaur.audiobooks.library.nextInSeries
import pl.ninozaur.audiobooks.library.partTitles
import pl.ninozaur.audiobooks.library.searchBooks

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
  /**
   * Android Auto's own session, on the same player: its bar is the current chapter and its buttons
   * are the car's. The car connects the older way, as all such callers do (see [onGetSession]).
   */
  private lateinit var carSession: MediaLibrarySession
  /**
   * A stand-in for the car session's notification: Media3 gives the system's side of a session (what
   * the car reads) the buttons and commands of the session's notification connection, and without
   * one only its defaults. It is recognised by the hint Media3's own notification connects with.
   */
  private var carStandIn: com.google.common.util.concurrent.ListenableFuture<androidx.media3.session.MediaController>? = null
  private var saver: Job? = null
  private lateinit var sleep: SleepTimer
  private val effects = AudioEffects()
  private val car by lazy { CarLibrary(this) }
  private val db get() = app.db.books()
  private val settings get() = app.settings

  /** When the listener paused (0: playing, or a fresh book): for smart rewind. */
  private var pausedAt = 0L

  /** A seek to where another device left off: already saved, not a change of this device's. */
  private var syncedSeek = false

  /**
   * The loaded book has played, or the listener moved in it, since it was loaded. Until then its
   * place isn't saved: loading starts a little before it (smart rewind), and saving that would move
   * the place back, and make this device look like the one listened on last, at every opening.
   */
  private var moved = false

  /** Another device moved a book's place: if it's loaded here and paused, it goes there too. */
  private fun followSync() {
    scope.launch {
      pl.ninozaur.audiobooks.library.Sync.placeMoved.collect { id ->
        if (currentBookId() != id || player.isPlaying) return@collect
        val book = db.book(id) ?: return@collect
        if (book.trackIndex >= player.mediaItemCount) return@collect
        syncedSeek = true
        player.seekTo(book.trackIndex, book.positionMs)
        player.setPlaybackSpeed(speedFor(book))
        // Smart rewind on resuming counts from when it was played there.
        pausedAt = book.lastPlayedAt
      }
    }
  }
  /** Listening time not yet counted in the statistics. */
  private var listenTick = 0L
  private var loadedBook: Book? = null
  /** The folders the car has opened. */
  private val carFolders = mutableSetOf<String>()
  /** Whether anything has asked for a book since the service started. */
  private var asked = false
  /** Counts books asked for: a load started earlier gives way to a book picked since. */
  private var picks = 0
  /** Android Auto's connections: while there are any, the car's sound and speed play. */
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
        // An address known not to answer fails at once, not after a minute of trying.
        val uri = req.url.toString().let { pl.ninozaur.audiobooks.remote.SmbProxy.original(it) ?: it }
        if (!pl.ninozaur.audiobooks.remote.Shares.answers(uri)) throw OutOfReach()
        chain.proceed(if (auth != null) req.newBuilder().header("Authorization", auth).build() else req)
      }.build()
    )
    exo = ExoPlayer.Builder(this)
      .setMediaSourceFactory(DefaultMediaSourceFactory(DefaultDataSource.Factory(this, http)).setLoadErrorHandlingPolicy(ShareErrors()))
      .setAudioAttributes(
        AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(),
        /* handleAudioFocus = */ true,
      )
      .setHandleAudioBecomingNoisy(true)
      .setWakeMode(C.WAKE_MODE_NETWORK)
      .build()
    player = BookPlayer(exo, settings)
    Trail.i(TAG, "Service started")
    closedWhileTimerRan()
    followSync()
    player.addListener(object : Player.Listener {
      override fun onIsPlayingChanged(isPlaying: Boolean) {
        Trail.i(TAG, "${if (isPlaying) "Playing" else "Not playing"}: ${where()}")
        if (isPlaying) moved = true
        savePosition()
        if (isPlaying) { listenTick = SystemClock.elapsedRealtime(); startSaver() } else { countListening(); saver?.cancel() }
      }

      override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        Trail.i(TAG, "${if (playWhenReady) "Play" else "Pause"} (${playWhenReadyReason(reason)})")
        if (!playWhenReady) { pausedAt = System.currentTimeMillis(); pl.ninozaur.audiobooks.library.Sync.soon(this@PlaybackService); return }
        resumed()
      }

      override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        Trail.i(TAG, "Now ${mediaItem?.mediaId ?: "nothing"} (${transitionReason(reason)}): ${where()}")
        savePosition()
        player.refreshTitle()
        // A book loaded: the car's chapter buttons show if it has chapters or several files.
        if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) publishButtons()
        downloadAhead()
      }

      override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
        Trail.w(TAG, "Player error ${error.errorCodeName}${if (error === player.explained) " (explained)" else ""}: ${where()}", error)
        if (error !== player.explained) playbackFailed(error)
      }

      // Seeks, including the sleep timer's step back, are saved right away.
      override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) {
        if (reason == Player.DISCONTINUITY_REASON_SEEK) {
          Trail.i(TAG, "Seek: file ${old.mediaItemIndex + 1} ${time(old.positionMs)} → file ${new.mediaItemIndex + 1} ${time(new.positionMs)}${if (syncedSeek) " (sync)" else ""}")
          if (syncedSeek) syncedSeek = false else { moved = true; savePosition() }
          if (sleep.isRunning) sleep.noteInteraction()
          player.refreshTitle()
        }
      }

      override fun onPlaybackStateChanged(state: Int) {
        Trail.i(TAG, "State ${stateName(state)}")
        if (state == Player.STATE_ENDED) finished()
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
        val speed = params.speed
        val inCar = inCar()
        scope.launch {
          if (!inCar) return@launch db.saveSpeed(id, speed)
          // In the car: its own speed, once it differs from the book's (until then it follows the phone's).
          val book = db.book(id) ?: return@launch
          if (book.carSpeed != null || speed != book.speed) db.setCarSpeed(id, speed)
        }
        publishButtons()
      }

      override fun onAudioSessionIdChanged(audioSessionId: Int) {
        loadedBook?.let { applyAudio(it) }
      }
    })
    val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
    sleep = SleepTimer(
      this, player, scope, ::publishSleep,
      chapterEnd = { player.chapterEndInFile() }, onAsleep = ::fellAsleep, keep = ::keepAwakePoint,
      nextPause = { track, from -> pausesOf(track)?.let { PauseMaps.nextPauseStart(it, from, 20_000) } },
      sentenceStart = { track, at -> pausesOf(track)?.let { PauseMaps.sentenceStart(it, at, 10_000) } },
    )
    session = MediaLibrarySession.Builder(this, player, Callback())
      .setSessionActivity(open)
      .setMediaButtonPreferences(phoneButtons())
      .build()
    carSession = MediaLibrarySession.Builder(this, CarPlayer(this, player), Callback())
      .setId("car")
      .setSessionActivity(open)
      .setMediaButtonPreferences(carButtons())
      .build()
    carStandIn = androidx.media3.session.MediaController.Builder(this, carSession.token)
      .setConnectionHints(Bundle().apply { putBoolean("androidx.media3.session.MediaNotificationManager", true) })
      .buildAsync()
    // Added now, not when something asks for it: it holds the notification, which keeps playback
    // going while only the car is connected. (Last: the notification connects to it straight away.)
    addSession(session)
    followAvailable()
    snapshot = ::describe
  }

  /** Lists open in the car follow what can play: a share coming into reach or going, a download finishing. */
  private fun followAvailable() {
    scope.launch {
      combine(
        pl.ninozaur.audiobooks.remote.Shares.reachable, db.observeFullyLocal().distinctUntilChanged(), db.observeNextLocal().distinctUntilChanged(),
      ) { _, _, _ -> }.conflate().map { if (inCar()) car.available() else null }.distinctUntilChanged().collect { now ->
        if (now != null) carFolders.toList().forEach { carSession.notifyChildrenChanged(it, Int.MAX_VALUE, null) }
      }
    }
  }

  /**
   * The app and the notification get the phone's session. Android Auto (and anything else that
   * browses the older way, which Media3 can't tell apart) gets the car's.
   */
  override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession =
    if (controllerInfo.controllerVersion == MediaSession.ControllerInfo.LEGACY_CONTROLLER_VERSION ||
      controllerInfo.packageName in CarLibrary.CAR_PACKAGES) carSession else session

  /**
   * Stays in the foreground for a little while (SleepTimer.GRACE_MS) after the sleep timer paused playback: Android only lets
   * foreground apps read the accelerometer, and a shake then means "I'm still listening".
   */
  override fun onUpdateNotification(session: MediaSession, startInForegroundRequired: Boolean) {
    // One notification: the phone's session's (the car's plays the same book).
    if (session === carSession) return
    super.onUpdateNotification(session, startInForegroundRequired || (::sleep.isInitialized && sleep.inGrace))
  }

  override fun onTaskRemoved(rootIntent: Intent?) {
    if (!player.playWhenReady || player.mediaItemCount == 0) stopSelf()
  }

  override fun onDestroy() {
    Trail.i(TAG, "Service stopping: ${where()}")
    snapshot = null
    sleep.release()
    countListening()
    runBlocking { savePositionNow() }
    effects.release()
    carStandIn?.let { androidx.media3.session.MediaController.releaseFuture(it) }
    carSession.release()
    session.release()
    exo.release()
    scope.cancel()
    super.onDestroy()
  }

  private fun currentBookId(): Long? = player.currentMediaItem?.mediaId?.let { parseBookId(it) }

  // ---------- activity log ----------
  /** The player as it is now, for a bug report (on the main thread). */
  private fun describe(): org.json.JSONObject = org.json.JSONObject()
    .put("now", where())
    .put("bookId", currentBookId()).put("loadedBook", loadedBook?.id)
    .put("file", player.currentMediaItemIndex).put("files", player.mediaItemCount)
    .put("positionMs", player.currentPosition).put("durationMs", player.duration)
    .put("playing", player.isPlaying).put("playWhenReady", player.playWhenReady)
    .put("state", stateName(player.playbackState)).put("suppression", player.playbackSuppressionReason)
    .put("error", exo.playerError?.let { "${it.errorCodeName}: ${it.message}" })
    .put("explained", player.explained?.message)
    .put("playingFrom", player.currentMediaItem?.localConfiguration?.uri?.toString()?.let { Trail.scrub(it) })
    .put("speed", player.playbackParameters.speed.toDouble()).put("volume", player.volume.toDouble())
    .put("chapters", player.chapterCount)
    .put("sleep", org.json.JSONObject().put("running", sleep.isRunning).put("durationMs", sleep.durationMs)
      .put("leftMs", sleep.remainingMs).put("inGrace", sleep.inGrace))
    .put("inCar", inCar())
    .put("connected", org.json.JSONArray(
      session.connectedControllers.map { who(session, it) } + carSession.connectedControllers.map { who(carSession, it) }
    ))
    .put("picks", picks).put("asked", asked).put("moved", moved)

  /** The book, file and place in it, for the activity log. */
  private fun where(): String {
    val id = currentBookId() ?: return "nothing loaded"
    val title = loadedBook?.takeIf { it.id == id }?.title ?: "?"
    return "book $id \"$title\", file ${player.currentMediaItemIndex + 1}/${player.mediaItemCount} at ${time(player.currentPosition)}, ${stateName(player.playbackState)}"
  }

  private fun time(ms: Long): String = if (ms < 0) "?" else "%d:%02d:%02d".format(ms / 3_600_000, ms / 60_000 % 60, ms / 1000 % 60)

  private fun stateName(state: Int) = when (state) {
    Player.STATE_IDLE -> "idle"; Player.STATE_BUFFERING -> "buffering"; Player.STATE_READY -> "ready"; Player.STATE_ENDED -> "ended"; else -> "$state"
  }

  private fun playWhenReadyReason(r: Int) = when (r) {
    Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST -> "asked"
    Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS -> "audio focus lost"
    Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY -> "headphones out"
    Player.PLAY_WHEN_READY_CHANGE_REASON_REMOTE -> "remote"
    Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM -> "end of file"
    Player.PLAY_WHEN_READY_CHANGE_REASON_SUPPRESSED_TOO_LONG -> "suppressed too long"
    else -> "reason $r"
  }

  private fun transitionReason(r: Int) = when (r) {
    Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT -> "repeat"
    Player.MEDIA_ITEM_TRANSITION_REASON_AUTO -> "next file"
    Player.MEDIA_ITEM_TRANSITION_REASON_SEEK -> "seek"
    Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED -> "loaded"
    else -> "reason $r"
  }

  /** Who sent a command: the app, the notification, the car, a headset… */
  private fun who(session: MediaSession, c: MediaSession.ControllerInfo): String = when {
    session.isMediaNotificationController(c) -> "notification"
    c.packageName == packageName -> if (session === carSession) "car stand-in" else "app"
    else -> c.packageName
  } + if (session === carSession) " (car session)" else ""

  private fun commandName(c: Int) = when (c) {
    Player.COMMAND_PLAY_PAUSE -> "play/pause"; Player.COMMAND_PREPARE -> "prepare"; Player.COMMAND_STOP -> "stop"
    Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM -> "seek"; Player.COMMAND_SEEK_TO_MEDIA_ITEM -> "seek to file"
    Player.COMMAND_SEEK_BACK -> "back"; Player.COMMAND_SEEK_FORWARD -> "forward"
    Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> "next"
    Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> "previous"
    Player.COMMAND_SET_SPEED_AND_PITCH -> "speed"; Player.COMMAND_SET_MEDIA_ITEM, Player.COMMAND_CHANGE_MEDIA_ITEMS -> "set book"
    Player.COMMAND_SET_VOLUME, Player.COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS, Player.COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS -> "volume"
    Player.COMMAND_RELEASE -> "release"
    else -> "command $c"
  }

  /** Listening since playback last started (counted by the saver, a second at a time). */
  private var heardSinceResume = 0L

  private fun startSaver() {
    saver?.cancel()
    saver = scope.launch {
      while (isActive) {
        delay(1_000)
        player.refreshTitle()
        if (SystemClock.elapsedRealtime() - listenTick >= 30_000) countListening()
        if ((SystemClock.elapsedRealtime() / 1000) % 5 == 0L) savePositionNow()
        // "Fell asleep?" stays while the listener finds their place, and goes after a while of listening on.
        heardSinceResume += 1_000
        if (heardSinceResume == ASLEEP_OFFER_MS) currentBookId()?.let { db.clearAsleep(it) }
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
    // Only once it has played or moved: the car may just have it ready.
    if (!moved && !finished) return
    app.settings.lastBookId = id
    val pos = if (finished) 0L else player.currentPosition.coerceAtLeast(0)
    db.savePosition(id, if (finished) 0 else idx, pos, finished)
  }

  /**
   * Playback starts or resumes: step back for the time away (smart rewind), maybe start the night
   * sleep timer, and pick up chapters found since the book was loaded.
   */
  private fun resumed() {
    val away = if (pausedAt > 0) System.currentTimeMillis() - pausedAt else 0
    pausedAt = 0
    heardSinceResume = 0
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
  /** An address that doesn't answer, as of the last check. */
  private class OutOfReach : java.io.IOException("Out of reach")

  /** Doesn't keep trying a share that's out of reach; other trouble has the shares checked while it tries again. */
  private class ShareErrors : DefaultLoadErrorHandlingPolicy() {
    override fun getRetryDelayMsFor(info: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
      if (generateSequence<Throwable>(info.exception) { it.cause }.any { it is OutOfReach }) return C.TIME_UNSET
      pl.ninozaur.audiobooks.remote.Shares.recheck()
      return super.getRetryDelayMsFor(info)
    }
  }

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
    val pick = picks
    val otherPicked = { picks != pick || currentBookId() != id }
    scope.launch {
      savePositionNow()
      val book = db.book(id) ?: return@launch
      val tracks = db.tracks(id)
      val track = tracks.getOrNull(idx) ?: return@launch
      // Only network trouble with a share's book; anything else the player reports itself.
      if (!book.isRemote || error.errorCode !in 2000..2999) return@launch
      Trail.i(TAG, "Share trouble with book $id: checking the shares")
      pl.ninozaur.audiobooks.remote.Shares.check()
      val playedFrom = player.currentMediaItem?.localConfiguration?.uri?.toString()
      val now = SystemClock.elapsedRealtime()
      // Another book was started while the share was checked.
      if (otherPicked() || exo.playerError == null) {
        Trail.i(TAG, "Share check for book $id done: ${if (otherPicked()) "another book was picked meanwhile" else "playing again by itself"}")
        return@launch
      }
      val canTryAgain = pl.ninozaur.audiobooks.remote.streamUrl(track.playUri) != playedFrom ||
        (track.localUri == null && pl.ninozaur.audiobooks.remote.Shares.isReachable(track.uri))
      if (canTryAgain && !(retriedTrack == idx && now - retriedAt < 60_000)) {
        retriedTrack = idx
        retriedAt = now
        // (Waits for a book being loaded; if that was another one, it stays.)
        Trail.i(TAG, "Trying book $id again at file ${idx + 1} ${time(pos)}")
        val queue = queueFor(id, unless = otherPicked) ?: return@launch
        // (Goes on playing, unless it was paused.)
        player.setMediaItems(queue.mediaItems, idx, pos)
        player.prepare()
        return@launch
      }
      val share = pl.ninozaur.audiobooks.remote.Shares.serverFor(track.uri)?.name ?: getString(R.string.the_shared_folder)
      val onPhone = tracks.count { it.localUri != null }
      val message = getString(if (onPhone == 0) R.string.cant_reach_share else R.string.cant_reach_share_rest, share)
      Trail.w(TAG, "Book $id can't play: $message")
      player.pause()
      player.explain(androidx.media3.common.PlaybackException(message, error, androidx.media3.common.PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED))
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

  /**
   * The sleep timer stopped playback: remember where the listener last did something (started the
   * timer, moved in the book), the furthest the player offers to go back to. Cleared on playing again.
   */
  private fun fellAsleep(track: Int, positionMs: Long) {
    Trail.i(TAG, "Sleep timer stopped playback; last activity at file ${track + 1} ${time(positionMs)}")
    val id = currentBookId() ?: return
    // The furthest "go back" lands at the start of the sentence the listener was last awake for.
    val at = pausesOf(track)?.let { PauseMaps.sentenceStart(it, positionMs, 15_000) } ?: positionMs
    scope.launch { db.setAsleep(id, track, at) }
  }

  /**
   * While the sleep timer runs: the book, and where the listener last did something, kept on disk.
   * Android sometimes closes the app while it plays (for memory, mostly), and the timer never ends.
   */
  private val awake by lazy { getSharedPreferences("sleep", MODE_PRIVATE) }

  private fun keepAwakePoint(at: Pair<Int, Long>?) {
    val id = currentBookId()
    awake.edit().apply {
      if (at == null || id == null) clear() else putLong("book", id).putInt("track", at.first).putLong("ms", at.second)
    }.apply()
  }

  /** At start: if the app was closed while the sleep timer ran, the "fell asleep?" offer comes as if the timer had ended. */
  private fun closedWhileTimerRan() {
    if (!awake.contains("book")) return
    val id = awake.getLong("book", 0)
    val track = awake.getInt("track", 0)
    val ms = awake.getLong("ms", 0)
    awake.edit().clear().apply()
    Trail.i(TAG, "The app was closed while the sleep timer ran: offering to go back to book $id, file ${track + 1} ${time(ms)}")
    scope.launch { db.setAsleep(id, track, ms) }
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

  /** One book is made ready at a time. */
  private val loading = Mutex()

  /**
   * The queue for a book, starting where the listener left off (a little before, after time away),
   * with its speed and sound set. Null if it has no tracks, or if [unless] says so once it's this
   * one's turn (nothing is changed then).
   */
  private suspend fun queueFor(bookId: Long, unless: () -> Boolean = { false }): MediaItemsWithStartPosition? = loading.withLock {
    val book = db.book(bookId) ?: return null
    val tracks = db.tracks(bookId)
    if (tracks.isEmpty()) return null
    tracks[book.trackIndex.coerceIn(0, tracks.size - 1)].let { if (it.localUri == null) pl.ninozaur.audiobooks.remote.Shares.confirm(it.uri) }
    val chapters = db.chapters(bookId)
    // The last wait is over: from here on nothing else runs before the player has the book.
    if (unless()) {
      Trail.i(TAG, "Not loading book $bookId \"${book.title}\": another was asked for meanwhile")
      return null
    }
    val away = if (book.lastPlayedAt > 0) System.currentTimeMillis() - book.lastPlayedAt else 0
    val back = if (settings.smartRewind) smartRewindMs(away) else RESUME_REWIND_MS
    val idx = book.trackIndex.coerceIn(0, tracks.size - 1)
    tracksNow = tracks
    val target = (book.positionMs - back).coerceAtLeast(0)
    val start = if (back > 0) PauseMaps.cached(this, tracks[idx].uri)?.let { PauseMaps.sentenceStart(it, target, 4_000) } ?: target else target
    preparePauses(tracks, idx)
    pausedAt = 0
    moved = false
    loadedBook = book
    player.bookTitle = book.title
    player.fileLengths = tracks.map { it.durationMs }
    player.chapters = chapters
    player.setPlaybackSpeed(speedFor(book))
    applyAudio(book)
    val names = partTitles(tracks.map { it.title })
    Trail.i(TAG, "Loading book $bookId \"${book.title}\" (${if (book.isRemote) "share, ${tracks.count { it.localUri != null }}/${tracks.size} files downloaded" else "phone, ${tracks.size} files"}) at file ${idx + 1} ${time(start)} (saved ${time(book.positionMs)})")
    return MediaItemsWithStartPosition(tracks.mapIndexed { i, t -> trackItem(this, book, t, names[i]) }, idx, start)
  }

  // ---------- sound ----------
  private fun inCar() = carControllers.isNotEmpty()

  /** The car's sound for a book: what was changed in the car, over the phone's. */
  private fun carSound(book: Book?): Sound =
    Sound(Sound.forBook(book?.audio, settings).levels + (Sound.fromJson(book?.carAudio)?.levels ?: emptyMap()))

  /** The sound playing: the car's while a car is connected, the phone's otherwise. */
  private fun soundFor(book: Book?) = if (inCar()) carSound(book) else Sound.forBook(book?.audio, settings)

  /** The speed playing: the car's own once chosen there, while a car is connected. */
  private fun speedFor(book: Book) = if (inCar()) book.carSpeed ?: book.speed else book.speed

  private fun applyAudio(book: Book) {
    val sound = soundFor(book)
    effects.apply(exo.audioSessionId, sound)
    exo.skipSilenceEnabled = sound[SoundOption.SKIP] > 0
    publishExtras()
    publishButtons()
  }

  /** A car button changed a sound option: saved as the car's, for this book (the phone's stays). */
  private fun setCarSound(change: (Sound) -> Sound) {
    val id = currentBookId() ?: return
    scope.launch {
      val book = db.book(id) ?: return@launch
      val own = Sound.fromJson(book.carAudio) ?: Sound(emptyMap())
      val effective = carSound(book)
      val changed = change(effective)
      val updated = Sound(own.levels + SoundOption.entries.filter { changed[it] != effective[it] }.associateWith { changed[it] })
      db.setCarAudio(id, updated.toJson())
      reloadAudio()
    }
  }

  /** A car connected or went: its sound and speed, or the phone's, for the book loaded. */
  private fun carChanged() {
    scope.launch {
      reloadAudio()
      loadedBook?.let { player.setPlaybackSpeed(speedFor(it)) }
      if (inCar()) readyForCar()
    }
  }

  /**
   * The car always finds a book ready to go on with, paused: the last one played, of those that can
   * play now. (With nothing loaded, as after Android closed the app while the car was off, the car
   * has only an empty player to show.)
   */
  private suspend fun readyForCar() {
    if (player.mediaItemCount > 0) {
      if (player.playbackState == Player.STATE_IDLE) { player.pause(); player.prepare() }
      return
    }
    val now = car.available()
    val id = (listOf(settings.lastBookId) + db.recent(Int.MAX_VALUE).map { it.id }).firstOrNull { it in now } ?: return
    // The car or the phone asked for a book meanwhile: that one.
    Trail.i(TAG, "Getting book $id ready for the car")
    val queue = queueFor(id, unless = { asked || player.mediaItemCount > 0 }) ?: return
    player.setMediaItems(queue.mediaItems, queue.startIndex, queue.startPositionMs)
    player.prepare()
  }

  private suspend fun reloadAudio() {
    val id = currentBookId() ?: loadedBook?.id ?: return
    db.book(id)?.let { loadedBook = it; applyAudio(it) }
  }

  // ---------- sleep ----------
  /** Starts the sleep timer with the user's settings. */
  private fun startSleep(durationMs: Long) {
    Trail.i(TAG, "Sleep timer: ${if (durationMs == SleepTimer.END_OF_CHAPTER) "end of chapter" else time(durationMs)}")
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
      if (sleep.isRunning && sleep.durationMs == SleepTimer.END_OF_CHAPTER) putBoolean(EXTRA_SLEEP_CHAPTER_END, true)
      loadedBook?.let { b ->
        putString(EXTRA_SOUND, Sound.forBook(b.audio, settings).toJson())
        putBoolean(EXTRA_SOUND_OWN, b.audio != null)
      }
    })
  }


  private fun phoneButtons() = phoneButtons(this, settings, sleep.takeIf { ::sleep.isInitialized && it.isRunning }?.remainingMs)

  private fun carButtons() = carButtons(
    this, settings, speed = player.playbackParameters.speed, sound = carSound(loadedBook),
    chapters = player.chapterCount > 1 || player.mediaItemCount > 1,
  )

  private fun publishButtons() {
    if (!::carSession.isInitialized) return
    session.setMediaButtonPreferences(phoneButtons())
    carSession.setMediaButtonPreferences(carButtons())
  }

  private inner class Callback : MediaLibrarySession.Callback {
    override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
      val commands = MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS.buildUpon()
      listOf(CMD_SLEEP_TOGGLE, CMD_SLEEP_SET, CMD_SLEEP_OFF, CMD_SOUND_SET, CMD_SPEECH_TOGGLE, CMD_LOUDER_CYCLE, CMD_SPEED_CYCLE, CMD_AUDIO_REFRESH,
        CMD_CHAPTER_PREVIOUS, CMD_CHAPTER_NEXT)
        .forEach { commands.add(SessionCommand(it, Bundle.EMPTY)) }
      val result = MediaSession.ConnectionResult.AcceptedResultBuilder(session).setAvailableSessionCommands(commands.build())
      val car = controller.packageName in CarLibrary.CAR_PACKAGES
      // The notification, lock screen and car have no previous/next, so the skip buttons take
      // those places; the car has chapter buttons of its own.
      if (car || session === carSession || session.isMediaNotificationController(controller)) {
        result.setAvailablePlayerCommands(
          MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS.buildUpon().removeAll(
            Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
          ).build()
        )
      }
      Trail.i(TAG, "Connected: ${who(session, controller)}")
      if (car && carControllers.add(controller) && carControllers.size == 1) carChanged()
      return result.setMediaButtonPreferences(if (session === carSession) carButtons() else phoneButtons()).build()
    }

    override fun onDisconnected(session: MediaSession, controller: MediaSession.ControllerInfo) {
      Trail.i(TAG, "Disconnected: ${who(session, controller)}")
      if (carControllers.remove(controller) && carControllers.isEmpty()) carChanged()
    }

    // Headset and steering-wheel next/previous skip forward/back too.
    override fun onMediaButtonEvent(session: MediaSession, controller: MediaSession.ControllerInfo, intent: Intent): Boolean {
      val key = androidx.core.content.IntentCompat.getParcelableExtra(intent, Intent.EXTRA_KEY_EVENT, KeyEvent::class.java) ?: return false
      val skip = when (key.keyCode) {
        KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> player::seekForward
        KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD, KeyEvent.KEYCODE_MEDIA_REWIND -> player::seekBack
        else -> return false
      }
      if (key.action == KeyEvent.ACTION_DOWN && key.repeatCount == 0) {
        Trail.i(TAG, "Media button ${KeyEvent.keyCodeToString(key.keyCode)} from ${who(session, controller)}")
        skip()
      }
      return true
    }

    override fun onCustomCommand(
      session: MediaSession, controller: MediaSession.ControllerInfo, command: SessionCommand, args: Bundle,
    ): ListenableFuture<SessionResult> {
      Trail.i(TAG, "${command.customAction} from ${who(session, controller)}")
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
        CMD_SPEECH_TOGGLE -> setCarSound { s ->
          s.with(SoundOption.SPEECH, if (s[SoundOption.SPEECH] > 0) 0 else settings.soundLevel(SoundOption.SPEECH))
        }
        CMD_LOUDER_CYCLE -> setCarSound { s -> s.with(SoundOption.LOUDER, (s[SoundOption.LOUDER] + 1) % (SoundOption.LOUDER.max + 1)) }
        CMD_SPEED_CYCLE -> {
          val now = player.playbackParameters.speed
          player.setPlaybackSpeed(CAR_SPEEDS.firstOrNull { it > now + 0.01f } ?: CAR_SPEEDS.first())
        }
        CMD_AUDIO_REFRESH -> scope.launch { reloadAudio() }
        CMD_CHAPTER_PREVIOUS -> player.seekToPrevious()
        CMD_CHAPTER_NEXT -> player.seekToNext()
      }
      return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
    }

    override fun onGetLibraryRoot(
      session: MediaLibrarySession, browser: MediaSession.ControllerInfo, params: LibraryParams?,
    ): ListenableFuture<LibraryResult<MediaItem>> =
      Futures.immediateFuture(LibraryResult.ofItem(car.root(), params))

    override fun onGetChildren(
      session: MediaLibrarySession, browser: MediaSession.ControllerInfo, parentId: String,
      page: Int, pageSize: Int, params: LibraryParams?,
    ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = scope.future {
      carFolders += parentId
      LibraryResult.ofItemList(ImmutableList.copyOf(car.children(parentId)), params)
    }

    override fun onPlayerCommandRequest(session: MediaSession, controller: MediaSession.ControllerInfo, playerCommand: Int): Int {
      Trail.i(TAG, "${commandName(playerCommand)} from ${who(session, controller)}: ${where()}")
      return SessionResult.RESULT_SUCCESS
    }

    // Any folder can be followed (Media3 would ask onGetItem, which knows only books).
    override fun onSubscribe(
      session: MediaLibrarySession, browser: MediaSession.ControllerInfo, parentId: String, params: LibraryParams?,
    ): ListenableFuture<LibraryResult<Void>> = Futures.immediateFuture(LibraryResult.ofVoid())

    override fun onGetItem(
      session: MediaLibrarySession, browser: MediaSession.ControllerInfo, mediaId: String,
    ): ListenableFuture<LibraryResult<MediaItem>> = scope.future {
      val book = parseBookId(mediaId)?.let { db.book(it) }
      if (book == null) LibraryResult.ofError(LibraryResult.RESULT_ERROR_BAD_VALUE) else LibraryResult.ofItem(car.bookItem(book), null)
    }

    // Search in the car: titles, authors and series.
    override fun onSearch(
      session: MediaLibrarySession, browser: MediaSession.ControllerInfo, query: String, params: LibraryParams?,
    ): ListenableFuture<LibraryResult<Void>> = scope.future {
      session.notifySearchResultChanged(browser, query, car.search(query).size, params)
      LibraryResult.ofVoid()
    }

    override fun onGetSearchResult(
      session: MediaLibrarySession, browser: MediaSession.ControllerInfo, query: String, page: Int, pageSize: Int, params: LibraryParams?,
    ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = scope.future {
      LibraryResult.ofItemList(ImmutableList.copyOf(car.search(query).map { car.bookItem(it) }), params)
    }

    /**
     * Controllers send bare "book:<id>" items; expand them to the book's tracks and position.
     * Voice ("play The Long Earth") sends a search instead: the best match plays, or the last book.
     */
    override fun onSetMediaItems(
      mediaSession: MediaSession, controller: MediaSession.ControllerInfo, mediaItems: MutableList<MediaItem>,
      startIndex: Int, startPositionMs: Long,
    ): ListenableFuture<MediaItemsWithStartPosition> = scope.future {
      asked = true
      picks++
      savePositionNow()
      val first = mediaItems.firstOrNull()
      val query = first?.requestMetadata?.searchQuery
      val id = first?.mediaId?.let { parseBookId(it) }
        ?: query?.let { q -> if (q.isBlank()) app.settings.lastBookId.takeIf { it > 0 } else (car.search(q).firstOrNull() ?: searchBooks(db.books(), q).firstOrNull())?.id }
      Trail.i(TAG, "Book asked for by ${who(mediaSession, controller)}: ${first?.mediaId ?: "?"}${query?.let { " (search \"$it\")" } ?: ""} → ${id ?: "none"}; was ${where()}")
      // A book you start goes on the bedside table (until you take it off).
      id?.let { db.setStarred(it, true); AutoDownloadWorker.start(this@PlaybackService) }
      // Should loading fail, the book asked for is still set (and the player says it can't play
      // it): a failed request would leave the one before in the player, for the play that follows.
      try {
        id?.let { queueFor(it) }
      } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
      } catch (e: Exception) {
        Trail.e(TAG, "Loading book $id failed", e)
        null
      } ?: MediaItemsWithStartPosition(mediaItems, startIndex, startPositionMs)
    }

    /** Bluetooth "play" or the system's resume card, with nothing loaded: continue the last book. */
    override fun onPlaybackResumption(
      mediaSession: MediaSession, controller: MediaSession.ControllerInfo, isForPlayback: Boolean,
    ): ListenableFuture<MediaItemsWithStartPosition> = scope.future {
      if (isForPlayback) asked = true
      picks++
      val id = app.settings.lastBookId.takeIf { it > 0 } ?: db.recent(1).firstOrNull()?.id
      Trail.i(TAG, "Resume asked by ${who(mediaSession, controller)}${if (isForPlayback) " to play" else ""}: book ${id ?: "none"}")
      id?.let { queueFor(it) } ?: throw UnsupportedOperationException("Nothing to resume")
    }
  }


  companion object {
    private const val TAG = "Player"
    /** While the service runs: the player as it is now (call on the main thread), for bug reports. */
    @Volatile var snapshot: (() -> org.json.JSONObject)? = null
    /** How long the "Fell asleep?" offer stays once listening goes on. */
    private const val ASLEEP_OFFER_MS = 15 * 60_000L
    const val CMD_SLEEP_TOGGLE = "sleep.toggle"
    const val CMD_SLEEP_SET = "sleep.set"
    const val CMD_SLEEP_OFF = "sleep.off"
    /** Set the current book's own sound (EXTRA_SOUND: JSON of levels, or none for the defaults). */
    const val CMD_SOUND_SET = "sound.set"
    const val CMD_SPEECH_TOGGLE = "sound.speech"
    const val CMD_LOUDER_CYCLE = "sound.louder"
    const val CMD_SPEED_CYCLE = "speed.cycle"
    /** The car's chapter buttons (the car has no previous/next of its own: the skips take their places). */
    const val CMD_CHAPTER_PREVIOUS = "chapter.previous"
    const val CMD_CHAPTER_NEXT = "chapter.next"
    /** Settings changed: apply the book's sound again. */
    const val CMD_AUDIO_REFRESH = "audio.refresh"
    const val EXTRA_SLEEP_DURATION = "duration"
    const val EXTRA_SLEEP_LEFT = "sleepLeft"
    /** The sleep timer runs to the end of the chapter: the player shows its countdown from the chapter's. */
    const val EXTRA_SLEEP_CHAPTER_END = "sleepChapterEnd"
    /** The current book's sound in effect (JSON of levels), and whether it has its own. */
    const val EXTRA_SOUND = "sound"
    const val EXTRA_SOUND_OWN = "soundOwn"
    const val RESUME_REWIND_MS = 3_000L
    private val CAR_SPEEDS = listOf(0.9f, 1f, 1.1f, 1.2f, 1.3f, 1.5f, 1.75f, 2f)

    fun parseBookId(mediaId: String): Long? = mediaId.split(':').takeIf { it.size >= 2 && it[0] == "book" }?.get(1)?.toLongOrNull()
  }
}
