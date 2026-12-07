package com.jcm.vetterment.features.branchmanager

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.currentBackStackEntryAsState
import com.jcm.vetterment.features.auth.formatName
import com.jcm.vetterment.features.data_models.Profile
import com.jcm.vetterment.features.data_models.Roles
import com.jcm.vetterment.navigation.AdminRoutes
import com.jcm.vetterment.navigation.HeadVetRoutes
import com.jcm.vetterment.features.components.*
import androidx.compose.runtime.saveable.rememberSaveable
import com.jcm.vetterment.supabase.GetProfileData
import kotlinx.coroutines.launch

// ─── Logic layer ──────────────────────────────────────────────────────────────

@Composable
fun StaffListScreen(navController: NavController, admin: Boolean = false, initialStatus: String = "All accounts") {
    var staff by remember { mutableStateOf<List<Profile>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    var errorMessage by remember { mutableStateOf("") }
    var currentUserId by remember { mutableStateOf<String?>(null) }

    // Edit dialog state
    var showEditDialog by remember { mutableStateOf(false) }
    var editingProfile by remember { mutableStateOf<Profile?>(null) }
    var editFullName by remember { mutableStateOf("") }
    var editRole by remember { mutableStateOf("") }
    var isEditing by remember { mutableStateOf(false) }
    var editError by remember { mutableStateOf("") }

    // Deactivate dialog state
    var showDeactivateDialog by remember { mutableStateOf(false) }
    var deactivatingProfile by remember { mutableStateOf<Profile?>(null) }
    var isDeactivating by remember { mutableStateOf(false) }
    var deactivateError by remember { mutableStateOf("") }

    val scope = rememberCoroutineScope()

    fun refreshStaff() {
        scope.launch {
            isLoading = true
            errorMessage = ""
            try {
                staff = GetProfileData.getAllStaff(reportFailure = true)
            } catch (e: Exception) {
                e.printStackTrace()
                errorMessage = "Unable to load employees."
            } finally {
                isLoading = false
            }
        }
    }

    val entry by navController.currentBackStackEntryAsState()
    LaunchedEffect(entry) {
        if (entry?.savedStateHandle?.remove<Boolean>("staffCreated") == true) refreshStaff()
    }

    // Load current user ID once
    LaunchedEffect(Unit) {
        val profile = GetProfileData.getCurrentProfile()
        currentUserId = profile?.id
        refreshStaff()
    }

    // Edit staff
    LaunchedEffect(isEditing) {
        if (!isEditing || editingProfile == null) return@LaunchedEffect
        try {
            val result = GetProfileData.updateStaffProfile(
                profileId = editingProfile!!.id,
                fullName = editFullName.trim().takeIf { it.isNotBlank() },
                role = editRole.trim().takeIf { it.isNotBlank() }
            )
            if (result.getOrNull() == true) {
                showEditDialog = false
                editError = ""
                refreshStaff()
            } else {
                editError = "Unable to update this employee. Check the name and role and try again."
            }
        } catch (e: Exception) {
            e.printStackTrace()
            editError = "Something went wrong."
        } finally {
            isEditing = false
        }
    }

    // Deactivate staff
    LaunchedEffect(isDeactivating) {
        if (!isDeactivating || deactivatingProfile == null) return@LaunchedEffect
        try {
            val success = GetProfileData.deactivateStaffProfile(deactivatingProfile!!.id)
            if (success) {
                showDeactivateDialog = false
                deactivateError = ""
                refreshStaff()
            } else {
                deactivateError = "Unable to deactivate this employee."
            }
        } catch (e: Exception) {
            e.printStackTrace()
            deactivateError = "Something went wrong."
        } finally {
            isDeactivating = false
        }
    }

    StaffListContent(
        navController = navController,
        staff = staff,
        admin = admin,
        initialStatus = initialStatus,
        isLoading = isLoading,
        errorMessage = errorMessage,
        currentUserId = currentUserId,
        onCreateClick = {
            navController.navigate(AdminRoutes.CreateStaffAccount)
        },
        onEditClick = { profile ->
            editingProfile = profile
            editFullName = profile.full_name
            editRole = profile.role
            showEditDialog = true
        },
        onDeactivateClick = { profile ->
            deactivatingProfile = profile
            showDeactivateDialog = true
        },
        showEditDialog = showEditDialog,
        showDeactivateDialog = showDeactivateDialog,
        editingProfile = editingProfile,
        deactivatingProfile = deactivatingProfile,
        editFullName = editFullName,
        editRole = editRole,
        onEditFullNameChange = { editFullName = it; editError = "" },
        onEditRoleChange = { editRole = it; editError = "" },
        isEditing = isEditing,
        isDeactivating = isDeactivating,
        editError = editError,
        deactivateError = deactivateError,
        onEditDismiss = { showEditDialog = false; editError = "" },
        onDeactivateDismiss = { showDeactivateDialog = false; deactivateError = "" },
        onEditConfirm = { isEditing = true },
        onDeactivateConfirm = { isDeactivating = true }
    )
}

// ─── UI layer ─────────────────────────────────────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StaffListContent(
    navController: NavController,
    staff: List<Profile>,
    admin: Boolean,
    initialStatus: String,
    isLoading: Boolean,
    errorMessage: String,
    currentUserId: String?,
    onCreateClick: () -> Unit,
    onEditClick: (Profile) -> Unit,
    onDeactivateClick: (Profile) -> Unit,
    showEditDialog: Boolean,
    showDeactivateDialog: Boolean,
    editingProfile: Profile?,
    deactivatingProfile: Profile?,
    editFullName: String,
    editRole: String,
    onEditFullNameChange: (String) -> Unit,
    onEditRoleChange: (String) -> Unit,
    isEditing: Boolean,
    isDeactivating: Boolean,
    editError: String,
    deactivateError: String,
    onEditDismiss: () -> Unit,
    onDeactivateDismiss: () -> Unit,
    onEditConfirm: () -> Unit,
    onDeactivateConfirm: () -> Unit
) {
    var query by rememberSaveable { mutableStateOf("") }
    var role by rememberSaveable { mutableStateOf("All roles") }
    var account by rememberSaveable(initialStatus) { mutableStateOf(initialStatus) }
    val matching = staff.filter {
        matchesSearch(query, it.full_name, it.email) &&
            (role == "All roles" || Roles.displayName(it.role) == role) &&
            (!admin || account == "All accounts" || (account == "Active") == (it.deactivated_at == null))
    }
    var visible by remember(query, role, account) { mutableIntStateOf(25) }
    val page = matching.sortedWith(compareBy({ it.role }, { it.full_name.lowercase() })).take(visible)
    val vets = page.filter { it.role == Roles.VET }
    val clinical = page.filter { it.role == Roles.CLINICAL_STAFF }
    val headVets = page.filter { it.role == Roles.HEAD_VET }

    val roles = Roles.EDITABLE_STAFF_ROLES.map { it to Roles.displayName(it) }

    BranchManagerScaffold(
        navController = navController,
        floatingActionButton = {
            if (admin) FloatingActionButton(onClick = onCreateClick) {
                Icon(Icons.Default.Add, contentDescription = "Create employee account")
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp, vertical = 16.dp)
        ) {
            ListSearch(query, { query = it }, "Search employee name or email")
            ListFilters(listOf("All roles", "Head Veterinarian", "Veterinarian", "Clinical Staff"), role) { role = it }
            if (admin) {
                ListFilters(listOf("All accounts", "Active", "Inactive"), account) { account = it }
            } else {
                TextButton(onClick = { navController.navigate(HeadVetRoutes.Schedules) }) { Text("Manage schedules") }
            }

            ListStatus(isLoading, errorMessage, matching.isEmpty(), "No employees match these filters.")
            if (isLoading || errorMessage.isNotBlank() || matching.isEmpty()) return@BranchManagerScaffold

            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(bottom = 80.dp)
            ) {
                if (headVets.isNotEmpty()) {
                    item { StaffSectionHeader("Head Veterinarians", headVets.size) }
                    items(headVets) { profile ->
                        StaffCard(
                            profile = profile,
                            onEditClick = { onEditClick(profile) },
                            onDeactivateClick = { onDeactivateClick(profile) },
                            canManage = admin && profile.id != currentUserId && profile.deactivated_at == null
                        )
                    }
                    item { Spacer(Modifier.height(8.dp)) }
                }
                if (vets.isNotEmpty()) {
                    item { StaffSectionHeader("Veterinarians", vets.size) }
                    items(vets) { profile ->
                        StaffCard(
                            profile = profile,
                            onEditClick = { onEditClick(profile) },
                            onDeactivateClick = { onDeactivateClick(profile) },
                            canManage = admin && profile.id != currentUserId && profile.deactivated_at == null
                        )
                    }
                    item { Spacer(Modifier.height(8.dp)) }
                }
                if (clinical.isNotEmpty()) {
                    item { StaffSectionHeader("Clinical Staff", clinical.size) }
                    items(clinical) { profile ->
                        StaffCard(
                            profile = profile,
                            onEditClick = { onEditClick(profile) },
                            onDeactivateClick = { onDeactivateClick(profile) },
                            canManage = admin && profile.id != currentUserId && profile.deactivated_at == null
                        )
                    }
                }
                loadMoreItems(visible, matching.size) { visible += 25 }
            }
        }
    }

    // Edit Dialog
    if (showEditDialog && editingProfile != null) {
        AlertDialog(
            onDismissRequest = { if (!isEditing) onEditDismiss() },
            properties = submissionDialogProperties(isEditing),
            title = { Text("Edit Employee") },
            text = {
                Column(
                    modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (editError.isNotBlank()) {
                        Text(editError, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }

                    OutlinedTextField(
                        value = editFullName,
                        onValueChange = onEditFullNameChange,
                        label = { Text("Full Name *") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        isError = editFullName.isBlank(),
                        supportingText = { if (editFullName.isBlank()) Text("Name is required") }
                    )

                    Spacer(modifier = Modifier.height(8.dp))

                    // Role Dropdown
                    var roleExpanded by remember { mutableStateOf(false) }
                    val displayName = roles.find { it.first == editRole }?.second ?: editRole

                    ExposedDropdownMenuBox(
                        expanded = roleExpanded,
                        onExpandedChange = { roleExpanded = it },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        OutlinedTextField(
                            value = displayName,
                            onValueChange = {},
                            readOnly = true,
                            label = { Text("Role *") },
                            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = roleExpanded) },
                            modifier = Modifier.menuAnchor().fillMaxWidth()
                        )
                        ExposedDropdownMenu(
                            expanded = roleExpanded,
                            onDismissRequest = { roleExpanded = false }
                        ) {
                            roles.forEach { (value, label) ->
                                DropdownMenuItem(
                                    text = { Text(label) },
                                    onClick = {
                                        onEditRoleChange(value)
                                        roleExpanded = false
                                    }
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = onEditConfirm, enabled = !isEditing && editFullName.isNotBlank() && editRole.isNotBlank()) {
                    if (isEditing) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Text("Save")
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = onEditDismiss, enabled = !isEditing) { Text("Cancel") }
            }
        )
    }

    // Deactivate Dialog
    if (showDeactivateDialog && deactivatingProfile != null) {
        AlertDialog(
            onDismissRequest = { if (!isDeactivating) onDeactivateDismiss() },
            properties = submissionDialogProperties(isDeactivating),
            title = { Text("Deactivate Employee") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (deactivateError.isNotBlank()) {
                        Text(deactivateError, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                    Text("Deactivate ${deactivatingProfile!!.full_name} (${deactivatingProfile!!.email})?")
                    Text("The employee will lose access. Their records will be kept.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            confirmButton = {
                TextButton(onClick = onDeactivateConfirm, enabled = !isDeactivating) {
                    if (isDeactivating) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.error)
                    } else {
                        Text("Deactivate", style = MaterialTheme.typography.labelLarge.copy(color = MaterialTheme.colorScheme.error))
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = onDeactivateDismiss, enabled = !isDeactivating) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun StaffSectionHeader(title: String, count: Int) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary
        )
        Text(
            text = "$count",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StaffCard(
    profile: Profile,
    onEditClick: () -> Unit,
    onDeactivateClick: () -> Unit,
    canManage: Boolean = true
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            // Initials avatar
            Surface(
                shape = MaterialTheme.shapes.extraLarge,
                color = MaterialTheme.colorScheme.primaryContainer,
                modifier = Modifier.size(40.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        text = profile.full_name
                            .trim()
                            .split(" ")
                            .take(2)
                            .joinToString("") { it.first().uppercase() },
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
            }

            Spacer(modifier = Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = profile.full_name,
                    style = MaterialTheme.typography.titleSmall
                )
                Text(
                    text = profile.email,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Surface(
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.secondaryContainer
            ) {
                Text(
                    text = Roles.displayName(profile.role) + if (profile.deactivated_at != null) " (Inactive)" else "",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }

            // Action buttons
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (canManage) IconButton(onClick = onEditClick) {
                    Icon(
                        imageVector = Icons.Default.Edit,
                        contentDescription = "Edit employee",
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
                if (canManage) {
                    IconButton(onClick = onDeactivateClick) {
                        Icon(
                            imageVector = Icons.Default.Delete,
                            contentDescription = "Deactivate employee",
                            tint = MaterialTheme.colorScheme.error
                        )
                    }
                }
            }
        }
    }
}
