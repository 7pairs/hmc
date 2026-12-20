// SPDX-FileCopyrightText: 2026 HASEBA Junya (7pairs)
// SPDX-License-Identifier: Apache-2.0
// Source: https://github.com/7pairs/hmc

package blue.lions.hmc

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val CSV_SHARE_DIRECTORY = "reconciliation-csv"
private const val CSV_SHARE_RETENTION_MILLIS = 24 * 60 * 60 * 1000L

class CsvFileProvider : FileProvider()

@Composable
internal actual fun rememberCsvShareLauncher(): CsvShareLauncher {
    val context = LocalContext.current
    return remember(context) { { csv, _ -> context.shareCsv(csv) } }
}

private suspend fun Context.shareCsv(csv: ReconciliationCsv): CsvShareResult {
    val directory = File(File(cacheDir, CSV_SHARE_DIRECTORY), UUID.randomUUID().toString())
    val file = File(directory, csv.name)
    try {
        withContext(Dispatchers.IO) {
            val cutoff = System.currentTimeMillis() - CSV_SHARE_RETENTION_MILLIS
            directory.parentFile?.listFiles()?.filter { it.lastModified() < cutoff }?.forEach { it.deleteRecursively() }
            if (!directory.mkdirs()) throw IOException("Could not create CSV share directory")
            file.writeBytes(csv.bytes)
        }
    } catch (_: IOException) {
        directory.deleteRecursively()
        return CsvShareResult.FILE_FAILED
    } catch (_: SecurityException) {
        return CsvShareResult.FILE_FAILED
    }

    return try {
        val uri = FileProvider.getUriForFile(this, "$packageName.csv-export", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/csv"
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newUri(contentResolver, csv.name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(intent, null))
        CsvShareResult.OPENED
    } catch (_: RuntimeException) {
        directory.deleteRecursively()
        CsvShareResult.MENU_FAILED
    }
}
