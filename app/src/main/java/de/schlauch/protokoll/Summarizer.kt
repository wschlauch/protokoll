package de.schlauch.protokoll

import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine

object Summarizer {

    private val TASK_DE = listOf(
        "muss", "müssen", "soll", "sollen", "sollte", "bis ", "frist",
        "aufgabe", "todo", "erledigen", "klären", "kümmern", "schicken",
        "senden", "vorbereiten", "termin", "nachfassen", "erinnern",
    )
    private val TASK_EN = listOf(
        "must", "should", "need to", "needs to", "will ", "deadline",
        "task", "action", "follow up", "send ", "prepare", "schedule",
        "remind", "take care", "by ",
    )

    fun withLlm(engine: Engine, transcript: String, lang: String): String {
        val de = lang == "de"
        val systemInstruction = if (de) {
            "Du bist ein Sachbearbeiter, der Gesprächsprotokolle aufbereitet. Antworte präzise in Markdown."
        } else {
            "You are an assistant that turns meeting transcripts into minutes. Answer in Markdown."
        }
        val prompt = if (de) {
            "Hier ist ein automatisches Transkript eines Gesprächs mit Sprecher-Markierungen (SP1, SP2, ...). " +
                "Erstelle:\n\n" +
                "1. **Kurzfassung** (2-3 Sätze)\n" +
                "2. **Zusammenfassung pro Sprecher**\n" +
                "3. **Aufgaben**: Liste mit Aufgabe, Verantwortlichem (Sprecher) und Frist, falls genannt. " +
                "Fehlende Informationen als \"offen\" markieren.\n\n" +
                "Transkript:\n\n$transcript"
        } else {
            "Below is an automatic transcript of a conversation with speaker markers (SP1, SP2, ...). " +
                "Produce:\n\n" +
                "1. **Short summary** (2-3 sentences)\n" +
                "2. **Summary per speaker**\n" +
                "3. **Tasks**: list with task, owner (speaker), and deadline if mentioned. " +
                "Mark missing information as \"open\".\n\n" +
                "Transcript:\n\n$transcript"
        }
        engine.createConversation(ConversationConfig(systemInstruction = Contents.of(systemInstruction))).use { conv ->
            return conv.sendMessage(prompt).toString()
        }
    }

    fun extractive(transcript: String, lang: String): String {
        val lines = transcript.lines().filter { it.isNotBlank() }
        val keywords = if (lang == "de") TASK_DE else TASK_EN
        val taskLines = lines.filter { line ->
            val l = line.lowercase()
            keywords.any { l.contains(it) }
        }
        val sb = StringBuilder()
        sb.append("## Kurzfassung (einfacher Modus, ohne KI)\n\n")
        if (lines.isEmpty()) {
            sb.append("_Kein Text vorhanden._\n")
            return sb.toString()
        }
        sb.append(lines.take(3).joinToString("\n")).append("\n\n")
        sb.append("Gespräch mit ${lines.size} Abschnitten.\n\n")
        sb.append("## Aufgaben (Heuristik)\n\n")
        if (taskLines.isEmpty()) {
            sb.append("_Keine klaren Aufgaben erkannt._\n")
        } else {
            taskLines.forEach { sb.append("- $it\n") }
        }
        return sb.toString()
    }
}
