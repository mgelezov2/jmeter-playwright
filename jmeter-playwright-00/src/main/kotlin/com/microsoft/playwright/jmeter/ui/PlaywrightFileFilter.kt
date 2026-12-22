package com.microsoft.playwright.jmeter.ui

import java.io.File
import java.util.Locale
import javax.swing.filechooser.FileFilter

class PlaywrightFileFilter : FileFilter() {
    override fun accept(f: File?): Boolean {
        if (f == null) return false
        // Directories must always be accepted: JFileChooser builds its listing from the
        // filter, so a filter that rejects directories hides every folder and makes the
        // chooser impossible to navigate.
        if (f.isDirectory) return true
        return when (f.name.lowercase(Locale.ROOT)) {
            "playwright.config.ts", "playwright.config.mts",
            "playwright.config.mjs", "playwright.config.cjs",
            "playwright.config.js" -> true
            else -> false
        }
    }

    override fun getDescription(): String = "Playwright config (playwright.config.ts/js/mjs)"
}
