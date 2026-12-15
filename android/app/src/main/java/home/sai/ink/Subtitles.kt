package home.sai.ink

import java.io.File

/**
 * Sidecar subtitles for a note video (Notewise e3.f.D): WebVTT or SRT saved next to the clip as `<video>.sub`
 * (one name for both formats so the overlay needn't know which) and drawn by VideoOverlay. Embedded subtitle
 * tracks aren't decoded — that needs Media3/ExoPlayer; the note player is a plain VideoView.
 */
object Subtitles {
    class Cue(val start: Long, val end: Long, val text: String)

    fun sidecar(videoPath: String) = File("$videoPath.sub")

    private val TIME = Regex("""(?:(\d+):)?(\d{1,2}):(\d{2})[.,](\d{1,3})""")
    private fun ms(m: MatchResult): Long {
        val (h, mi, s, f) = m.destructured
        return (h.ifEmpty { "0" }.toLong() * 3600 + mi.toLong() * 60 + s.toLong()) * 1000 + f.padEnd(3, '0').toLong()
    }

    /** Both formats share `start --> end` lines followed by text up to a blank line; cue ids / headers / NOTE blocks fall out. */
    fun parse(text: String): List<Cue> {
        val out = ArrayList<Cue>()
        for (block in text.replace("\r", "").removePrefix("﻿").split(Regex("\n{2,}"))) {
            val lines = block.lines()
            val i = lines.indexOfFirst { "-->" in it }; if (i < 0) continue
            val t = TIME.findAll(lines[i]).toList(); if (t.size < 2) continue
            val body = lines.drop(i + 1).joinToString("\n") { it.replace(Regex("<[^>]+>"), "") }.trim()
            if (body.isNotEmpty()) out += Cue(ms(t[0]), ms(t[1]), body)
        }
        return out.sortedBy { it.start }
    }

    fun load(videoPath: String): List<Cue> = runCatching { sidecar(videoPath).takeIf { it.exists() }?.readText()?.let(::parse) }.getOrNull() ?: emptyList()

    /** Writes the sidecar only if [text] holds at least one cue. */
    fun save(videoPath: String, text: String): Boolean {
        if (parse(text).isEmpty()) return false
        sidecar(videoPath).writeText(text); return true
    }

    fun at(cues: List<Cue>, pos: Long) = cues.firstOrNull { pos >= it.start && pos < it.end }?.text
}
