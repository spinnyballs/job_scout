package com.jobscout.android.data

import android.content.Context
import com.jobscout.android.domain.AboutMe
import java.io.File

/** The person's About me notes: one plain text file in the app's private storage. */
class AboutMeStore(context: Context) {
    private val file = File(context.applicationContext.filesDir, "about_me.md")

    fun load(): String = runCatching { if (file.exists()) file.readText() else "" }.getOrDefault("")

    /** Saves [text] and returns what was stored. */
    fun save(text: String): String {
        val stored = text.trim().take(AboutMe.MAX_CHARS)
        val tmp = File(file.path + ".tmp")
        tmp.writeText(stored)
        check(tmp.renameTo(file)) { "could not save About me" }
        return stored
    }
}
