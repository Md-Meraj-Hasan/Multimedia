package com.meraj.mediaplayer

import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Color
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.google.common.util.concurrent.ListenableFuture
import java.util.Locale

/** Full-screen controls attached to the single ExoPlayer owned by MerajPlaybackService. */
class NativeVideoPlayerActivity : Activity() {
    private lateinit var root: FrameLayout
    private lateinit var playerView: PlayerView
    private lateinit var controls: LinearLayout
    private lateinit var topBar: LinearLayout
    private lateinit var gestureIndicator: View
    private lateinit var playButton: ImageButton
    private lateinit var seekBar: SeekBar
    private lateinit var positionLabel: TextView
    private lateinit var durationLabel: TextView
    private lateinit var speedButton: TextView
    private lateinit var fitButton: TextView
    private lateinit var rotateButton: TextView
    private lateinit var lockButton: TextView
    private lateinit var shareButton: TextView
    private lateinit var volumeButton: TextView
    private lateinit var titleLabel: TextView
    private lateinit var thumbnailScroll: HorizontalScrollView
    private lateinit var thumbnailRow: LinearLayout
    private val thumbnailCards = mutableListOf<FrameLayout>()
    private val thumbnailImages = mutableListOf<ImageView>()
    private var thumbnailUris: List<String> = emptyList()
    private lateinit var scaleDetector: ScaleGestureDetector
    private var pinchScale = 1f
    private var isPinching = false
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private var listener: Player.Listener? = null
    private var previousQueue: List<MediaItem> = emptyList()
    private var previousIndex = 0
    private var previousPosition = 0L
    private var previousPlayWhenReady = false
    private var queueSnapshotTaken = false
    private var videoUri: Uri? = null
    private var videoTitle = "Video"
    private var locked = false
    private var fitMode = 0
    private var speed = 1f
    private var volumeMuted = false
    private var seeking = false
    private var lastTap = 0L
    // Side-swipe gestures: left half adjusts screen brightness; right half adjusts volume.
    private var gestureStartX = 0f
    private var gestureStartY = 0f
    private var gestureStartVolume = 1f
    private var gestureStartBrightness = 0.5f
    private var activeSideGesture = 0 // 0=none, 1=brightness, 2=volume
    private var sideGestureAdjusted = false
    private val handler = Handler(Looper.getMainLooper())
    private val hideControls = Runnable { if (!locked) { controls.visibility = View.GONE; topBar.visibility = View.GONE } }
    private val progress = object : Runnable {
        override fun run() {
            val p = controller
            if (p != null && !seeking) {
                val duration = p.duration.takeIf { it > 0L } ?: 0L
                if (!seeking) {
                    seekBar.max = duration.coerceAtMost(Int.MAX_VALUE.toLong()).toInt().coerceAtLeast(1)
                    seekBar.progress = p.currentPosition.coerceAtMost(seekBar.max.toLong()).toInt()
                    positionLabel.text = formatTime(p.currentPosition)
                }
                durationLabel.text = formatTime(duration)
                playButton.setImageResource(android.R.drawable.ic_media_pause.takeIf { p.isPlaying } ?: android.R.drawable.ic_media_play)
            }
            handler.postDelayed(this, 400)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR
        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        playerView = PlayerView(this).apply {
            useController = false
            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
            setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
            setKeepContentOnPlayerReset(true)
        }
        root.addView(playerView, FrameLayout.LayoutParams(-1, -1))
        gestureIndicator = View(this).apply {
            background = GradientDrawable().apply {
                setColor(Color.rgb(74, 224, 205))
                cornerRadius = dp(3).toFloat()
            }
            visibility = View.GONE
            alpha = 0.95f
        }
        root.addView(gestureIndicator, FrameLayout.LayoutParams(dp(4), dp(72), Gravity.CENTER_VERTICAL or Gravity.LEFT))
        scaleDetector = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                isPinching = true
                handler.removeCallbacks(hideControls)
                return true
            }
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                pinchScale = (pinchScale * detector.scaleFactor).coerceIn(1f, 2f)
                playerView.scaleX = pinchScale
                playerView.scaleY = pinchScale
                return true
            }
            override fun onScaleEnd(detector: ScaleGestureDetector) {
                isPinching = false
                if (pinchScale <= 1.02f) {
                    pinchScale = 1f
                    playerView.scaleX = 1f
                    playerView.scaleY = 1f
                }
                showControls()
            }
        })
        playerView.setOnTouchListener { _, event ->
            scaleDetector.onTouchEvent(event)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    gestureStartX = event.x
                    gestureStartY = event.y
                    gestureStartVolume = controller?.volume ?: 1f
                    val currentBrightness = window.attributes.screenBrightness
                    gestureStartBrightness = if (currentBrightness in 0.01f..1f) currentBrightness else 0.5f
                    activeSideGesture = 0
                    sideGestureAdjusted = false
                    gestureIndicator.visibility = View.GONE
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!isPinching && !sideGestureAdjusted) {
                        val dx = event.x - gestureStartX
                        val dy = event.y - gestureStartY
                        if (kotlin.math.abs(dy) > dp(24) && kotlin.math.abs(dy) > kotlin.math.abs(dx) * 1.2f) {
                            activeSideGesture = if (gestureStartX < root.width / 2f) 1 else 2
                            sideGestureAdjusted = true
                            handler.removeCallbacks(hideControls)
                        }
                    }
                    if (!isPinching && sideGestureAdjusted) {
                        val delta = ((gestureStartY - event.y) / root.height.coerceAtLeast(1).toFloat()).coerceIn(-1f, 1f)
                        if (activeSideGesture == 1) {
                            val brightness = (gestureStartBrightness + delta).coerceIn(0.05f, 1f)
                            val attrs = window.attributes
                            attrs.screenBrightness = brightness
                            window.attributes = attrs
                            updateGestureIndicator(brightness, activeSideGesture)
                        } else if (activeSideGesture == 2) {
                            val newVolume = (gestureStartVolume + delta).coerceIn(0f, 1f)
                            controller?.volume = newVolume
                            volumeMuted = newVolume <= 0.001f
                            if (::volumeButton.isInitialized) volumeButton.text = if (volumeMuted) "🔇\nVolume" else "🔊\nVolume"
                            updateGestureIndicator(newVolume, activeSideGesture)
                        }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (sideGestureAdjusted && !isPinching) {
                        gestureIndicator.visibility = View.GONE
                    } else if (!locked && !isPinching && event.pointerCount <= 1) {
                        val now = System.currentTimeMillis()
                        if (now - lastTap < 300) { toggleFit(); lastTap = 0L } else { lastTap = now; toggleControls() }
                    }
                    activeSideGesture = 0
                    sideGestureAdjusted = false
                }
            }
            true
        }
        buildControls()
        setContentView(root)
        val rawUri = intent.getStringExtra(EXTRA_URI)
        if (rawUri.isNullOrBlank()) { finish(); return }
        videoUri = Uri.parse(rawUri)
        videoTitle = intent.getStringExtra(EXTRA_TITLE) ?: videoUri?.lastPathSegment ?: "Video"
        thumbnailUris = intent.getStringArrayListExtra(EXTRA_QUEUE_URIS).orEmpty().ifEmpty { listOf(rawUri) }
        val token = SessionToken(this, ComponentName(this, MerajPlaybackService::class.java))
        val future = MediaController.Builder(this, token).buildAsync()
        controllerFuture = future
        future.addListener({
            if (isFinishing || isDestroyed) return@addListener
            try {
                val c = future.get()
                controller = c
                playerView.player = c
                snapshotQueue(c)
                val uri = videoUri ?: return@addListener
                // MediaStore document/content URIs often have no file extension. Give
                // Media3 the provider MIME type explicitly so it does not mis-detect
                // large local videos as an unknown/unsupported media source.
                val providerMime = try { contentResolver.getType(uri) } catch (_: Exception) { null }
                val fallbackMime = when (uri.lastPathSegment?.substringAfterLast('.', "")?.lowercase(Locale.US)) {
                    "mp4", "m4v" -> "video/mp4"
                    "mkv" -> "video/x-matroska"
                    "webm" -> "video/webm"
                    "mov" -> "video/quicktime"
                    "3gp" -> "video/3gpp"
                    "ts", "m2ts" -> "video/mp2t"
                    "avi" -> "video/avi"
                    else -> null
                }
                val mime = providerMime?.takeIf { it.startsWith("video/") } ?: fallbackMime
                val queueUris = intent.getStringArrayListExtra(EXTRA_QUEUE_URIS).orEmpty()
                val queueTitles = intent.getStringArrayListExtra(EXTRA_QUEUE_TITLES).orEmpty()
                val queueMimes = intent.getStringArrayListExtra(EXTRA_QUEUE_MIMES).orEmpty()
                val mediaItems = ArrayList<MediaItem>()
                for (i in queueUris.indices) {
                    val qUri = Uri.parse(queueUris[i])
                    val qTitle = queueTitles.getOrNull(i) ?: qUri.lastPathSegment ?: "Video"
                    val qMime = queueMimes.getOrNull(i)?.takeIf { it.startsWith("video/") }
                        ?: try { contentResolver.getType(qUri)?.takeIf { it.startsWith("video/") } } catch (_: Exception) { null }
                    val builder = MediaItem.Builder().setMediaId(qUri.toString()).setUri(qUri)
                        .setMediaMetadata(MediaMetadata.Builder().setTitle(qTitle).build())
                    if (qMime != null && qMime != "video/*") builder.setMimeType(qMime)
                    mediaItems.add(builder.build())
                }
                if (mediaItems.isEmpty()) {
                    val builder = MediaItem.Builder().setMediaId(uri.toString()).setUri(uri)
                        .setMediaMetadata(MediaMetadata.Builder().setTitle(videoTitle).build())
                    if (mime != null) builder.setMimeType(mime)
                    mediaItems.add(builder.build())
                }
                val selectedIndex = mediaItems.indexOfFirst { it.mediaId == uri.toString() }.coerceAtLeast(0)
                c.setMediaItems(mediaItems, selectedIndex, 0L)
                c.setPlaybackSpeed(speed)
                c.prepare()
                c.playWhenReady = true
                c.play()
                val l = object : Player.Listener {
                    override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                        android.util.Log.e("NiceMultimediaVideo", "Shared Media3 playback failed: ${error.errorCodeName}", error)
                        runOnUiThread { Toast.makeText(this@NativeVideoPlayerActivity, "Video playback failed: ${error.errorCodeName}", Toast.LENGTH_LONG).show() }
                    }
                    override fun onIsPlayingChanged(isPlaying: Boolean) { playButton.setImageResource(if (isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play) }
                    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                        val current = mediaItem ?: return
                        videoUri = current.localConfiguration?.uri ?: runCatching { Uri.parse(current.mediaId) }.getOrNull()
                        videoTitle = current.mediaMetadata.title?.toString()?.takeIf { it.isNotBlank() } ?: videoUri?.lastPathSegment ?: "Video"
                        runOnUiThread {
                            titleLabel.text = videoTitle
                            thumbnailCards.forEachIndexed { index, card -> card.background = thumbnailBorder(index == (controller?.currentMediaItemIndex ?: -1)) }
                        }
                    }
                }
                listener = l; c.addListener(l)
                loadQueueThumbnails()
                handler.post(progress); showControls()
            } catch (e: Exception) {
                android.util.Log.e("NiceMultimediaVideo", "Could not connect to shared MediaSession", e)
                Toast.makeText(this, "Could not open video player", Toast.LENGTH_LONG).show(); finish()
            }
        }, com.google.common.util.concurrent.MoreExecutors.directExecutor())
    }

    private fun buildControls() {
        controls = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(7), dp(8), dp(7))
            background = panelBackground()
        }
        val top = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(10), dp(4), dp(10), dp(4))
            background = null
        }
        // Requested layout: speed button on the LEFT, title in the middle, share on the RIGHT.
        speedButton = compactTool("1×  ▾") { showSpeedPicker() }.apply {
            contentDescription = "Playback speed menu"
            minWidth = dp(76)
            textSize = 16f
            setPadding(dp(10), dp(8), dp(10), dp(8))
            isClickable = true
            isFocusable = true
        }
        top.addView(speedButton, LinearLayout.LayoutParams(-2, dp(48)))
        titleLabel = TextView(this).apply {
            text = videoTitle; setTextColor(Color.WHITE); textSize = 14f
            maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), 0, dp(8), 0)
        }
        top.addView(titleLabel, LinearLayout.LayoutParams(0, dp(48), 1f))
        shareButton = compactTool("↗  Share") { shareCurrentVideo() }.apply {
            contentDescription = "Share current video"
            minWidth = dp(88)
            textSize = 16f
            setPadding(dp(10), dp(8), dp(10), dp(8))
            isClickable = true
            isFocusable = true
        }
        top.addView(shareButton, LinearLayout.LayoutParams(-2, dp(48)))
        topBar = top
        top.background = null
        root.addView(topBar, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))

        // Dedicated main playback row: previous, large 5-second rewind, play/pause, forward, next.
        val middle = LinearLayout(this).apply {
            minimumHeight = dp(58); orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER; weightSum = 5f
            background = toolBackground(); setPadding(dp(5), dp(3), dp(5), dp(3))
        }
        fun makeIcon(icon: Int, action: () -> Unit): ImageButton = iconButton(icon, action).apply {
            background = toolBackground(); setColorFilter(Color.WHITE)
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        fun seekIcon(symbol: String, description: String, action: () -> Unit): TextView = compactTool(symbol, action).apply {
            textSize = 26f; setTextColor(Color.WHITE); background = toolBackground()
            contentDescription = description; minWidth = dp(48); minHeight = dp(48)
            setPadding(dp(5), dp(4), dp(5), dp(4))
        }
        val previousButton = makeIcon(android.R.drawable.ic_media_previous) {
            controller?.let { p ->
                if (p.hasPreviousMediaItem()) p.seekToPreviousMediaItem()
                else if (p.currentPosition > 3000L) p.seekTo(0L)
                else Toast.makeText(this, "This is the first video in the queue", Toast.LENGTH_SHORT).show()
            } ?: Toast.makeText(this, "Player is not ready yet", Toast.LENGTH_SHORT).show()
        }
        middle.addView(previousButton, LinearLayout.LayoutParams(0, dp(50), 1f))
        val rewind = seekIcon("⟲", "Rewind 5 seconds") {
            controller?.let { it.seekTo((it.currentPosition - 5_000).coerceAtLeast(0)) }
        }
        middle.addView(rewind, LinearLayout.LayoutParams(0, dp(50), 1f))
        playButton = ImageButton(this).apply {
            setImageResource(android.R.drawable.ic_media_play); setColorFilter(Color.WHITE)
            background = primaryToolBackground(); setPadding(dp(9), dp(9), dp(9), dp(9))
            scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
            contentDescription = "Play or pause"
            setOnClickListener { controller?.let { if (it.isPlaying) it.pause() else it.play() }; showControls() }
        }
        middle.addView(playButton, LinearLayout.LayoutParams(0, dp(50), 1.15f))
        val forward = seekIcon("⟳", "Forward 15 seconds") {
            controller?.let { it.seekTo((it.currentPosition + 15_000).coerceAtMost(it.duration.takeIf { d -> d > 0 } ?: Long.MAX_VALUE)) }
        }
        middle.addView(forward, LinearLayout.LayoutParams(0, dp(50), 1f))
        val nextButton = makeIcon(android.R.drawable.ic_media_next) {
            controller?.let { p -> if (p.hasNextMediaItem()) p.seekToNextMediaItem() else Toast.makeText(this, "No next video in playback queue", Toast.LENGTH_SHORT).show() }
                ?: Toast.makeText(this, "Player is not ready yet", Toast.LENGTH_SHORT).show()
        }
        middle.addView(nextButton, LinearLayout.LayoutParams(0, dp(50), 1f))
        controls.addView(middle, LinearLayout.LayoutParams(-1, dp(62)))

        // Utility tools are intentionally separated from the main playback row.
        val utilityRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            background = toolBackground(); setPadding(dp(4), dp(2), dp(4), dp(2))
        }
        fun utility(label: String, glyph: String, action: () -> Unit): TextView = compactTool("$glyph\n$label", action).apply {
            textSize = 12f; setTextColor(Color.WHITE); maxLines = 2; minHeight = dp(48)
            background = null; setPadding(dp(4), dp(4), dp(4), dp(4))
            contentDescription = label
        }
        fitButton = utility("Display", "⛶") { toggleFit() }
        volumeButton = utility("Volume", "🔊") { showVolumePicker() }
        rotateButton = utility("Landscape", "▱") { toggleOrientation() }
        lockButton = utility("Lock", "🔒") {
            locked = !locked
            lockButton.text = if (locked) "🔒\nLock" else "🔓\nLock"
            lockButton.contentDescription = if (locked) "Unlock video controls" else "Lock video controls"
            setControlsLocked(locked)
            if (locked) { handler.removeCallbacks(hideControls); Toast.makeText(this, "Controls locked — tap lock to unlock", Toast.LENGTH_SHORT).show() }
            else { showControls(); Toast.makeText(this, "Controls unlocked", Toast.LENGTH_SHORT).show() }
        }
        listOf(fitButton, volumeButton, rotateButton, lockButton).forEach { utilityRow.addView(it, LinearLayout.LayoutParams(0, dp(54), 1f)) }
        val utilitySpacing = LinearLayout.LayoutParams(-1, dp(56)); utilitySpacing.topMargin = dp(5)
        controls.addView(utilityRow, utilitySpacing)
        val seekRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; orientation = LinearLayout.HORIZONTAL }
        positionLabel = timeLabel("00:00"); seekRow.addView(positionLabel)
        seekBar = SeekBar(this).apply {
            max = 1000
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onStartTrackingTouch(sb: SeekBar) { seeking = true; handler.removeCallbacks(hideControls) }
                override fun onProgressChanged(sb: SeekBar, value: Int, fromUser: Boolean) { if (fromUser) positionLabel.text = formatTime(value.toLong()) }
                override fun onStopTrackingTouch(sb: SeekBar) {
                    val target = sb.progress.toLong().coerceAtLeast(0L)
                    controller?.let { p ->
                        val duration = p.duration
                        p.seekTo(if (duration > 0L) target.coerceAtMost(duration) else target)
                    }
                    seeking = false
                    showControls()
                }
            })
        }
        seekRow.addView(seekBar, LinearLayout.LayoutParams(0, 34, 1f)); durationLabel = timeLabel("00:00"); seekRow.addView(durationLabel)
        controls.addView(seekRow)

        thumbnailScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER
            clipToPadding = false; setPadding(dp(1), dp(4), dp(1), dp(2))
        }
        thumbnailRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        thumbnailScroll.addView(thumbnailRow, ViewGroup.LayoutParams(-2, -2))
        val thumbParams = LinearLayout.LayoutParams(-1, -2)
        thumbParams.topMargin = dp(3)
        controls.addView(thumbnailScroll, thumbParams)
        rebuildThumbnailCards()

        val controlsParams = FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM)
        controlsParams.bottomMargin = dp(12)
        controlsParams.leftMargin = dp(6); controlsParams.rightMargin = dp(6)
        root.addView(controls, controlsParams)
        controls.setOnClickListener { showControls() }
    }

    private fun isLandscape(): Boolean = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE

    private fun rebuildThumbnailCards() {
        if (!::thumbnailRow.isInitialized) return
        thumbnailRow.removeAllViews(); thumbnailCards.clear(); thumbnailImages.clear()
        val uris = thumbnailUris.ifEmpty { listOfNotNull(videoUri?.toString()) }
        uris.forEachIndexed { index, raw ->
            val card = FrameLayout(this).apply {
                background = thumbnailBorder(index == (controller?.currentMediaItemIndex ?: 0))
                setPadding(dp(2), dp(2), dp(2), dp(2))
                isClickable = true; isFocusable = true
                contentDescription = "Play ${intent.getStringArrayListExtra(EXTRA_QUEUE_TITLES)?.getOrNull(index) ?: Uri.parse(raw).lastPathSegment ?: "video"}"
                setOnClickListener {
                    controller?.let { player -> if (index in 0 until player.mediaItemCount) { player.seekTo(index, 0L); player.play(); showControls() } }
                }
            }
            val image = ImageView(this).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP; setBackgroundColor(Color.rgb(18, 28, 34))
                contentDescription = "Video thumbnail ${index + 1}"
            }
            card.addView(image, FrameLayout.LayoutParams(-1, -1))
            val title = TextView(this).apply {
                text = intent.getStringArrayListExtra(EXTRA_QUEUE_TITLES)?.getOrNull(index)
                    ?: Uri.parse(raw).lastPathSegment?.take(22) ?: "Video ${index + 1}"
                textSize = 9f; setTextColor(Color.WHITE); maxLines = 1
                setPadding(dp(4), dp(2), dp(4), dp(2))
                setBackgroundColor(Color.argb(190, 0, 0, 0))
                gravity = Gravity.CENTER_VERTICAL
            }
            val titleParams = FrameLayout.LayoutParams(-1, dp(18), Gravity.BOTTOM)
            card.addView(title, titleParams)
            val itemParams = LinearLayout.LayoutParams(dp(if (isLandscape()) 76 else 150), dp(if (isLandscape()) 44 else 84))
            itemParams.marginEnd = dp(7)
            thumbnailRow.addView(card, itemParams)
            thumbnailCards.add(card); thumbnailImages.add(image)
        }
    }

    private fun thumbnailBorder(selected: Boolean) = GradientDrawable().apply {
        setColor(Color.rgb(12, 20, 27)); cornerRadius = dp(7).toFloat()
        setStroke(dp(if (selected) 3 else 1), if (selected) Color.rgb(255, 45, 142) else Color.rgb(100, 130, 145))
    }

    private fun loadQueueThumbnails() {
        rebuildThumbnailCards()
        val uris = thumbnailUris.ifEmpty { listOfNotNull(videoUri?.toString()) }
        Thread({
            uris.forEachIndexed { index, raw ->
                var bitmap: Bitmap? = null
                try {
                    val retriever = MediaMetadataRetriever()
                    try {
                        retriever.setDataSource(this, Uri.parse(raw))
                        bitmap = retriever.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    } finally { retriever.release() }
                } catch (e: Exception) {
                    android.util.Log.w("NiceMultimediaVideo", "Thumbnail unavailable for queue item $index", e)
                }
                val frame = bitmap
                if (frame != null) runOnUiThread {
                    if (!isFinishing && index < thumbnailImages.size) thumbnailImages[index].setImageBitmap(frame)
                    else frame.recycle()
                }
            }
        }, "VideoThumbnailLoader").start()
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::thumbnailRow.isInitialized) loadQueueThumbnails()
    }

    // Match the app's existing dark-teal / aqua palette; controls should look native to the GUI,
    // not like newly added default Android buttons.
    private fun panelBackground() = GradientDrawable().apply {
        setColor(Color.argb(224, 5, 20, 24))
        cornerRadius = dp(12).toFloat()
        setStroke(dp(1), Color.argb(105, 105, 207, 197))
    }
    private fun toolBackground() = GradientDrawable().apply {
        setColor(Color.argb(225, 7, 27, 32))
        cornerRadius = dp(9).toFloat()
        setStroke(dp(1), Color.argb(115, 105, 207, 197))
    }
    private fun primaryToolBackground() = GradientDrawable().apply {
        setColor(Color.rgb(20, 123, 112))
        cornerRadius = dp(10).toFloat()
        setStroke(dp(1), Color.rgb(71, 217, 200))
    }

    private fun compactTool(label: String, action: () -> Unit): TextView = TextView(this).apply {
        text = label; textSize = 14f; setTextColor(Color.WHITE); gravity = Gravity.CENTER; maxLines = 1; includeFontPadding = false
        setPadding(4, 6, 4, 6); minWidth = 0
        isClickable = true; isFocusable = true
        setOnClickListener { action(); showControls() }
    }

    private fun tool(label: String, action: () -> Unit): TextView = TextView(this).apply {
        text = label; textSize = 15f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
        setPadding(12, 12, 12, 12); setOnClickListener { action(); showControls() }
    }
    private fun iconButton(icon: Int, action: () -> Unit): ImageButton = ImageButton(this).apply {
        setImageResource(icon); setColorFilter(Color.rgb(226, 255, 251)); background = toolBackground()
        layoutParams = LinearLayout.LayoutParams(0, 58, 1f); setPadding(10, 10, 10, 10)
        scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
        setOnClickListener { action(); showControls() }
    }
    private fun timeLabel(value: String) = TextView(this).apply { text = value; setTextColor(Color.WHITE); textSize = 12f; setPadding(5, 0, 5, 0) }
    private fun setControlsLocked(value: Boolean) {
        fun visit(view: View) {
            if (view === lockButton) return
            view.isEnabled = !value
            if (view is android.view.ViewGroup) {
                for (i in 0 until view.childCount) visit(view.getChildAt(i))
            }
        }
        // Keep the lock button enabled so the user can always unlock the controls.
        visit(controls)
        visit(topBar)
        lockButton.isEnabled = true
        lockButton.alpha = 1f
    }
    private fun toggleControls() {
        if (controls.visibility == View.VISIBLE || topBar.visibility == View.VISIBLE) {
            if (!locked) { controls.visibility = View.GONE; topBar.visibility = View.GONE; handler.removeCallbacks(hideControls) }
        } else showControls()
    }
    private fun showControls() {
        controls.visibility = View.VISIBLE
        topBar.visibility = View.VISIBLE
        handler.removeCallbacks(hideControls)
        if (!locked) handler.postDelayed(hideControls, 5000)
    }
    private fun updateGestureIndicator(level: Float, side: Int) {
        val value = level.coerceIn(0f, 1f)
        val height = dp(24) + (dp(112) * value).toInt()
        val params = (gestureIndicator.layoutParams as FrameLayout.LayoutParams)
        params.width = dp(4)
        params.height = height
        params.gravity = Gravity.CENTER_VERTICAL or (if (side == 1) Gravity.LEFT else Gravity.RIGHT)
        params.leftMargin = if (side == 1) dp(28) else 0
        params.rightMargin = if (side == 2) dp(28) else 0
        gestureIndicator.layoutParams = params
        gestureIndicator.visibility = View.VISIBLE
    }
    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun showVolumePicker() {
        val p = controller
        if (p == null) {
            Toast.makeText(this, "Player is not ready yet", Toast.LENGTH_SHORT).show()
            return
        }
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(12), dp(22), dp(8))
        }
        val label = TextView(this).apply {
            text = if (volumeMuted) "Volume: muted" else "Volume: ${(p.volume * 100).toInt()}%"
            textSize = 14f
        }
        panel.addView(label)
        val slider = SeekBar(this).apply {
            max = 100
            progress = if (volumeMuted) 0 else (p.volume * 100).toInt().coerceIn(0, 100)
        }
        panel.addView(slider)
        val dialog = AlertDialog.Builder(this)
            .setTitle("Video volume")
            .setView(panel)
            .setNegativeButton("Mute", null)
            .setPositiveButton("Done", null)
            .create()
        slider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onStartTrackingTouch(sb: SeekBar) {}
            override fun onProgressChanged(sb: SeekBar, value: Int, fromUser: Boolean) {
                if (!fromUser) return
                val current = controller ?: return
                current.volume = value / 100f
                volumeMuted = value == 0
                volumeButton.text = if (volumeMuted) "🔇\nVolume" else "🔊\nVolume"
                label.text = if (volumeMuted) "Volume: muted" else "Volume: $value%"
            }
            override fun onStopTrackingTouch(sb: SeekBar) {}
        })
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener {
                controller?.volume = 0f
                volumeMuted = true
                volumeButton.text = "🔇\nVolume"
                slider.progress = 0
                label.text = "Volume: muted"
            }
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                if (slider.progress > 0) volumeMuted = false
                volumeButton.text = if (volumeMuted) "🔇\nVolume" else "🔊\nVolume"
                dialog.dismiss()
                showControls()
            }
        }
        dialog.show()
        showControls()
    }

    private fun shareCurrentVideo() {
        val uri = videoUri ?: run { Toast.makeText(this, "Video URI unavailable", Toast.LENGTH_SHORT).show(); return }
        try {
            val send = Intent(Intent.ACTION_SEND).apply {
                type = contentResolver.getType(uri) ?: "video/*"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                clipData = android.content.ClipData.newUri(contentResolver, videoTitle, uri)
            }
            startActivity(Intent.createChooser(send, "Share video"))
        } catch (e: Exception) {
            Toast.makeText(this, "Could not share video: ${e.message ?: "unknown error"}", Toast.LENGTH_LONG).show()
        }
    }
    private fun toggleFit() { fitMode = (fitMode + 1) % 3; playerView.resizeMode = when (fitMode) { 1 -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM; 2 -> AspectRatioFrameLayout.RESIZE_MODE_FILL; else -> AspectRatioFrameLayout.RESIZE_MODE_FIT }; fitButton.text = when (fitMode) { 1 -> "⛶\nZoom"; 2 -> "⛶\nFill"; else -> "⛶\nDisplay" }; showControls() }
    private fun toggleOrientation() { requestedOrientation = if (resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE) ActivityInfo.SCREEN_ORIENTATION_PORTRAIT else ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE; showControls() }
    private fun showSpeedPicker() {
        val values = arrayOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f)
        val labels = values.map { if (it == 1f) "1× Normal" else "${it}×" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Playback speed")
            .setSingleChoiceItems(labels, values.indexOf(speed).coerceAtLeast(0)) { dialog, which ->
                speed = values[which]
                val active = controller
                if (active == null) {
                    Toast.makeText(this, "Player is not ready yet", Toast.LENGTH_SHORT).show()
                } else {
                    active.setPlaybackSpeed(speed)
                    speedButton.text = if (speed == 1f) "1× ▾" else "${speed}× ▾"
                }
                dialog.dismiss()
                showControls()
            }
            .setNegativeButton("Cancel", null)
            .show()
        showControls()
    }
    private fun snapshotQueue(p: MediaController) { if (queueSnapshotTaken) return; previousQueue = (0 until p.mediaItemCount).map { p.getMediaItemAt(it) }; previousIndex = p.currentMediaItemIndex.coerceAtLeast(0); previousPosition = p.currentPosition.coerceAtLeast(0L); previousPlayWhenReady = p.playWhenReady; queueSnapshotTaken = true }
    private fun formatTime(ms: Long): String { val s = (ms.coerceAtLeast(0L) / 1000); return if (s >= 3600) String.format(Locale.US, "%d:%02d:%02d", s/3600, (s%3600)/60, s%60) else String.format(Locale.US, "%02d:%02d", s/60, s%60) }
    override fun onStop() { super.onStop() }
    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        handler.removeCallbacks(hideControls)
        // Close only the video Activity; keep the shared playback service alive for audio.
        finish()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null); playerView.player = null
        val c = controller; listener?.let { c?.removeListener(it) }
        if (isFinishing && queueSnapshotTaken && c != null) try {
            if (previousQueue.isNotEmpty()) { c.setMediaItems(previousQueue, previousIndex.coerceIn(0, previousQueue.lastIndex), previousPosition); c.prepare(); if (previousPlayWhenReady) c.play() else c.pause() } else c.clearMediaItems()
        } catch (e: Exception) { android.util.Log.w("NiceMultimediaVideo", "Could not restore previous audio queue", e) }
        controllerFuture?.let { MediaController.releaseFuture(it) }; controllerFuture = null; controller = null
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON); if (isFinishing) requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT; super.onDestroy()
    }
    companion object {
        const val EXTRA_URI = "com.meraj.mediaplayer.VIDEO_URI"
        const val EXTRA_TITLE = "com.meraj.mediaplayer.VIDEO_TITLE"
        const val EXTRA_QUEUE_URIS = "com.meraj.mediaplayer.VIDEO_QUEUE_URIS"
        const val EXTRA_QUEUE_TITLES = "com.meraj.mediaplayer.VIDEO_QUEUE_TITLES"
        const val EXTRA_QUEUE_MIMES = "com.meraj.mediaplayer.VIDEO_QUEUE_MIMES"
    }
}
