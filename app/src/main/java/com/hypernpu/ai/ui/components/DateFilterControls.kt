package com.hypernpu.ai.ui.components

import android.app.DatePickerDialog
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.hypernpu.ai.vision.DateFilterMode
import com.hypernpu.ai.vision.DateRangeSpec
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

@Composable
fun DateFilterControls(
    spec: DateRangeSpec,
    onChange: (DateRangeSpec) -> Unit
) {
    val context = LocalContext.current
    val dateFmt = remember { SimpleDateFormat("dd/MM/yy", Locale.getDefault()) }
    var daysInput by remember(spec.lastDays) { mutableStateOf(spec.lastDays.toString()) }

    fun openPicker(initialMs: Long?, onPicked: (Long) -> Unit) {
        val cal = Calendar.getInstance().apply {
            if (initialMs != null) timeInMillis = initialMs
        }
        DatePickerDialog(
            context,
            { _, year, month, day ->
                val pickedCal = Calendar.getInstance().apply {
                    set(year, month, day, 0, 0, 0)
                    set(Calendar.MILLISECOND, 0)
                }
                onPicked(pickedCal.timeInMillis)
            },
            cal.get(Calendar.YEAR),
            cal.get(Calendar.MONTH),
            cal.get(Calendar.DAY_OF_MONTH)
        ).show()
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            DateFilterMode.entries.forEach { mode ->
                FilterChip(
                    selected = spec.mode == mode,
                    onClick = { onChange(spec.copy(mode = mode)) },
                    label = { Text(mode.label, style = MaterialTheme.typography.labelSmall, maxLines = 1, softWrap = false) }
                )
            }
        }

        when (spec.mode) {
            DateFilterMode.ALL -> Unit
            DateFilterMode.LAST_X_DAYS -> {
                Spacer(Modifier.height(4.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    OutlinedTextField(
                        value = daysInput,
                        onValueChange = { raw ->
                            val digits = raw.filter { it.isDigit() }.take(4)
                            daysInput = digits
                            val num = digits.toIntOrNull()
                            if (num != null && num > 0) {
                                onChange(spec.copy(lastDays = num))
                            }
                        },
                        label = { Text("Days (X)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.width(105.dp)
                    )
                    listOf(7, 30, 90).forEach { preset ->
                        FilterChip(
                            selected = spec.lastDays == preset,
                            onClick = {
                                daysInput = preset.toString()
                                onChange(spec.copy(lastDays = preset))
                            },
                            label = { Text("${preset}d", style = MaterialTheme.typography.labelSmall, maxLines = 1, softWrap = false) }
                        )
                    }
                }
            }
            DateFilterMode.CUSTOM_RANGE -> {
                Spacer(Modifier.height(4.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    OutlinedButton(
                        onClick = {
                            openPicker(spec.startMillis) { picked ->
                                onChange(spec.copy(startMillis = picked))
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        val label = spec.startMillis?.let { dateFmt.format(Date(it)) } ?: "Pick Start"
                        Text("From: $label", maxLines = 1, softWrap = false)
                    }
                    OutlinedButton(
                        onClick = {
                            openPicker(spec.endMillis) { picked ->
                                onChange(spec.copy(endMillis = picked))
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        val label = spec.endMillis?.let { dateFmt.format(Date(it)) } ?: "Pick End"
                        Text("To: $label", maxLines = 1, softWrap = false)
                    }
                }
            }
        }
    }
}
