package com.sahl.voice

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

enum class BmeNoteType(
    val yamlType: String,
    val defaultSlug: String,
    val headingLabel: String
) {
    BREAKDOWN_FIX("breakdown-fix", "Breakdown_Fix", "Breakdown Fix"),
    PM_VISIT("pm-visit", "PM_Visit", "PM Visit"),
    QUICK_FIELD_NOTE("quick-field-note", "Field_Note", "Quick Field Note");

    companion object {
        fun fromStored(value: String?): BmeNoteType =
            entries.firstOrNull { it.name == value || it.yamlType == value } ?: BREAKDOWN_FIX
    }
}

data class BmeAnalyzer(
    val displayName: String,
    val vendor: String,
    val shortName: String
)

object BmeAnalyzers {
    val all: List<BmeAnalyzer> = listOf(
        BmeAnalyzer("DiaSorin LIAISON XL", "DiaSorin", "LIAISON_XL"),
        BmeAnalyzer("Grifols Panther", "Grifols", "Panther"),
        BmeAnalyzer("Grifols Eflexis/Erytra/DG/BTM", "Grifols", "Grifols_IH"),
        BmeAnalyzer("bioMérieux VITEK MS/MAESTRIA", "bioMérieux", "VITEK_MS"),
        BmeAnalyzer("Hologic ThinPrep", "Hologic", "ThinPrep"),
        BmeAnalyzer("Inpeco FlexLabX", "Inpeco", "FlexLabX"),
        BmeAnalyzer("Other", "", "Other")
    )

    fun find(displayName: String?): BmeAnalyzer =
        all.firstOrNull { it.displayName.equals(displayName?.trim(), ignoreCase = true) } ?: all.first()
}

data class BmeFieldNoteInput(
    val transcript: String,
    val noteType: BmeNoteType = BmeNoteType.BREAKDOWN_FIX,
    val equipment: String = BmeAnalyzers.all.first().displayName,
    val vendor: String = BmeAnalyzers.find(equipment).vendor,
    val site: String = "",
    val serialNumber: String = "",
    val errorCode: String = "",
    val timestampMs: Long = System.currentTimeMillis(),
    val zoneId: ZoneId = ZoneId.systemDefault()
)

/**
 * Pure Kotlin formatter producing Obsidian_Work YAML + Markdown field notes
 * and sanitized filenames for Biomedical Field Service Engineers (ASTE Qatar).
 */
object BmeFieldNoteFormatter {
    private val DATE_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.US)
    private val TIME_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.US)
    private val FILE_STAMP_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd_HHmm", Locale.US)

    fun formatMarkdown(input: BmeFieldNoteInput): String {
        val zdt = Instant.ofEpochMilli(input.timestampMs).atZone(input.zoneId)
        val dateStr = DATE_FMT.format(zdt)
        val timeStr = TIME_FMT.format(zdt)
        val equipment = input.equipment.trim().ifBlank { "Other" }
        val resolvedVendor = input.vendor.trim().ifBlank { BmeAnalyzers.find(equipment).vendor }
        val site = input.site.trim()
        val serial = input.serialNumber.trim()
        val errorCode = input.errorCode.trim()
        val transcript = input.transcript.trim()

        return buildString {
            appendLine("---")
            appendLine("type: ${input.noteType.yamlType}")
            appendLine("date: $dateStr")
            appendLine("time: \"${escapeYaml(timeStr)}\"")
            appendLine("site: \"${escapeYaml(site)}\"")
            appendLine("vendor: \"${escapeYaml(resolvedVendor)}\"")
            appendLine("equipment: \"${escapeYaml(equipment)}\"")
            appendLine("serial_number: \"${escapeYaml(serial)}\"")
            appendLine("error_code: \"${escapeYaml(errorCode)}\"")
            appendLine("status: Open")
            appendLine("tags: [bme-os, voice-capture]")
            appendLine("---")
            appendLine()
            appendLine("# $equipment — ${input.noteType.headingLabel} ($dateStr)")
            appendLine()
            appendLine("## Asset & Call Details")
            appendLine("- **Site / Hospital:** ${site.ifBlank { "—" }}")
            appendLine("- **Vendor:** ${resolvedVendor.ifBlank { "—" }}")
            appendLine("- **Equipment / Analyzer:** $equipment")
            appendLine("- **Serial #:** ${serial.ifBlank { "—" }}")
            appendLine("- **Error Code(s):** ${errorCode.ifBlank { "—" }}")
            appendLine("- **Captured:** $dateStr $timeStr")
            appendLine()
            appendLine("## Symptom / Voice Transcript")
            appendLine(transcript.ifBlank { "_No transcript text._" })
            appendLine()
            appendLine("## Root Cause")
            appendLine("- ")
            appendLine()
            appendLine("## Fix Applied & Spare Parts Used")
            appendLine("- ")
            appendLine()
            appendLine("## Verification & Return to Service")
            appendLine("- [ ] Functional / QC check passed")
            appendLine("- [ ] System returned to service")
            appendLine("- [ ] Handover completed with lab staff")
        }
    }

    fun buildFileName(input: BmeFieldNoteInput): String {
        val zdt = Instant.ofEpochMilli(input.timestampMs).atZone(input.zoneId)
        val stamp = FILE_STAMP_FMT.format(zdt)
        val analyzer = BmeAnalyzers.find(input.equipment)
        val equipPart = if (analyzer.displayName.equals(input.equipment.trim(), ignoreCase = true)) {
            analyzer.shortName
        } else {
            sanitizeToken(input.equipment, maxLen = 28).ifBlank { "Equipment" }
        }
        val slug = buildSlug(input)
        return "${stamp}_${equipPart}_${slug}.md"
    }

    private fun buildSlug(input: BmeFieldNoteInput): String {
        val errorSlug = sanitizeToken(input.errorCode, maxLen = 16)
        if (errorSlug.isNotBlank()) return errorSlug

        val words = input.transcript
            .trim()
            .replace(Regex("""[^\p{L}\p{N}\s-]"""), " ")
            .split(Regex("""\s+"""))
            .filter { it.isNotBlank() }
            .take(4)
            .joinToString("_")
        val transcriptSlug = sanitizeToken(words, maxLen = 32)
        return transcriptSlug.ifBlank { input.noteType.defaultSlug }
    }

    internal fun sanitizeToken(raw: String, maxLen: Int): String {
        return raw.trim()
            .replace(Regex("""[\\/:*?"<>|,\s]+"""), "_")
            .replace(Regex("""[^\p{L}\p{N}_-]"""), "")
            .replace(Regex("""_+"""), "_")
            .trim('_', '-')
            .take(maxLen)
            .trimEnd('_', '-')
    }

    internal fun escapeYaml(raw: String): String {
        return raw
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\r", " ")
            .replace("\n", " ")
    }
}
