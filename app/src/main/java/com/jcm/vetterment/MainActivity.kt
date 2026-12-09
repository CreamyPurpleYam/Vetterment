package com.jcm.vetterment

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.navigation.NavController
import androidx.navigation.navArgument
import androidx.navigation.NavType
import com.jcm.vetterment.features.staff.ClinicalHomeScreen
import com.jcm.vetterment.features.staff.AdminHomeScreen
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.jcm.vetterment.features.auth.LoginScreen
import com.jcm.vetterment.features.auth.RegisterScreen
import com.jcm.vetterment.features.branchmanager.CreateStaffScreen
import com.jcm.vetterment.features.branchmanager.StaffListScreen
import com.jcm.vetterment.features.branchmanager.VetSchedulesScreen
import com.jcm.vetterment.features.pet_owner.BookAppointmentScreen
import com.jcm.vetterment.features.pet_owner.MyPetsScreen
import com.jcm.vetterment.features.pet_owner.PetOwner_Dashboard
import com.jcm.vetterment.features.pet_owner.PetOwnerAppointmentDetailScreen
import com.jcm.vetterment.features.pet_owner.PetOwnerAppointmentsScreen
import com.jcm.vetterment.features.pet_owner.PetOwnerCaseDetailScreen
import com.jcm.vetterment.features.pet_owner.PetOwnerCasesScreen
import com.jcm.vetterment.features.pet_owner.PetOwnerMedicationsScreen
import com.jcm.vetterment.features.pet_owner.PetOwnerPetDetailScreen
import com.jcm.vetterment.features.pet_owner.PaymentProcessingScreen
import com.jcm.vetterment.features.pet_owner.PetOwnerProfileScreen
import com.jcm.vetterment.features.data_models.Roles
import com.jcm.vetterment.features.staff.StaffDashboardScreen
import com.jcm.vetterment.features.staff.StaffProfileScreen
import com.jcm.vetterment.features.staff.appointments.AppointmentDetailScreen
import com.jcm.vetterment.features.staff.appointments.AppointmentsScreen
import com.jcm.vetterment.features.staff.cases.CaseDetailsScreen
import com.jcm.vetterment.features.staff.cases.CasesScreen
import com.jcm.vetterment.features.staff.cases.SearchPetForCaseScreen
import com.jcm.vetterment.features.staff.cases.SelectCaseTypeScreen
import com.jcm.vetterment.features.staff.patients.PatientsScreen
import com.jcm.vetterment.features.staff.patients.PetDetailsScreen
import com.jcm.vetterment.features.staff.patients.RegisterPetScreen
import com.jcm.vetterment.features.staff.patients.SearchOwnerScreen
import com.jcm.vetterment.navigation.PetOwnerRoutes
import com.jcm.vetterment.navigation.HeadVetRoutes
import com.jcm.vetterment.navigation.AdminRoutes
import com.jcm.vetterment.navigation.accountDestination
import com.jcm.vetterment.navigation.StaffRoutes
import com.jcm.vetterment.navigation.CaseRoutes
import com.jcm.vetterment.navigation.AppointmentRoutes
import com.jcm.vetterment.supabase.GetProfileData
import com.jcm.vetterment.supabase.SupabaseClient
import com.jcm.vetterment.ui.theme.VettermentTheme
import io.github.jan.supabase.auth.auth
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import androidx.compose.runtime.collectAsState

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) PaymentDeepLink.handle(intent)
        enableEdgeToEdge()
        setContent {
            VettermentTheme {
                AppRoot()
            }
        }
    }

    // singleTop: PayPal's return (via the Custom Tab) arrives here.
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        PaymentDeepLink.handle(intent)
    }
}

/**
 * vetterment://payment?result=approved|cancelled&token=<PayPal order id>,
 * sent by the paypal-return Edge Function. Held until the nav graph is ready.
 */
object PaymentDeepLink {
    data class Return(val orderId: String, val cancelled: Boolean)

    val pending = MutableStateFlow<Return?>(null)

    fun handle(intent: Intent?) {
        val uri = intent?.data ?: return
        if (intent.action != Intent.ACTION_VIEW || uri.scheme != "vetterment" || uri.host != "payment") return
        val token = uri.getQueryParameter("token").orEmpty().filter { it.isLetterOrDigit() || it == '-' }
        pending.value = Return(
            orderId = token.ifBlank { "none" },
            cancelled = uri.getQueryParameter("result") != "approved"
        )
    }
}

@Composable
fun AppRoot() {
    val navController = rememberNavController()
    val authChecked = remember { mutableStateOf(false) }
    val initialDestination = remember { mutableStateOf("login") }

    // Check for existing session on app start
    LaunchedEffect(Unit) {
        val currentUser = SupabaseClient.client.auth.currentUserOrNull()
        if (currentUser != null) {
            initialDestination.value = accountDestination(GetProfileData.getCurrentRole()) ?: "login"
        }
        authChecked.value = true
    }

    // Open the payment result screen when PayPal returns to the app.
    val paymentReturn by PaymentDeepLink.pending.collectAsState()
    LaunchedEffect(paymentReturn, authChecked.value) {
        val ret = paymentReturn ?: return@LaunchedEffect
        if (!authChecked.value) return@LaunchedEffect
        PaymentDeepLink.pending.value = null
        if (SupabaseClient.client.auth.currentUserOrNull() == null) return@LaunchedEffect
        navController.navigate(PetOwnerRoutes.paymentProcessing(ret.orderId, ret.cancelled)) {
            launchSingleTop = true
        }
    }

    if (!authChecked.value) {
        // Show loading while checking auth state
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            CircularProgressIndicator()
        }
    } else {
        NavHost(navController, startDestination = initialDestination.value) {
            // ── Auth ──────────────────────────────────────────────────────────────
            composable("login") {
                LoginScreen(navController)
            }
            composable("register") {
                RegisterScreen(navController)
            }

            // ── Pet Owner ─────────────────────────────────────────────────────────
            composable("pet_owner") {
                PetOwner_Dashboard(navController)
            }
            composable(PetOwnerRoutes.Appointments) {
                PetOwnerAppointmentsScreen(navController)
            }
            composable(PetOwnerRoutes.MyPets) {
                MyPetsScreen(navController)
            }
            composable(PetOwnerRoutes.Cases) {
                PetOwnerCasesScreen(navController)
            }
            composable(PetOwnerRoutes.Profile) {
                PetOwnerProfileScreen(navController)
            }
            composable(PetOwnerRoutes.Medications) {
                PetOwnerMedicationsScreen(navController)
            }
            composable(PetOwnerRoutes.BookAppointment) {
                BookAppointmentScreen(navController)
            }
            composable(PetOwnerRoutes.PaymentProcessing) { backStackEntry ->
                val orderId = backStackEntry.arguments?.getString("orderId")
                    ?: return@composable
                val isCancel = backStackEntry.arguments?.getString("isCancel") == "true"
                PaymentProcessingScreen(
                    orderId = orderId,
                    isCancel = isCancel,
                    navController = navController
                )
            }
            composable(PetOwnerRoutes.CaseDetail) { backStackEntry ->
                val caseId = backStackEntry.arguments?.getString("caseId")
                    ?: return@composable
                PetOwnerCaseDetailScreen(caseId = caseId, navController = navController)
            }
            composable(PetOwnerRoutes.AppointmentDetail) { backStackEntry ->
                val appointmentId = backStackEntry.arguments?.getString("appointmentId")
                    ?: return@composable
                PetOwnerAppointmentDetailScreen(
                    appointmentId = appointmentId,
                    navController = navController
                )
            }
            composable(PetOwnerRoutes.PetDetail) { backStackEntry ->
                val petId = backStackEntry.arguments?.getString("petId")
                    ?: return@composable
                PetOwnerPetDetailScreen(petId = petId, navController = navController)
            }

            // ── Branch Manager ────────────────────────────────────────────────────
            composable(HeadVetRoutes.Dashboard) {
                HeadVetOnly { ClinicalHomeScreen(navController, head = true) }
            }
            composable(HeadVetRoutes.StaffList) {
                HeadVetOnly { StaffListScreen(navController) }
            }
            composable(AdminRoutes.Dashboard) {
                AdminOnly { AdminHomeScreen(navController) }
            }
            composable(AdminRoutes.EmployeeList, arguments = listOf(navArgument("account") { defaultValue = "All accounts" })) { entry ->
                AdminOnly { StaffListScreen(navController, admin = true, initialStatus = entry.arguments?.getString("account") ?: "All accounts") }
            }
            composable(AdminRoutes.Profile) {
                AdminOnly { StaffProfileScreen(navController) }
            }
            composable(AdminRoutes.CreateStaffAccount) {
                AdminOnly { CreateStaffScreen(navController) }
            }
            composable(HeadVetRoutes.Schedules) {
                HeadVetOnly { VetSchedulesScreen(navController) }
            }
            composable(HeadVetRoutes.MonthlyReport) {
                HeadVetOnly { com.jcm.vetterment.features.branchmanager.MonthlyReportScreen(navController) }
            }
            composable(HeadVetRoutes.Patients) {
                PatientsScreen(navController)
            }
            composable(HeadVetRoutes.Appointments) {
                AppointmentsScreen(navController)
            }
            composable(HeadVetRoutes.Profile) {
                StaffProfileScreen(navController)
            }

            // ── Staff — Dashboard ─────────────────────────────────────────────────
            composable(StaffRoutes.Dashboard) {
                StaffHome(navController)
            }

            // ── Staff — Patients ──────────────────────────────────────────────────
            composable(StaffRoutes.PatientList, arguments = listOf(navArgument("status") { type = NavType.StringType; nullable = true; defaultValue = null })) { entry ->
                PatientsScreen(navController, entry.arguments?.getString("status"))
            }
            composable(StaffRoutes.SearchOwner) {
                SearchOwnerScreen(navController)
            }
            composable(StaffRoutes.RegisterPet) { backStackEntry ->
                val ownerId = backStackEntry.arguments?.getString("ownerId")
                    ?: return@composable
                RegisterPetScreen(ownerId = ownerId, navController = navController)
            }
            composable(StaffRoutes.PetDetails) { backStackEntry ->
                val petId = backStackEntry.arguments?.getString("petId")
                    ?: return@composable
                PetDetailsScreen(petId = petId, navController = navController)
            }

            // ── Staff — Cases ─────────────────────────────────────────────────────
            composable(CaseRoutes.Cases) {
                CasesScreen(navController)
            }
            composable(CaseRoutes.SearchPetForCase) {
                SearchPetForCaseScreen(navController)
            }
            composable(CaseRoutes.SelectCaseType) { backStackEntry ->
                val petId = backStackEntry.arguments?.getString("petId")
                    ?: return@composable
                SelectCaseTypeScreen(petId = petId, navController = navController)
            }
            composable(CaseRoutes.CaseDetails) { backStackEntry ->
                val caseId = backStackEntry.arguments?.getString("caseId")
                    ?: return@composable
                CaseDetailsScreen(caseId = caseId, navController = navController)
            }

            // ── Staff — Appointments ──────────────────────────────────────────────
            composable(StaffRoutes.AppointmentList, arguments = listOf(navArgument("day") { defaultValue = "all" })) { entry ->
                AppointmentsScreen(
                    navController,
                    todayOnly = entry.arguments?.getString("day") == "today",
                    refundsOnly = entry.arguments?.getString("day") == "refunds"
                )
            }
            composable(AppointmentRoutes.AppointmentDetail) { backStackEntry ->
                val appointmentId = backStackEntry.arguments?.getString("appointmentId")
                    ?: return@composable
                AppointmentDetailScreen(
                    appointmentId = appointmentId,
                    navController = navController
                )
            }

            // ── Staff — Profile ───────────────────────────────────────────────────
            composable(StaffRoutes.Profile) {
                StaffProfileScreen(navController)
            }
        }
    }
}
@Composable
private fun AdminOnly(content: @Composable () -> Unit) {
    RoleRequired("Admin access required.", Roles::isStaffManager, content)
}

@Composable
private fun HeadVetOnly(content: @Composable () -> Unit) {
    RoleRequired("Head Veterinarian access required.", Roles::isHeadVet, content)
}

@Composable
private fun RoleRequired(
    denial: String,
    allowedRole: (String?) -> Boolean,
    content: @Composable () -> Unit
) {
    var allowed by remember { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(Unit) { allowed = allowedRole(GetProfileData.getCurrentRole()) }
    when (allowed) {
        true -> content()
        false -> androidx.compose.material3.Text(denial)
        null -> CircularProgressIndicator()
    }
}

@Composable
private fun StaffHome(navController: NavController) {
    var role by remember { mutableStateOf<String?>(null) }
    var loaded by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        role = GetProfileData.getCurrentRole()
        loaded = true
    }
    when {
        !loaded -> CircularProgressIndicator()
        Roles.isVetLevel(role) -> ClinicalHomeScreen(navController, head = Roles.isHeadVet(role))
        Roles.isStaff(role) -> StaffDashboardScreen(navController)
        else -> androidx.compose.material3.Text("Clinical access required.")
    }
}
