// SPDX-FileCopyrightText: 2026 HASEBA Junya (7pairs)
// SPDX-License-Identifier: Apache-2.0
// Source: https://github.com/7pairs/hmc

package blue.lions.hmc

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.uikit.LocalUIViewController
import kotlin.coroutines.resume
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import platform.CoreGraphics.CGRectMake
import platform.Foundation.NSData
import platform.Foundation.NSFileManager
import platform.Foundation.NSURL
import platform.Foundation.NSUUID
import platform.Foundation.create
import platform.Foundation.temporaryDirectory
import platform.Foundation.writeToURL
import platform.UIKit.UIActivityViewController
import platform.UIKit.UIDevice
import platform.UIKit.UIUserInterfaceIdiomPad
import platform.UIKit.UIViewController
import platform.UIKit.UIModalPresentationPopover
import platform.UIKit.popoverPresentationController

@Composable
internal actual fun rememberCsvShareLauncher(): CsvShareLauncher {
    val controller = LocalUIViewController.current
    return remember(controller) { { csv, anchor -> controller.shareCsv(csv, anchor) } }
}

@OptIn(ExperimentalForeignApi::class)
private suspend fun UIViewController.shareCsv(csv: ReconciliationCsv, anchor: Rect): CsvShareResult {
    val files = NSFileManager.defaultManager
    val directory = files.temporaryDirectory.URLByAppendingPathComponent(NSUUID().UUIDString, isDirectory = true)
        ?: return CsvShareResult.FILE_FAILED
    val url = directory.URLByAppendingPathComponent(csv.name) ?: return CsvShareResult.FILE_FAILED
    val written = withContext(Dispatchers.IO) { files.writeCsv(directory, url, csv.bytes) }
    if (!written) return CsvShareResult.FILE_FAILED

    val source = viewIfLoaded
    val isPad = UIDevice.currentDevice.userInterfaceIdiom == UIUserInterfaceIdiomPad
    if (source?.window == null || presentedViewController != null || isBeingDismissed() || (isPad && anchor.isEmpty)) {
        files.removeItemAtURL(directory, error = null)
        return CsvShareResult.MENU_FAILED
    }

    val activity = UIActivityViewController(activityItems = listOf(url), applicationActivities = null)
    if (isPad) {
        activity.modalPresentationStyle = UIModalPresentationPopover
        val popover = activity.popoverPresentationController
        if (popover == null) {
            files.removeItemAtURL(directory, error = null)
            return CsvShareResult.MENU_FAILED
        }
        popover.sourceView = source
        popover.sourceRect = CGRectMake(
            anchor.left.toDouble(), anchor.top.toDouble(), anchor.width.toDouble(), anchor.height.toDouble(),
        )
    }
    activity.completionWithItemsHandler = { _, _, _, _ -> files.removeItemAtURL(directory, error = null) }
    return suspendCancellableCoroutine { continuation ->
        presentViewController(activity, animated = true) {
            if (continuation.isActive) continuation.resume(CsvShareResult.OPENED)
        }
    }
}

@OptIn(ExperimentalForeignApi::class)
private fun NSFileManager.writeCsv(directory: NSURL, url: NSURL, bytes: ByteArray): Boolean {
    if (!createDirectoryAtURL(directory, withIntermediateDirectories = false, attributes = null, error = null)) {
        return false
    }
    val data = bytes.usePinned { NSData.create(bytes = it.addressOf(0), length = bytes.size.toULong()) }
    if (data.writeToURL(url, atomically = true)) return true
    removeItemAtURL(directory, error = null)
    return false
}
