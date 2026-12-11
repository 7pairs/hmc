// SPDX-FileCopyrightText: 2026 HASEBA Junya (7pairs)
// SPDX-License-Identifier: Apache-2.0
// Source: https://github.com/7pairs/hmc

package blue.lions.hmc

import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PlatformImeOptions
import platform.UIKit.UIKeyboardTypeNumbersAndPunctuation

@OptIn(ExperimentalComposeUiApi::class)
internal actual val scoreKeyboardOptions = KeyboardOptions(
    keyboardType = KeyboardType.NumberSigned,
    platformImeOptions = PlatformImeOptions {
        keyboardType(UIKeyboardTypeNumbersAndPunctuation)
    },
)
