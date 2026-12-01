package com.nendo.argosy.data.frontend

import com.nendo.argosy.R
import com.nendo.argosy.core.notification.NotificationDuration
import com.nendo.argosy.core.notification.NotificationManager
import com.nendo.argosy.core.notification.NotificationText
import com.nendo.argosy.core.notification.NotificationType
import com.nendo.argosy.data.download.DownloadCompletionEvent
import com.nendo.argosy.data.download.DownloadManager
import com.nendo.argosy.util.SafeCoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "EsdeCoverDownloadObserver"
private const val NOTICE_KEY = "esde-covers"

/**
 * Writes a game's ES-DE cover once its base game download completes, on every completion path
 * [DownloadManager.completionEvents] reports. Update, DLC and other add-on files write nothing.
 */
@Singleton
class EsdeCoverDownloadObserver @Inject constructor(
    private val downloadManager: DownloadManager,
    private val coverWriter: EsdeCoverWriter,
    private val notificationManager: NotificationManager
) {
    private val scope = SafeCoroutineScope(Dispatchers.IO, TAG)

    fun start() {
        scope.launch {
            downloadManager.completionEvents.collect { event ->
                if (event.isBaseGame) scope.launch { writeCover(event) }
            }
        }
    }

    private suspend fun writeCover(event: DownloadCompletionEvent) {
        val result = coverWriter.writeForGame(event.gameId)
        if (result is EsdeCoverResult.Unwritable) {
            notificationManager.show(
                title = NotificationText.Res(R.string.notif_esde_covers_unwritable_title),
                subtitle = NotificationText.Res(R.string.notif_esde_covers_unwritable_subtitle, listOf(result.dir)),
                type = NotificationType.WARNING,
                duration = NotificationDuration.MEDIUM,
                key = NOTICE_KEY
            )
        }
    }
}
