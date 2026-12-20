// SPDX-FileCopyrightText: 2026 HASEBA Junya (7pairs)
// SPDX-License-Identifier: Apache-2.0
// Source: https://github.com/7pairs/hmc

package blue.lions.hmc

import android.content.Context
import androidx.room.Room

fun createAndroidContainer(context: Context): AppContainer {
    val preferences = context.applicationContext.getSharedPreferences("hmc", Context.MODE_PRIVATE)
    return AppContainer(
        openAndroidChronicle(context.getDatabasePath(CHRONICLE_FILENAME).absolutePath, context),
        HistoryDisplayStorage(
            read = { preferences.getString(HISTORY_PLAYER_DISPLAY_KEY, null) },
            write = { preferences.edit().putString(HISTORY_PLAYER_DISPLAY_KEY, it).apply() },
        ),
        CsvOrderStorage(
            read = { id -> preferences.getString(CSV_ORDER_KEY_PREFIX + id, null)?.split('\n').orEmpty() },
            write = { id, order ->
                preferences.edit().putString(CSV_ORDER_KEY_PREFIX + id, order.joinToString("\n")).apply()
            },
        ),
    )
}

internal fun openAndroidChronicle(path: String, context: Context): ChronicleDatabase =
    openChronicle(Room.databaseBuilder<ChronicleDatabase>(context.applicationContext, path))
