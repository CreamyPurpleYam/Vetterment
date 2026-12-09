package com.jcm.vetterment.features.staff

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.automirrored.filled.Assignment
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.MedicalServices
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation.NavController
import androidx.navigation.compose.currentBackStackEntryAsState
import com.jcm.vetterment.navigation.*
import com.jcm.vetterment.supabase.SupabaseClient
import kotlinx.coroutines.launch

private data class StaffNavItem(val label: String, val route: String, val icon: ImageVector)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StaffScaffold(
    navController: NavController,
    floatingActionButton: @Composable () -> Unit = {},
    content: @Composable (PaddingValues) -> Unit
) {
    val entry by navController.currentBackStackEntryAsState()
    val route = entry?.destination?.route
    val admin = route?.startsWith("admin_") == true ||
        runCatching { navController.getBackStackEntry(AdminRoutes.Dashboard) }.isSuccess
    val head = route?.startsWith("head_vet_") == true ||
        runCatching { navController.getBackStackEntry(HeadVetRoutes.Dashboard) }.isSuccess
    val home = when {
        admin -> AdminRoutes.Dashboard
        head -> HeadVetRoutes.Dashboard
        else -> StaffRoutes.Dashboard
    }
    val tabs = buildList {
        add(StaffNavItem("Home", home, Icons.Default.Home))
        if (admin) {
            add(StaffNavItem("Employees", AdminRoutes.Employees, Icons.Default.Group))
        } else {
            add(StaffNavItem("Appointments", StaffRoutes.Appointments, Icons.Default.CalendarMonth))
            add(StaffNavItem("Patients", StaffRoutes.Patients, Icons.Default.MedicalServices))
            add(StaffNavItem("Cases", CaseRoutes.Cases, Icons.AutoMirrored.Filled.Assignment))
            // Head vet: same four tabs as vets. Clinic management (employees,
            // schedules, monthly report) lives on Home and in the profile menu.
        }
    }
    val selectedRoute = when (route) {
        HeadVetRoutes.Patients, StaffRoutes.PatientList -> StaffRoutes.Patients
        HeadVetRoutes.Appointments, StaffRoutes.AppointmentList -> StaffRoutes.Appointments
        AdminRoutes.EmployeeList -> AdminRoutes.Employees
        else -> route
    }
    val scope = rememberCoroutineScope()
    var menuOpen by remember { mutableStateOf(false) }
    var signOutError by rememberSaveable { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(tabs.firstOrNull { it.route == selectedRoute }?.label ?: when (route) {
                        StaffRoutes.Profile, AdminRoutes.Profile, HeadVetRoutes.Profile -> "Profile settings"
                        HeadVetRoutes.Schedules -> "Vet schedules"
                        HeadVetRoutes.MonthlyReport -> "Monthly report"
                        HeadVetRoutes.StaffList -> "Employees"
                        else -> "VETterment"
                    })
                },
                actions = {
                    Box {
                        IconButton(onClick = { menuOpen = true }) {
                            Icon(Icons.Default.AccountCircle, contentDescription = "Profile menu")
                        }
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            if (head && !admin) {
                                listOf(
                                    "Employee roster" to HeadVetRoutes.StaffList,
                                    "Vet schedules" to HeadVetRoutes.Schedules,
                                    "Monthly report" to HeadVetRoutes.MonthlyReport
                                ).forEach { (label, target) ->
                                    DropdownMenuItem(text = { Text(label) }, onClick = {
                                        menuOpen = false
                                        navController.navigate(target) { launchSingleTop = true }
                                    })
                                }
                                HorizontalDivider()
                            }
                            DropdownMenuItem(text = { Text("Profile settings") }, onClick = {
                                menuOpen = false
                                navController.navigate(if (admin) AdminRoutes.Profile else StaffRoutes.Profile) {
                                    launchSingleTop = true
                                }
                            })
                            DropdownMenuItem(text = { Text("Sign out") }, onClick = {
                                menuOpen = false
                                scope.launch {
                                    try {
                                        SupabaseClient.signOut()
                                        navController.navigate("login") {
                                            popUpTo(navController.graph.id) { inclusive = true }
                                            launchSingleTop = true
                                        }
                                    } catch (_: Exception) {
                                        signOutError = true
                                    }
                                }
                            })
                        }
                    }
                }
            )
        },
        bottomBar = {
            NavigationBar {
                tabs.forEach { tab ->
                    NavigationBarItem(
                        selected = tab.route == selectedRoute,
                        onClick = {
                            if (tab.route != selectedRoute) {
                                navController.navigate(tab.route) {
                                    popUpTo(home) { saveState = true }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            }
                        },
                        icon = { Icon(tab.icon, contentDescription = null) },
                        label = { Text(tab.label, maxLines = 1, softWrap = false) }
                    )
                }
            }
        },
        floatingActionButton = floatingActionButton,
        content = content
    )
    if (signOutError) {
        AlertDialog(
            onDismissRequest = { signOutError = false },
            title = { Text("Unable to sign out") },
            text = { Text("Check your connection and try again.") },
            confirmButton = { TextButton(onClick = { signOutError = false }) { Text("OK") } }
        )
    }
}
