package com.jcm.vetterment.features.branchmanager

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.navigation.NavController
import com.jcm.vetterment.features.staff.StaffScaffold

@Composable
fun BranchManagerScaffold(
    navController: NavController,
    floatingActionButton: @Composable () -> Unit = {},
    content: @Composable (PaddingValues) -> Unit
) {
    StaffScaffold(navController, floatingActionButton, content)
}
