package com.avenarius.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp

/**
 * Manual first-contact Signal pairing. Public bundles are copied between users;
 * identity fingerprints must be confirmed independently before they are pinned.
 */
@Composable
internal fun E2EESetupScreen(
    chatTitle: String,
    chatId: Long,
    localUserId: Long,
    secure: Boolean,
    localFingerprint: String?,
    localBundle: String?,
    peerFingerprint: String?,
    busy: Boolean,
    error: String?,
    onBack: () -> Unit,
    onExportBundle: (String) -> Unit,
    onPair: (String, String, String) -> Unit,
) {
    var peerId by rememberSaveable(chatId) { mutableStateOf("") }
    var peerBundle by rememberSaveable(chatId) { mutableStateOf("") }
    var confirmedFingerprint by rememberSaveable(chatId) { mutableStateOf("") }
    val clipboard = LocalClipboardManager.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(onClick = onBack) { Text("← Назад") }
            if (busy) CircularProgressIndicator()
        }

        Text("Сквозное шифрование", style = MaterialTheme.typography.headlineSmall)
        Text(chatTitle, style = MaterialTheme.typography.titleMedium)
        Text(
            "Экспериментальная функция: сборка, обмен между двумя устройствами и независимая проверка безопасности ещё не подтверждены. Не используй её для критически важных секретов.",
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodySmall,
        )
        Text("MAX user ID этого устройства: $localUserId")
        Text("ID диалога: $chatId")

        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = if (secure) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceVariant,
            shape = MaterialTheme.shapes.medium,
        ) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    if (secure) "Signal-сессия на этом устройстве установлена" else "Собеседник ещё не привязан",
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    "Текст, форматирование, ответы и вложения шифруются до передачи MAX. " +
                        "Фото, видео, документы, голосовые и видеосообщения уходят как непрозрачные файлы. " +
                        "В чате они отображаются общей строкой файла и открываются после локальной проверки и расшифровки.",
                    style = MaterialTheme.typography.bodySmall,
                )
                if (secure && !peerFingerprint.isNullOrBlank()) {
                    Text("Проверенный отпечаток собеседника:", style = MaterialTheme.typography.labelMedium)
                    SelectionContainer {
                        Text(peerFingerprint, fontFamily = FontFamily.Monospace)
                    }
                }
            }
        }

        HorizontalDivider()

        Text("1. Ваш публичный пакет", style = MaterialTheme.typography.titleMedium)
        Text(
            "Введите ID собеседника и создайте отдельный пакет для этого контакта. " +
                "Отправьте пакет собеседнику через другой доверенный канал. Внутри нет ваших приватных ключей.",
            style = MaterialTheme.typography.bodyMedium,
        )
        OutlinedTextField(
            value = peerId,
            onValueChange = { peerId = it.filter(Char::isDigit).take(20) },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("MAX user ID собеседника") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            enabled = !busy,
        )
        Button(
            onClick = { onExportBundle(peerId) },
            enabled = !busy && peerId.isNotBlank(),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Создать мой публичный пакет")
        }
        if (!localFingerprint.isNullOrBlank()) {
            Text("Ваш полный identity fingerprint:", style = MaterialTheme.typography.labelMedium)
            SelectionContainer {
                Text(localFingerprint, fontFamily = FontFamily.Monospace)
            }
        }
        if (!localBundle.isNullOrBlank()) {
            OutlinedTextField(
                value = localBundle,
                onValueChange = {},
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Публичный пакет для собеседника") },
                readOnly = true,
                minLines = 3,
                maxLines = 7,
                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            )
            Button(
                onClick = { clipboard.setText(AnnotatedString(localBundle)) },
                modifier = Modifier.fillMaxWidth(),
                enabled = !busy,
            ) {
                Text("Скопировать мой пакет")
            }
        }

        HorizontalDivider()

        Text("2. Проверка пакета собеседника", style = MaterialTheme.typography.titleMedium)
        Text(
            if (secure) {
                "Этот телефон уже установил Signal-сессию с собеседником. Не импортируйте тот же одноразовый пакет повторно. " +
                    "Передайте свой публичный пакет собеседнику, чтобы он завершил сопряжение со своей стороны."
            } else {
                "Попросите собеседника импортировать ваш пакет и прислать свой. " +
                    "Сверьте полный identity fingerprint собеседника голосом или лично, а не в том же чате."
            },
            style = MaterialTheme.typography.bodyMedium,
        )
        OutlinedTextField(
            value = peerBundle,
            onValueChange = { peerBundle = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Публичный пакет собеседника (JSON)") },
            minLines = 4,
            maxLines = 8,
            enabled = !busy,
        )
        OutlinedTextField(
            value = confirmedFingerprint,
            onValueChange = { confirmedFingerprint = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Полный проверенный fingerprint собеседника") },
            minLines = 2,
            maxLines = 3,
            enabled = !busy,
        )
        Button(
            onClick = { onPair(peerId, peerBundle, confirmedFingerprint) },
            enabled = !busy && !secure && peerId.isNotBlank() && peerBundle.isNotBlank() && confirmedFingerprint.isNotBlank(),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Проверить отпечаток и установить сессию")
        }

        if (!error.isNullOrBlank()) {
            Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
        }

        Spacer(Modifier.height(12.dp))
        Text(
            "Важно: оба участника должны обменяться пакетами и импортировать пакет друг друга. " +
                "Никогда не подтверждайте отпечаток, полученный только из этого же MAX-чата. " +
                "Если отпечаток изменился, остановитесь и проверьте личность повторно.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
