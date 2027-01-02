package com.sahl.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneOffset

class BmeFieldNoteFormatterTest {

    private val fixedTs: Long = LocalDateTime.of(2026, 5, 14, 9, 42)
        .toInstant(ZoneOffset.UTC)
        .toEpochMilli()

    @Test
    fun formatMarkdown_producesValidObsidianYamlAndAllSections() {
        val input = BmeFieldNoteInput(
            transcript = "تم فحص الجهاز وظهرت رسالة خطأ في مضخة السوائل.",
            noteType = BmeNoteType.BREAKDOWN_FIX,
            equipment = "DiaSorin LIAISON XL",
            site = "HMC Heart Hospital",
            serialNumber = "LXL-9042",
            errorCode = "E-104",
            timestampMs = fixedTs,
            zoneId = ZoneOffset.UTC
        )
        val md = BmeFieldNoteFormatter.formatMarkdown(input)

        assertTrue(md.startsWith("---\n"))
        assertTrue(md.contains("type: breakdown-fix"))
        assertTrue(md.contains("date: 2026-05-14"))
        assertTrue(md.contains("time: \"09:42\""))
        assertTrue(md.contains("site: \"HMC Heart Hospital\""))
        assertTrue(md.contains("vendor: \"DiaSorin\""))
        assertTrue(md.contains("equipment: \"DiaSorin LIAISON XL\""))
        assertTrue(md.contains("serial_number: \"LXL-9042\""))
        assertTrue(md.contains("error_code: \"E-104\""))
        assertTrue(md.contains("status: Open"))
        assertTrue(md.contains("tags: [bme-os, voice-capture]"))

        assertTrue(md.contains("## Asset & Call Details"))
        assertTrue(md.contains("## Symptom / Voice Transcript"))
        assertTrue(md.contains("تم فحص الجهاز وظهرت رسالة خطأ في مضخة السوائل."))
        assertTrue(md.contains("## Root Cause"))
        assertTrue(md.contains("## Fix Applied & Spare Parts Used"))
        assertTrue(md.contains("## Verification & Return to Service"))
    }

    @Test
    fun buildFileName_usesTimestampEquipmentAndErrorCode() {
        val input = BmeFieldNoteInput(
            transcript = "Pump pressure low during calibration",
            noteType = BmeNoteType.BREAKDOWN_FIX,
            equipment = "Grifols Eflexis/Erytra/DG/BTM",
            errorCode = "ERR 22/A",
            timestampMs = fixedTs,
            zoneId = ZoneOffset.UTC
        )
        val name = BmeFieldNoteFormatter.buildFileName(input)
        assertEquals("2026-05-14_0942_Grifols_IH_ERR_22_A.md", name)
        assertFalse(name.contains('/'))
    }

    @Test
    fun buildFileName_fallsBackToTranscriptWordsThenDefaultSlug() {
        val withWords = BmeFieldNoteInput(
            transcript = "Routine PM check completed cleanly today",
            noteType = BmeNoteType.PM_VISIT,
            equipment = "Hologic ThinPrep",
            timestampMs = fixedTs,
            zoneId = ZoneOffset.UTC
        )
        assertEquals("2026-05-14_0942_ThinPrep_Routine_PM_check_completed.md", BmeFieldNoteFormatter.buildFileName(withWords))

        val empty = BmeFieldNoteInput(
            transcript = "   ",
            noteType = BmeNoteType.QUICK_FIELD_NOTE,
            equipment = "bioMérieux VITEK MS/MAESTRIA",
            timestampMs = fixedTs,
            zoneId = ZoneOffset.UTC
        )
        assertEquals("2026-05-14_0942_VITEK_MS_Field_Note.md", BmeFieldNoteFormatter.buildFileName(empty))
    }

    @Test
    fun escapeYaml_handlesQuotesBackslashesAndNewlines() {
        assertEquals(
            "Site \\\"A\\\" \\\\ Line 2",
            BmeFieldNoteFormatter.escapeYaml("Site \"A\" \\ Line\n2")
        )
    }

    @Test
    fun formatMarkdown_pmVisitUsesPmVisitYamlType() {
        val input = BmeFieldNoteInput(
            transcript = "Completed quarterly PM.",
            noteType = BmeNoteType.PM_VISIT,
            equipment = "Inpeco FlexLabX",
            timestampMs = fixedTs,
            zoneId = ZoneOffset.UTC
        )
        val md = BmeFieldNoteFormatter.formatMarkdown(input)
        assertTrue(md.contains("type: pm-visit"))
        assertTrue(md.contains("vendor: \"Inpeco\""))
        assertTrue(md.contains("# Inpeco FlexLabX — PM Visit (2026-05-14)"))
    }
}
