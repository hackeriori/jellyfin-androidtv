package org.jellyfin.androidtv.integration.dream.composable

import android.view.LayoutInflater
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import org.jellyfin.androidtv.R
import org.jellyfin.androidtv.integration.dream.model.DreamContent
import org.jellyfin.androidtv.ui.base.Text
import org.jellyfin.androidtv.ui.composable.modifier.overscan
import org.jellyfin.androidtv.ui.presentation.toMediaItem
import org.koin.compose.koinInject
import timber.log.Timber

/**
 * Plays the movie/series trailer as the screensaver showcase. The video is fitted inside the
 * screen with black bars so the whole frame stays visible, with the title in the top-left corner
 * and audio enabled.
 */
@OptIn(UnstableApi::class)
@Composable
fun DreamContentLibraryShowcase(
	content: DreamContent.LibraryShowcase,
	onFinished: () -> Unit,
) = Box(
	modifier = Modifier
		.fillMaxSize()
		.background(Color.Black),
) {
	val context = LocalContext.current
	val httpDataSourceFactory = koinInject<HttpDataSource.Factory>()
	val currentOnFinished by rememberUpdatedState(onFinished)

	val player = remember(content.preview) {
		ExoPlayer.Builder(context)
			.setMediaSourceFactory(
				DefaultMediaSourceFactory(
					DefaultDataSource.Factory(context, httpDataSourceFactory)
				)
			)
			.build()
			.apply {
				volume = 1f
				setAudioAttributes(
					AudioAttributes.Builder()
						.setUsage(C.USAGE_MEDIA)
						.setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
						.build(),
					true,
				)
			}
	}

	DisposableEffect(player, content.preview) {
		var finished = false
		fun finish() {
			if (finished) return
			finished = true
			currentOnFinished()
		}

		val listener = object : Player.Listener {
			override fun onPlaybackStateChanged(playbackState: Int) {
				if (playbackState == Player.STATE_ENDED) finish()
			}

			override fun onPlayerError(error: PlaybackException) {
				Timber.w(error, "Screensaver trailer playback failed")
				finish()
			}
		}

		player.addListener(listener)
		player.setMediaItem(content.preview.toMediaItem())
		player.prepare()
		player.playWhenReady = true

		onDispose {
			player.removeListener(listener)
			player.stop()
			player.release()
		}
	}

	AndroidView(
		modifier = Modifier.fillMaxSize(),
		factory = { viewContext ->
			LayoutInflater.from(viewContext)
				.inflate(R.layout.view_dream_trailer_player, null) as PlayerView
		},
		update = { view ->
			view.player = player
		},
		onRelease = { view ->
			view.player = null
		},
	)

	// Title in the top-left corner
	val title = content.item.name.orEmpty()
	if (title.isNotEmpty()) {
		Text(
			text = title,
			color = Color.White,
			fontSize = 32.sp,
			maxLines = 2,
			modifier = Modifier
				.align(Alignment.TopStart)
				.overscan()
				.background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(4.dp))
				.padding(horizontal = 16.dp, vertical = 8.dp),
		)
	}

	DreamTrailerProgress(player = player)
}

/** A very thin, unobtrusive progress line along the bottom edge, like a browser loading bar. */
@Composable
private fun BoxScope.DreamTrailerProgress(player: ExoPlayer) {
	var progress by remember(player) { mutableFloatStateOf(0f) }

	LaunchedEffect(player) {
		while (isActive) {
			val duration = player.duration
			progress = if (duration > 0) {
				(player.currentPosition.toFloat() / duration).coerceIn(0f, 1f)
			} else {
				0f
			}
			delay(100)
		}
	}

	Box(
		modifier = Modifier
			.align(Alignment.BottomCenter)
			.fillMaxWidth()
			.height(2.dp)
			.background(Color.White.copy(alpha = 0.12f)),
	) {
		Box(
			modifier = Modifier
				.fillMaxWidth(progress)
				.fillMaxHeight()
				.background(Color.White.copy(alpha = 0.65f)),
		)
	}
}
