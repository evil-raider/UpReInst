package ru.evilraider.upreinst.util

import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.CopyOnWriteArrayList

object AppLog {
    private const val MAX_LINES = 300
    private val fmt: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss")
    private val lines = CopyOnWriteArrayList<String>()

    fun log(tag: String, message: String) {
        val line = "${LocalTime.now().format(fmt)} [$tag] $message"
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
