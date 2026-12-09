package com.jcm.vetterment.navigation

import com.jcm.vetterment.features.data_models.Roles

object HeadVetRoutes {
    const val Dashboard = "head_vet_dashboard"
    const val StaffList = "head_vet_staff_list"
    const val Patients = "head_vet_patients"
    const val Appointments = "head_vet_appointments"
    const val Schedules = "head_vet_schedules"
    const val Profile = "head_vet_profile"
    const val MonthlyReport = "head_vet_monthly_report"
}

// Deprecated alias for backwards compatibility
@Deprecated("Use HeadVetRoutes instead", ReplaceWith("HeadVetRoutes"))
typealias BranchManagerRoutes = HeadVetRoutes


object AdminRoutes {
    const val Dashboard = "admin_home"
    const val Employees = "admin_employees"
    const val EmployeeList = "admin_employees?account={account}"
    fun employeeList(account: String) = "admin_employees?account=$account"
    const val Profile = "admin_profile"
    const val CreateStaffAccount = "admin_create_staff"
}

fun accountDestination(role: String?): String? = when {
    role == Roles.ADMIN -> AdminRoutes.Dashboard
    role == Roles.PET_OWNER -> "pet_owner"
    Roles.isHeadVet(role) -> HeadVetRoutes.Dashboard
    Roles.isStaff(role) -> StaffRoutes.Dashboard
    else -> null
}
