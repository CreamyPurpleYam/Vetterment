package com.jcm.vetterment.features.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DatePickerField(
    value: String,
    label: String,
    errorMessage: String = "",
    onValueChange: (String) -> Unit,
    allowPastDates: Boolean = false,
    allowFutureDates: Boolean = true,
    enabled: Boolean = true,
    minimumDate: (() -> LocalDate)? = null
) {
    var showDatePicker by remember { mutableStateOf(false) }

    Box(
        modifier = Modifier.fillMaxWidth()
    ) {
        OutlinedTextField(
            value = value,
            onValueChange = {},
            readOnly = true,
            enabled = enabled,
            label = { Text(label) },
            isError = errorMessage.isNotBlank(),
            supportingText =
                if (errorMessage.isNotBlank()) {
                    { Text(errorMessage) }
                } else null,
            modifier = Modifier.fillMaxWidth()
        )

        Box(
            modifier = Modifier
                .matchParentSize()
                .clickable(enabled = enabled) {
                    showDatePicker = true
                }
        )
    }

    if (showDatePicker && enabled) {
        val today = LocalDate.now()
        val minimum = minimumDate?.invoke()
        val initialDate = runCatching { LocalDate.parse(value) }.getOrNull()
            ?.takeIf { minimum == null || it >= minimum }
        val earliestDate = minimum ?: today.takeUnless { allowPastDates }
        val datePickerState = rememberDatePickerState(
            initialSelectedDateMillis = initialDate?.atStartOfDay(ZoneOffset.UTC)?.toInstant()?.toEpochMilli(),
            initialDisplayedMonthMillis = (initialDate ?: minimum ?: today).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
            selectableDates = remember(today, earliestDate, allowFutureDates) {
                object : SelectableDates {
                    override fun isSelectableDate(utcTimeMillis: Long): Boolean {
                        val date = Instant.ofEpochMilli(utcTimeMillis).atOffset(ZoneOffset.UTC).toLocalDate()
                        return (earliestDate == null || date >= earliestDate) && (allowFutureDates || date <= today)
                    }
                }
            }
        )
        DatePickerDialog(
            onDismissRequest = {
                showDatePicker = false
            },

            confirmButton = {
                TextButton(
                    enabled = datePickerState.selectedDateMillis != null,
                    onClick = {
                        datePickerState.selectedDateMillis?.let { millis ->

                            onValueChange(Instant.ofEpochMilli(millis).atOffset(ZoneOffset.UTC).toLocalDate().toString())
                        }

                        showDatePicker = false
                    }
                ) {
                    Text("OK")
                }
            },

            dismissButton = {
                TextButton(
                    onClick = {
                        showDatePicker = false
                    }
                ) {
                    Text("Cancel")
                }
            }
        ) {
            DatePicker(state = datePickerState)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TimePickerField(
    value: String,
    label: String,
    onValueChange: (String) -> Unit,
    errorMessage: String = ""
) {
    var showTimePicker by remember { mutableStateOf(false) }

    val timePickerState = rememberTimePickerState()

    Box(
        modifier = Modifier.fillMaxWidth()
    ) {
        OutlinedTextField(
            value = value,
            onValueChange = {},
            readOnly = true,
            enabled = true,
            label = { Text(label) },
            isError = errorMessage.isNotBlank(),
            supportingText =
                if (errorMessage.isNotBlank()) {
                    { Text(errorMessage) }
                } else null,
            modifier = Modifier.fillMaxWidth()
        )

        Box(
            modifier = Modifier
                .matchParentSize()
                .clickable {
                    showTimePicker = true
                }
        )
    }

    if (showTimePicker) {
        AlertDialog(
            onDismissRequest = {
                showTimePicker = false
            },

            confirmButton = {
                TextButton(
                    onClick = {
                        val formattedTime =
                            "%02d:%02d".format(
                                timePickerState.hour,
                                timePickerState.minute
                            )

                        onValueChange(formattedTime)

                        showTimePicker = false
                    }
                ) {
                    Text("OK")
                }
            },

            dismissButton = {
                TextButton(
                    onClick = {
                        showTimePicker = false
                    }
                ) {
                    Text("Cancel")
                }
            },

            text = {
                TimePicker(
                    state = timePickerState
                )
            }
        )
    }
}
