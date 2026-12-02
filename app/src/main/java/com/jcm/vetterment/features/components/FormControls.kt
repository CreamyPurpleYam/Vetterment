package com.jcm.vetterment.features.components

import android.util.Patterns
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import java.time.LocalDate

fun submissionDialogProperties(submitting: Boolean) = DialogProperties(
    dismissOnBackPress = !submitting,
    dismissOnClickOutside = !submitting
)

@Composable
fun SubmissionProgress(label: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = LocalContentColor.current)
        Text(label)
    }
}

fun validEmail(value: String): Boolean = Patterns.EMAIL_ADDRESS.matcher(value.trim()).matches()

fun validOptionalBirthDate(value: String): Boolean =
    value.isBlank() || runCatching { !LocalDate.parse(value).isAfter(LocalDate.now()) }.getOrDefault(false)

fun validOptionalWeight(value: String): Boolean =
    value.isBlank() || value.toDoubleOrNull()?.let { it.isFinite() && it > 0 } == true

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BreedField(species: String, value: String, onChange: (String) -> Unit, enabled: Boolean = true) {
    val breeds = when {
        species.equals("DOG", ignoreCase = true) -> listOf("Mixed breed", "Aspin", "Shih Tzu", "Poodle", "Labrador Retriever")
        species.equals("CAT", ignoreCase = true) -> listOf("Mixed breed", "Puspin", "Persian", "Siamese", "British Shorthair")
        else -> listOf("Mixed breed")
    }
    var expanded by remember { mutableStateOf(false) }
    var custom by remember { mutableStateOf(false) }
    Column {
        ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = {
            if (enabled) expanded = it
        }) {
            OutlinedTextField(
                value = if (custom) "Other" else value,
                onValueChange = {},
                label = { Text("Breed (optional)") },
                readOnly = true,
                enabled = enabled,
                singleLine = true,
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded) },
                modifier = Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, enabled).fillMaxWidth()
            )
            ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                (listOf("Not specified") + breeds + "Other").forEach { breed ->
                    DropdownMenuItem(text = { Text(breed) }, onClick = {
                        expanded = false
                        custom = breed == "Other"
                        if (!custom) onChange(if (breed == "Not specified") "" else breed)
                        else if (value in breeds) onChange("")
                    })
                }
            }
        }
        if (custom) {
            OutlinedTextField(
                value = value,
                onValueChange = onChange,
                label = { Text("Enter breed") },
                singleLine = true,
                enabled = enabled,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}
