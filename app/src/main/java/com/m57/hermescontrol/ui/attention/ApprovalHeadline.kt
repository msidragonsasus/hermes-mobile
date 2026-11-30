package com.m57.hermescontrol.ui.attention

import androidx.annotation.StringRes
import com.m57.hermescontrol.R

/** A plain question for the approval. The exact operation is always shown below it. */
@StringRes
internal fun approvalHeadline(
    operation: String?,
    description: String?,
): Int {
    val op = operation.orEmpty().trim()
    val text = "$op\n${description.orEmpty()}".lowercase()

    fun has(vararg words: String) = words.any { it in text }
    return when {
        op.startsWith("computer_use") || has("desktop action") -> {
            R.string.approval_ask_screen
        }

        has("pipe remote", "execute remote", "pipe decoded", "obfuscation") -> {
            R.string.approval_ask_remote_code
        }

        has("format filesystem", "disk copy", "block device", "wipe disk") -> {
            R.string.approval_ask_disk
        }

        has("recursive delete", "delete in root", "find -delete") || deleteCommand.containsMatchIn(op) -> {
            R.string.approval_ask_delete
        }

        has("shutdown", "reboot", "poweroff") -> {
            R.string.approval_ask_power
        }

        has("ssh key", "hermes secrets") -> {
            R.string.approval_ask_secret
        }

        has("system service", "hermes gateway", "force kill", "kill all processes", "taskkill") -> {
            R.string.approval_ask_service
        }

        has("git push", "git reset") -> {
            R.string.approval_ask_git
        }

        has("overwrite system", "overwrite project", "writable permissions", "chown", "chmod", "icacls") -> {
            R.string.approval_ask_system
        }

        op.isEmpty() -> {
            R.string.attention_approval_heading
        }

        else -> {
            R.string.approval_ask_command
        }
    }
}

private val deleteCommand = Regex("""(^|[\s;&|(])(rm|rmdir|del|Remove-Item)\s""")
