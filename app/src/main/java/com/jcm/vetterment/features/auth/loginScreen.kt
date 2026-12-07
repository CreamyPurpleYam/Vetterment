package com.jcm.vetterment.features.auth

import io.github.jan.supabase.auth.auth

import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.activity.compose.BackHandler
import com.jcm.vetterment.features.components.validEmail
import com.jcm.vetterment.R
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.jcm.vetterment.features.components.VettermentBody
import com.jcm.vetterment.features.components.VettermentButton
import com.jcm.vetterment.features.components.VettermentError
import com.jcm.vetterment.features.components.VettermentOutlinedTextField
import com.jcm.vetterment.features.components.VettermentSecondary
import com.jcm.vetterment.features.components.VettermentTitle
import com.jcm.vetterment.features.data_models.Roles
import com.jcm.vetterment.navigation.accountDestination
import com.jcm.vetterment.supabase.GetProfileData
import com.jcm.vetterment.supabase.SupabaseClient
import io.github.jan.supabase.auth.providers.builtin.Email
import kotlinx.coroutines.launch

@Composable //Logic layer
fun LoginScreen(navController: NavController)
{
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var errorMessage by remember { mutableStateOf("") }
    var isSigningIn by remember { mutableStateOf(false) }

    val scope = rememberCoroutineScope()

    BackHandler(enabled = isSigningIn) {}
    LoginContent(
        email = email,
        password = password,
        errorMessage = errorMessage,
        isSigningIn = isSigningIn,

        onEmailChange = {
            email = it
        },

        onPasswordChange = {
            password = it
        },

        onLoginClick = {
            errorMessage = ""
            when {
                !validEmail(email) ->
                    errorMessage = "Please enter a valid email"
                password.isBlank() ->
                    errorMessage = "Please enter your password"
                isSigningIn -> Unit
                else -> {
                    isSigningIn = true
                    val signInEmail = email.trim().lowercase()
                    val signInPassword = password
                    scope.launch {
                        try {
                            SupabaseClient.client.auth.signInWith(Email){
                                this.email = signInEmail
                                this.password = signInPassword
                            }
                            val destination = accountDestination(GetProfileData.getCurrentRole())
                            if (destination == null) {
                                SupabaseClient.signOut()
                                errorMessage = "Your account profile is unavailable. Contact the clinic if this continues."
                            } else {
                                navController.navigate(destination) {
                                    popUpTo("login") { inclusive = true }
                                }
                            }
                        } catch (e: Exception){
                            errorMessage = when {
                                e.message?.contains("Invalid login credentials") == true ->
                                    "Incorrect email or password"
                                e.message?.contains("banned", ignoreCase = true) == true ->
                                    "This account is inactive. Contact the clinic."
                                else ->
                                    "Login failed. Please try again later"
                            }
                        } finally {
                            isSigningIn = false
                        }
                    }
                }
            }
        },

        onRegisterClick = {
            if (!isSigningIn) navController.navigate("register")
        }
    )
}

@Composable
//UI layer
fun LoginContent(
    email: String,
    password: String,
    errorMessage: String,
    onEmailChange: (String) -> Unit,
    onPasswordChange: (String) -> Unit,
    onLoginClick: () -> Unit,
    onRegisterClick: () -> Unit,
    isSigningIn: Boolean = false
) {
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
    ) {
        val headerHeight = (androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp * 0.36f).dp

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Image(
                painter = painterResource(id = R.drawable.logo),
                contentDescription = "PetHub Background",
                contentScale = ContentScale.FillWidth,
                alignment = Alignment.TopCenter,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(headerHeight)
            )

            // LOGIN FORM
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Spacer(modifier = Modifier.height(24.dp))

                VettermentTitle("LOGIN")

                Spacer(modifier = Modifier.height(24.dp))

                if (errorMessage.isNotEmpty()) {
                    VettermentError(errorMessage)
                    Spacer(modifier = Modifier.height(16.dp))
                }

                VettermentOutlinedTextField(
                    value = email,
                    onValueChange = onEmailChange,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                    label = "Email"
                )

                Spacer(modifier = Modifier.height(12.dp))

                VettermentOutlinedTextField(
                    value = password,
                    onValueChange = onPasswordChange,
                    label = "Password",
                    isPassword = true,
                    enabled = !isSigningIn
                )

                Spacer(modifier = Modifier.height(24.dp))

                VettermentButton(
                    text = if (isSigningIn) "SIGNING IN..." else "LOGIN",
                    onClick = onLoginClick,
                    enabled = !isSigningIn,
                    loading = isSigningIn
                )

                Spacer(modifier = Modifier.height(12.dp))

                VettermentBody(
                    text = "Don't have an account? Create one",
                    modifier = Modifier.clickable {
                        onRegisterClick()
                    }
                )

                Spacer(modifier = Modifier.height(24.dp))
            }
        }
    }
}

@Preview(showBackground = true) //Preview UI
@Composable
fun LoginPreview() {
    LoginContent(
        email = "",
        password = "",
        errorMessage = "",

        onEmailChange = {},
        onPasswordChange = {},

        onLoginClick = {},
        onRegisterClick = {}
    )
}
