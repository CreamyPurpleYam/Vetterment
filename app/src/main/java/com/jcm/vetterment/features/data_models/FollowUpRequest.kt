package com.jcm.vetterment.features.data_models

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable

/**
 * A vet's request for the owner to bring the pet back for a recovery check
 * (table: follow_up_requests). In-app only: nothing is booked automatically.
 * pet_id, owner_id and requested_by are filled from the case by the database.
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class FollowUpRequest(
    @EncodeDefault(EncodeDefault.Mode.NEVER) val id: String? = null,
    val case_id: String,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val pet_id: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val owner_id: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val requested_by: String? = null,
    val due_date: String? = null,           // yyyy-MM-dd, "come back by"
    val message: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val status: String = STATUS_REQUESTED,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val acknowledged_at: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val created_at: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val updated_at: String? = null
) {
    val isOpen: Boolean get() = status == STATUS_REQUESTED || status == STATUS_ACKNOWLEDGED

    companion object {
        const val STATUS_REQUESTED = "REQUESTED"       // owner hasn't opened it yet
        const val STATUS_ACKNOWLEDGED = "ACKNOWLEDGED" // owner marked it as seen
        const val STATUS_CANCELLED = "CANCELLED"       // vet withdrew it
    }
}
