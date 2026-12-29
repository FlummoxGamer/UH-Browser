package app.harvester.companion.data.downloads.middleware

import android.app.DownloadManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.core.content.ContextCompat
import app.harvester.companion.UHApp
import app.harvester.companion.UHLog
import app.harvester.companion.core.downloads.DownloadLocationResolver
import app.harvester.companion.core.downloads.UhDownloadFileRouter
import app.harvester.companion.core.downloads.UhDownloadService
import app.harvester.companion.core.downloads.UhMediaProbeCacheAndCheckpoints
import app.harvester.companion.data.downloads.UhDownloadUIAction
import app.harvester.companion.data.downloads.UhDownloadUIState
import app.harvester.companion.data.downloads.UhFileItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import mozilla.components.feature.downloads.AbstractFetchDownloadService
import mozilla.components.feature.downloads.DownloadsUseCases
import mozilla.components.lib.state.Middleware
import mozilla.components.lib.state.Store
import mozilla.components.support.utils.DefaultDownloadFileUtils
import mozilla.components.support.utils.DownloadFileUtils

// --- Section: UhDownloadDeleteMiddleware ---

enum class UhDeleteDownloadBehavior {
    ASK_WHEN_DELETING,
    DELETE_FROM_DEVICE,
    DELETE_FROM_HISTORY
}

class UhDownloadDeleteMiddleware(
    private val undoDelay: Long = 5000L,
    private val removeDownloadUseCase: DownloadsUseCases.RemoveDownloadUseCase,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Main,
    private val deleteBehaviorProvider: () -> UhDeleteDownloadBehavior,
) : Middleware<UhDownloadUIState, UhDownloadUIAction> {
    private val pendingOperations = ArrayList<DeleteOperation>()
    private val coroutineScope = CoroutineScope(dispatcher)

    override fun invoke(
        store: Store<UhDownloadUIState, UhDownloadUIAction>,
        next: (UhDownloadUIAction) -> Unit,
        action: UhDownloadUIAction,
    ) {
        next(action)
        when (action) {
            is UhDownloadUIAction.RequestDeleteMultiple -> handleMultiOrCompletedDeleteRequest(store, action.items)
            is UhDownloadUIAction.RequestDelete -> {
                when (action.item.status) {
                    is UhFileItem.Status.Completed -> handleMultiOrCompletedDeleteRequest(store, setOf(action.item))
                    else -> {
                        if (action.isSwipe) {
                            store.dispatch(UhDownloadUIAction.AddPendingDeletionSet(setOf(action.item), removeFromDisk = true))
                        } else {
                            removeDownload(store, action.item.id, removeFromDisk = true)
                        }
                    }
                }
            }
            is UhDownloadUIAction.ConfirmMultiSelectDelete -> {
                val removeFromDisk = action.removeFromDisk ?: (deleteBehaviorProvider() != UhDeleteDownloadBehavior.DELETE_FROM_HISTORY)
                store.dispatch(UhDownloadUIAction.AddPendingDeletionSet(removeFromDisk = removeFromDisk, items = action.items))
            }
            is UhDownloadUIAction.AddPendingDeletionSet -> startDelayedRemoval(store, action.items, action.removeFromDisk, undoDelay)
            is UhDownloadUIAction.UndoPendingDeletion -> {
                pendingOperations.lastOrNull()?.cancel()
            }
            else -> {}
        }
    }

    private fun handleMultiOrCompletedDeleteRequest(
        store: Store<UhDownloadUIState, UhDownloadUIAction>,
        items: Set<UhFileItem>,
    ) {
        val deleteBehavior = deleteBehaviorProvider()
        if (deleteBehavior == UhDeleteDownloadBehavior.ASK_WHEN_DELETING) {
            if (items.size > 1) {
                store.dispatch(UhDownloadUIAction.ShowMultiSelectDeleteDialog(items))
            } else {
                store.dispatch(UhDownloadUIAction.ShowDeleteDialog(items))
            }
        } else {
            if (items.size > 1) {
                store.dispatch(UhDownloadUIAction.ShowMultiSelectDeleteDialog(items))
            } else {
                val removeFromDisk = deleteBehavior == UhDeleteDownloadBehavior.DELETE_FROM_DEVICE
                store.dispatch(UhDownloadUIAction.AddPendingDeletionSet(removeFromDisk = removeFromDisk, items = items))
            }
        }
    }

    private fun startDelayedRemoval(
        store: Store<UhDownloadUIState, UhDownloadUIAction>,
        items: Set<UhFileItem>,
        removeFromDisk: Boolean,
        delayMs: Long,
    ) {
        val itemIds = items.map { it.id }.toSet()
        lateinit var operation: DeleteOperation
        val job = coroutineScope.launch {
            try {
                delay(delayMs)
                itemIds.forEach { removeDownload(store, it, removeFromDisk) }
                store.dispatch(UhDownloadUIAction.FileItemDeletedSuccessfully)
            } catch (_: CancellationException) {
                store.dispatch(UhDownloadUIAction.UndoPendingDeletionSet(itemIds))
            } finally {
                pendingOperations.remove(operation)
            }
        }
        operation = DeleteOperation(job, itemIds)
        pendingOperations.add(operation)
    }

    private fun removeDownload(
        store: Store<UhDownloadUIState, UhDownloadUIAction>,
        id: String,
        removeFromDisk: Boolean,
    ) {
        store.dispatch(UhDownloadUIAction.CancelDownload(id))
        removeDownloadUseCase(id, removeFromDisk)
    }

    private class DeleteOperation(
        private val deleteJob: Job,
        val items: Set<String>,
    ) {
        fun cancel() {
            deleteJob.cancel(CancellationException("Undo deletion"))
        }
    }
}

// --- Section: UhDownloadNavigationMiddleware ---

class UhDownloadNavigationMiddleware(
    private val onNavigateBack: () -> Unit,
    private val onOpenSettings: () -> Unit,
) : Middleware<UhDownloadUIState, UhDownloadUIAction> {

    override fun invoke(
        store: Store<UhDownloadUIState, UhDownloadUIAction>,
        next: (UhDownloadUIAction) -> Unit,
        action: UhDownloadUIAction,
    ) {
        next(action)
        when (action) {
            is UhDownloadUIAction.NavigationIconClicked -> onNavigateBack()
            is UhDownloadUIAction.SettingsIconClicked -> onOpenSettings()
            else -> {}
        }
    }
}

// --- Section: UhDownloadUIShareMiddleware ---

class UhDownloadUIShareMiddleware(
    private val applicationContext: Context,
    private val downloadFileUtils: DownloadFileUtils = DefaultDownloadFileUtils(applicationContext) {
        DownloadLocationResolver.resolveTargetDirectory(applicationContext)
    },
) : Middleware<UhDownloadUIState, UhDownloadUIAction> {

    override fun invoke(
        store: Store<UhDownloadUIState, UhDownloadUIAction>,
        next: (UhDownloadUIAction) -> Unit,
        action: UhDownloadUIAction,
    ) {
        next(action)
        when (action) {
            is UhDownloadUIAction.ShareUrlClicked -> {
                val realUrl = UhMediaProbeCacheAndCheckpoints.resolveRealSourceUrl(action.url, action.referrerUrl)
                if (realUrl.isBlank()) {
                    Toast.makeText(applicationContext, "Source link unavailable for this download", Toast.LENGTH_SHORT).show()
                } else {
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, realUrl)
                    }
                    applicationContext.startActivity(
                        Intent.createChooser(intent, "Share link").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }
            }
            is UhDownloadUIAction.CopyUrlClicked -> {
                val realUrl = UhMediaProbeCacheAndCheckpoints.resolveRealSourceUrl(action.url, action.referrerUrl)
                if (realUrl.isBlank()) {
                    Toast.makeText(applicationContext, "Source link unavailable for this download", Toast.LENGTH_SHORT).show()
                } else {
                    val cm = applicationContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    cm?.setPrimaryClip(ClipData.newPlainText("Download link", realUrl))
                    Toast.makeText(applicationContext, "Link copied", Toast.LENGTH_SHORT).show()
                }
            }
            is UhDownloadUIAction.OpenWithClicked -> {
                val fileName = action.item.fileName.orEmpty()
                val uri = UhDownloadFileRouter.resolveUri(
                    context = applicationContext,
                    directoryPath = action.item.directoryPath,
                    fileName = fileName,
                )
                if (uri == null) {
                    Toast.makeText(applicationContext, "Downloaded file unavailable", Toast.LENGTH_SHORT).show()
                } else {
                    val mime = UhDownloadFileRouter.resolveMimeType(fileName, action.item.contentType)
                    val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, mime)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    runCatching {
                        applicationContext.startActivity(
                            Intent.createChooser(viewIntent, fileName.ifBlank { "Open with" })
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }.onFailure { t ->
                        UHLog.throwable("download_warn", "Open with chooser failed for $fileName", t)
                        Toast.makeText(applicationContext, "No app found to open this file", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            is UhDownloadUIAction.ShareFileClicked -> {
                val uri = if (action.directoryPath.startsWith("content://")) {
                    DownloadLocationResolver.findSafFileUri(applicationContext, action.directoryPath, action.fileName)
                } else {
                    downloadFileUtils.findShareableDownloadFileUri(
                        fileName = action.fileName,
                        directoryPath = action.directoryPath,
                    )
                } ?: action.fileName?.takeIf { it.isNotBlank() }?.let {
                    UhDownloadFileRouter.resolveUri(applicationContext, action.directoryPath, it)
                }
                if (uri == null) {
                    UHLog.w("download_warn", "Cannot share download file; URI not found for ${action.fileName}")
                    Toast.makeText(applicationContext, "Downloaded file unavailable", Toast.LENGTH_SHORT).show()
                } else {
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = action.contentType ?: "*/*"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    applicationContext.startActivity(Intent.createChooser(intent, "Share File").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }
            else -> {}
        }
    }
}

// --- Section: UhDownloadsServiceCommunicationMiddleware ---

class UhDownloadsServiceCommunicationMiddleware(private val context: Context) : Middleware<UhDownloadUIState, UhDownloadUIAction> {

    override fun invoke(
        store: Store<UhDownloadUIState, UhDownloadUIAction>,
        next: (UhDownloadUIAction) -> Unit,
        action: UhDownloadUIAction,
    ) {
        next(action)
        val components = (context.applicationContext as? UHApp)?.components
        when (action) {
            is UhDownloadUIAction.PauseDownload -> {
                components?.clearWaitingForNetwork(action.downloadId)
                startServiceAction(action.downloadId, AbstractFetchDownloadService.ACTION_PAUSE, foreground = false)
            }
            is UhDownloadUIAction.ResumeDownload -> {
                components?.clearWaitingForNetwork(action.downloadId)
                startServiceAction(action.downloadId, AbstractFetchDownloadService.ACTION_RESUME, foreground = true)
            }
            is UhDownloadUIAction.CancelDownload -> {
                components?.clearWaitingForNetwork(action.downloadId)
                startServiceAction(action.downloadId, AbstractFetchDownloadService.ACTION_CANCEL, foreground = false)
            }
            is UhDownloadUIAction.RetryDownload -> {
                components?.clearWaitingForNetwork(action.downloadId)
                startServiceAction(action.downloadId, AbstractFetchDownloadService.ACTION_TRY_AGAIN, foreground = true)
            }
            else -> {}
        }
    }

    private fun startServiceAction(downloadId: String, action: String, foreground: Boolean) {
        val intent = Intent(context, UhDownloadService::class.java).apply {
            this.action = action
            putExtra("downloadId", downloadId)
            putExtra(DownloadManager.EXTRA_DOWNLOAD_ID, downloadId)
            putExtra("INTENT_EXTRA_DOWNLOAD_ID", downloadId)
        }
        try {
            if (foreground) {
                ContextCompat.startForegroundService(context, intent)
            } else {
                context.startService(intent)
            }
        } catch (_: Exception) {
            // Never escalate non-foreground control actions (PAUSE/CANCEL) into startForegroundService,
            // because those branches stop rather than promote to foreground and would trigger RemoteServiceException.
        }
    }
}
