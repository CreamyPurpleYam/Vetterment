package com.jcm.vetterment.features.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DatePickerField(
    value: String,
    label: String,
    errorMessage: String = "",
    onValueChange: (String) -> Unit,
    allowPastDates: Boolean = false,
    allowFutureDates: Boolean = true
) {
    var showDatePicker by remember { mutableStateOf(false) }

    val datePickerState = rememberDatePickerState(
        selectableDates = object : SelectableDates {
            override fun isSelectableDate(utcTimeMillis: Long): Boolean {
                if (allowPastDates) {
                    // Birth dates: past and today only (no future dates)
                    if (!allowFutureDates) return utcTimeMillis <= System.currentTimeMillis()
                    return true
                }
                // Booking dates: today and future only
                return utcTimeMillis >= System.currentTimeMillis() - 24 * 60 * 60 * 1000
            }
        }
    )

    Box(
        modifier = Modifier.fillMaxWidth()
    ) {
        OutlinedTextField(
            value = value,
            onValueChange = {},
            readOnly = true,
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
                    showDatePicker = true
                }
        )
    }

    if (showDatePicker) {
        DatePickerDialog(
            onDismissRequest = {
                showDatePicker = false
            },

            confirmButton = {
                TextButton(
                    onClick = {
                        datePickerState.selectedDateMillis?.let { millis ->

                            val formatter = SimpleDateFormat(
                                "yyyy-MM-dd",
                                Locale.getDefault()
                            )

                            onValueChange(
                                formatter.format(Date(millis))
                            )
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