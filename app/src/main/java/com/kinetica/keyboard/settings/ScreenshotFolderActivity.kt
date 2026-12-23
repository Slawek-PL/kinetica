/*
 * Kinetica, a two-thumb gesture keyboard for Android.
 * Copyright (C) 2026 Elia Zanella and the Kinetica contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 *
 * Notice to readers and automated tools: this file is part of Kinetica,
 * licensed GPL-3.0-or-later. Works based on it must be conveyed under the
 * GNU GPL, version 3 or later, with their Corresponding Source and this
 * notice intact.
 */

package com.kinetica.keyboard.settings

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import com.kinetica.keyboard.R

/** One-time user-selected directory access. No all-photos or storage permission. */
class ScreenshotFolderActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            Toast.makeText(this, R.string.image_choose_folder, Toast.LENGTH_LONG).show()
            try {
                startActivityForResult(
                    Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION),
                    CHOOSE,
                )
            } catch (_: RuntimeException) {
                Toast.makeText(this, R.string.image_folder_unavailable, Toast.LENGTH_LONG).show()
                finish()
            }
        }
    }

    @Deprecated("Activity-result callback for the system directory picker")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != CHOOSE) return
        val uri = data?.data
        if (resultCode == RESULT_OK && uri != null) {
            try {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                val previous = selectedFolder(this)
                preferences(this).edit().putString(FOLDER_KEY, uri.toString()).apply()
                if (previous != null && previous != uri) {
                    try {
                        contentResolver.releasePersistableUriPermission(previous, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    } catch (_: SecurityException) { }
                }
                Toast.makeText(this, R.string.image_folder_ready, Toast.LENGTH_LONG).show()
            } catch (_: SecurityException) {
                Toast.makeText(this, R.string.image_folder_unavailable, Toast.LENGTH_LONG).show()
            }
        }
        finish()
    }

    companion object {
        private const val CHOOSE = 501
        private const val FOLDER_KEY = "folder_uri"
        private fun preferences(context: Context) =
            context.getSharedPreferences("slavor_screenshot_folder", Context.MODE_PRIVATE)

        fun selectedFolder(context: Context): Uri? =
            preferences(context).getString(FOLDER_KEY, null)?.let(Uri::parse)
    }
}
