package com.jcm.vetterment.supabase

import com.jcm.vetterment.features.data_models.Profile
import com.jcm.vetterment.features.data_models.Roles
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.rpc

object GetProfileData {
    suspend fun getCurrentProfile(): Profile? {
        val user = SupabaseClient.client.auth.currentUserOrNull() ?: return null
        return try {
            SupabaseClient.client
                .from("profiles")
                .select { filter { eq("id", user.id) } }
                .decodeSingle<Profile>()
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    suspend fun getCurrentRole(): String? {
        return getCurrentProfile()?.takeIf { it.deactivated_at == null }?.role
    }

    suspend fun searchOwners(searchText: String): List<Profile> {
        val normalizedSearch = searchText.trim()
        if (normalizedSearch.isBlank()) return emptyList()
        return try {
            SupabaseClient.client
                .from("profiles")
                .select {
                    filter {
                        eq("role", "pet_owner")
                        or {
                            ilike("full_name", "%$normalizedSearch%")
                            ilike("email", "%$normalizedSearch%")
                        }
                    }
                    range(from = 0, to = 19)
                }
                .decodeList<Profile>()
        } catch (e: Exception) {
            e.printStackTrace()
            emptyList()
        }
    }

    suspend fun getProfileById(profileId: String): Profile? {
        if (profileId.isBlank()) return null
        return try {
            SupabaseClient.client
                .from("profiles")
                .select { filter { eq("id", profileId) } }
                .decodeSingle<Profile>()
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    suspend fun getProfilesByIds(profileIds: List<String>, reportFailure: Boolean = false): Map<String, Profile> {
        if (profileIds.isEmpty()) return emptyMap()
        return try {
            val profiles = SupabaseClient.client
                .from("profiles")
                .select { filter { isIn("id", profileIds) } }
                .decodeList<Profile>()
            profiles.mapNotNull { p -> p.id?.let { id -> id to p } }.toMap()
        } catch (e: Exception) {
            if (reportFailure) throw e
            e.printStackTrace()
            emptyMap()
        }
    }

    // ─── Employee roster and account management ───────────────────────────

    suspend fun getAllStaff(reportFailure: Boolean = false): List<Profile> {
        return try {
            SupabaseClient.client
                .from("profiles")
                .select {
                    filter {
                        isIn(
                            "role",
                            Roles.STAFF_ROLES + Roles.LEGACY_STAFF_ROLES
                        )
                    }
                }
                .decodeList<Profile>()
        } catch (e: Exception) {
            if (reportFailure) throw e
            e.printStackTrace()
            emptyList()
        }
    }

    /**
     * Creates a staff account without affecting the current session.
     * Calls the `create_staff_account` Supabase DB function (SECURITY DEFINER).
     * Returns the new profile UUID.
     */
    suspend fun createStaffAccount(
        fullName: String,
        email: String,
        password: String,
        role: String
    ): String {
        val normalizedRole = role.trim().lowercase()
        require(normalizedRole in Roles.CREATABLE_STAFF_ROLES) { "Invalid role" }

        val normalizedEmail = email.trim().lowercase()
        val normalizedName = fullName.trim()

        require(normalizedName.isNotBlank()) { "Full name is required" }
        require(normalizedEmail.isNotBlank()) { "Email is required" }
        require(password.length >= 8) { "Password must be at least 8 characters" }

        return SupabaseClient.client
            .postgrest
            .rpc(
                "create_staff_account",
                mapOf(
                    "p_email" to normalizedEmail,
                    "p_password" to password,
                    "p_full_name" to normalizedName,
                    "p_role" to normalizedRole
                )
            )
            .decodeAs<String>()
    }

    suspend fun updateStaffProfile(
        profileId: String,
        fullName: String?,
        role: String?
    ): Result<Boolean> = runCatching {
        SupabaseClient.client.postgrest.rpc(
            "edit_staff_account",
            mapOf(
                "p_id" to profileId,
                "p_full_name" to requireNotNull(fullName),
                "p_role" to requireNotNull(role)
            )
        ).decodeAs<Boolean>()
    }

    suspend fun deactivateStaffProfile(profileId: String): Boolean =
        SupabaseClient.client.postgrest.rpc(
            "deactivate_staff_account",
            mapOf("p_id" to profileId)
        ).decodeAs<Boolean>()
}
