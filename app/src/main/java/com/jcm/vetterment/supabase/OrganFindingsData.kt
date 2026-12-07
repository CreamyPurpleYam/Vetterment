package com.jcm.vetterment.supabase

import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.rpc
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

// Organs on the 3D patient model (SQL: 20261206170000_case_organ_findings.sql).
//   organ_reference      – one shared description per organ, edited by any active vet/head vet.
//   case_organ_findings  – per case and organ part: highlighted + optional case note,
//                          edited only by the vet who claimed the case.
// Until that SQL is applied, reads throw OrganTablesMissingException so the
// viewer can fall back to the built-in descriptions and say why notes are unavailable.

internal const val ORGAN_NOTE_LIMIT = 1000
internal const val ORGAN_DESCRIPTION_LIMIT = 2000

@Serializable
internal data class OrganReference(
    val organ_key: String,
    val display_name: String,
    val description: String,
    val updated_at: String? = null
)

@Serializable
internal data class CaseOrganFinding(
    val case_id: String,
    val organ_key: String,
    val highlighted: Boolean = false,
    val notes: String? = null,
    val updated_at: String? = null
)

/** The organ tables or functions have not been created on the server yet. */
internal class OrganTablesMissingException : Exception("Organ tables are not set up yet.")

internal object OrganFindingsData {
    suspend fun references(): List<OrganReference> = guard {
        SupabaseClient.client.from("organ_reference").select().decodeList<OrganReference>()
    }

    suspend fun findings(caseId: String): List<CaseOrganFinding> = guard {
        SupabaseClient.client.from("case_organ_findings").select {
            filter { eq("case_id", caseId) }
        }.decodeList<CaseOrganFinding>()
    }

    /** Claiming vet only (checked by the server). */
    suspend fun saveFinding(caseId: String, organKey: String, highlighted: Boolean, notes: String?) {
        guard {
            SupabaseClient.client.postgrest.rpc(
                "save_case_organ_finding",
                buildJsonObject {
                    put("p_case_id", caseId)
                    put("p_organ_key", organKey)
                    put("p_highlighted", highlighted)
                    put("p_notes", notes?.trim()?.takeIf { it.isNotEmpty() })
                }
            ).decodeAs<String>()
        }
    }

    /** Any active vet or head vet (checked by the server). */
    suspend fun saveReference(organKey: String, description: String) {
        val saved = guard {
            SupabaseClient.client.postgrest.rpc(
                "save_organ_reference",
                buildJsonObject {
                    put("p_organ_key", organKey)
                    put("p_description", description.trim())
                }
            ).decodeAs<String>()
        }
        check(saved == organKey)
    }

    private inline fun <T> guard(block: () -> T): T =
        try {
            block()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            if (isMissing(e)) throw OrganTablesMissingException()
            throw e
        }

    /** PGRST205 / 42P01: table missing; PGRST202 / 42883: function missing. */
    private fun isMissing(e: Exception): Boolean {
        val message = e.message.orEmpty()
        return message.contains("PGRST205") || message.contains("PGRST202") ||
            message.contains("42P01") || message.contains("42883") ||
            message.contains("Could not find the table", ignoreCase = true) ||
            message.contains("Could not find the function", ignoreCase = true) ||
            (message.contains("relation", ignoreCase = true) && message.contains("does not exist", ignoreCase = true))
    }
}
