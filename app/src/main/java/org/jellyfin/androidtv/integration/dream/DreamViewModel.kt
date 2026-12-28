package org.jellyfin.androidtv.integration.dream

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.cancellable
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.jellyfin.androidtv.integration.dream.model.DreamContent
import org.jellyfin.androidtv.preference.UserPreferences
import org.jellyfin.androidtv.ui.presentation.HoverPreviewRepository
import org.jellyfin.playback.core.PlaybackManager
import org.jellyfin.playback.core.queue.queue
import org.jellyfin.playback.jellyfin.queue.baseItem
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.exception.ApiClientException
import org.jellyfin.sdk.api.client.extensions.itemsApi
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.ItemSortBy
import timber.log.Timber
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class DreamViewModel(
	private val api: ApiClient,
	private val hoverPreviewRepository: HoverPreviewRepository,
	playbackManager: PlaybackManager,
	private val userPreferences: UserPreferences,
) : ViewModel() {
	@OptIn(ExperimentalCoroutinesApi::class)
	private val _mediaContent = playbackManager.queue.entry
		.map { entry ->
			entry
				?.takeIf { it.visibleInScreensaver }
				?.baseItem
				?.let { baseItem -> DreamContent.NowPlaying(entry, baseItem) }
		}
		.stateIn(viewModelScope, SharingStarted.WhileSubscribed(), null)

	// Signal sent by the player when a trailer finishes (or fails) so the next one can start
	private val _nextShowcase = Channel<Unit>(Channel.CONFLATED)

	fun requestNextShowcase() {
		_nextShowcase.trySend(Unit)
	}

	private val _libraryContent = flow {
		// Load first trailer after 2 seconds to force the logo at the start of the screensaver
		emit(null)
		delay(2.seconds)

		val requireParentalRating = userPreferences[UserPreferences.screensaverAgeRatingRequired]
		val maxParentalRating = userPreferences[UserPreferences.screensaverAgeRatingMax]
		emitAll(
			getRandomLibraryShowcaseItems(
				requireParentalRating = requireParentalRating,
				maxParentalRating = maxParentalRating,
				// A batch size of 60 should be equal to 30 minutes of items
				batchSize = 60,
				noItemsDelay = 2.minutes,
				errorDelay = 3.seconds,
				maxShowcaseDuration = 3.minutes,
			)
		)
	}
		.distinctUntilChanged()
		.stateIn(viewModelScope, SharingStarted.WhileSubscribed(), null)

	val content = combine(_mediaContent, _libraryContent) { mediaContent, libraryContent ->
		mediaContent ?: libraryContent ?: DreamContent.Logo
	}.stateIn(
		scope = viewModelScope,
		started = SharingStarted.WhileSubscribed(),
		initialValue = _mediaContent.value ?: _libraryContent.value ?: DreamContent.Logo,
	)

	private fun getRandomLibraryShowcaseItems(
		requireParentalRating: Boolean,
		maxParentalRating: Int,
		batchSize: Int,
		noItemsDelay: Duration,
		errorDelay: Duration,
		maxShowcaseDuration: Duration,
	): Flow<DreamContent.LibraryShowcase?> = flow {
		// Capacity 1 lets the producer resolve the NEXT trailer while the current one is playing,
		// so the transition to the next trailer is immediate when playback ends.
		val showcaseChannel = Channel<DreamContent.LibraryShowcase?>(capacity = 1)
		val producer = viewModelScope.launch(Dispatchers.IO) {
			while (isActive) {
				val items = try {
					val response by api.itemsApi.getItems(
						includeItemTypes = listOf(BaseItemKind.MOVIE, BaseItemKind.SERIES),
						recursive = true,
						sortBy = listOf(ItemSortBy.RANDOM),
						limit = batchSize,
						maxOfficialRating = if (maxParentalRating == -1) null else maxParentalRating.toString(),
						hasParentalRating = if (requireParentalRating) true else null,
					)
					response.items
				} catch (err: ApiClientException) {
					Timber.e(err)
					null
				}

				if (items == null) {
					showcaseChannel.send(null)
					delay(errorDelay)
				} else if (items.isEmpty()) {
					showcaseChannel.send(null)
					delay(noItemsDelay)
				} else {
					for (item in items) {
						val preview = resolvePreview(item) ?: continue
						showcaseChannel.send(DreamContent.LibraryShowcase(item, preview))
					}
				}
			}
		}

		try {
			for (showcase in showcaseChannel) {
				// Discard any stale signal from a previous trailer
				_nextShowcase.tryReceive()
				emit(showcase)

				if (showcase != null) {
					// Play the full trailer, then move on to the pre-resolved next one
					withTimeoutOrNull(maxShowcaseDuration) {
						_nextShowcase.receive()
					}
				}
			}
		} finally {
			producer.cancel()
		}
	}.cancellable()

	private suspend fun resolvePreview(item: BaseItemDto) = try {
		hoverPreviewRepository.resolve(item.id)
	} catch (err: CancellationException) {
		throw err
	} catch (err: Exception) {
		Timber.w(err, "Failed to resolve trailer for item %s", item.id)
		null
	}
}
