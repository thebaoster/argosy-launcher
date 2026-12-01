package com.nendo.argosy.data.nsw

import com.nendo.argosy.R
import com.nendo.argosy.core.notification.NotificationDuration
import com.nendo.argosy.core.notification.NotificationManager
import com.nendo.argosy.core.notification.NotificationText
import com.nendo.argosy.core.notification.NotificationType
import com.nendo.argosy.data.download.DownloadManager
import com.nendo.argosy.data.local.dao.GameDao
import com.nendo.argosy.data.preferences.UserPreferencesRepository
import com.nendo.argosy.data.repository.SiblingGroupRepository
import com.nendo.argosy.util.SafeCoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "SwitchAddonDownloadObserver"
private const val NOTICE_KEY_PREFIX = "switch-addons-"

/**
 * Pulls a Switch game's update and DLC once its base game download completes, unpacks each add-on
 * that arrives compressed, and re-applies library visibility when Pull Switch Updates and DLC is
 * switched on or off.
 */
@Singleton
class SwitchAddonDownloadObserver @Inject constructor(
    private val downloadManager: DownloadManager,
    private val puller: SwitchAddonPuller,
    private val unpacker: SwitchAddonUnpacker,
    private val gameDao: GameDao,
    private val siblingGroupRepository: SiblingGroupRepository,
    private val preferencesRepository: UserPreferencesRepository,
    private val notificationManager: NotificationManager
) {
    private val scope = SafeCoroutineScope(Dispatchers.IO, TAG)

    fun start() {
        scope.launch {
            downloadManager.completionEvents.collect { event ->
                when {
                    event.isBaseGame && !event.isDiscDownload -> scope.launch { pullFor(event.gameId) }
                    !event.isBaseGame -> scope.launch { unpacker.unpack(event.gameId, event.localPath) }
                }
            }
        }
        scope.launch {
            preferencesRepository.userPreferences
                .map { it.switchAddonsEnabled }
                .distinctUntilChanged()
                .drop(1)
                .collect { siblingGroupRepository.recomputeAll() }
        }
    }

    private suspend fun pullFor(gameId: Long) {
        if (!puller.isEnabled()) return
        val result = puller.pull(gameId)
        val title = gameDao.getById(gameId)?.title ?: return
        when (result) {
            is SwitchAddonPullResult.Queued -> notificationManager.show(
                title = NotificationText.Res(R.string.notif_switch_addons_queued_title),
                subtitle = NotificationText.Res(
                    R.string.notif_switch_addons_queued_subtitle,
                    listOf(title, result.fileCount)
                ),
                type = NotificationType.INFO,
                duration = NotificationDuration.MEDIUM,
                key = NOTICE_KEY_PREFIX + gameId
            )
            SwitchAddonPullResult.LookupFailed -> notificationManager.show(
                title = NotificationText.Res(R.string.notif_switch_addons_failed_title),
                subtitle = NotificationText.Raw(title),
                type = NotificationType.WARNING,
                duration = NotificationDuration.MEDIUM,
                key = NOTICE_KEY_PREFIX + gameId
            )
            else -> Unit
        }
    }
}
