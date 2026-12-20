package ru.evilraider.upreinst.util

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

object AppLog {
    private const val MAX_LINES = 300
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)
    private val lines = CopyOnWriteArrayList<String>()

    fun log(tag: String, message: String) {
        val line = "${fmt.format(Date())} [$tag] $message"
        lines.add(line)
        while (lines.size > MAX_LINES) {
            lines.removeAt(0)
        }
        android.util.Log.i("UpReInst/$tag", message)
    }

    fun dump(): String = lines.joinToString("\n")

    fun clear() {
        lines.clear()
    }
}
