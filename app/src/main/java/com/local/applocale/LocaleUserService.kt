package com.local.applocale

import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Runs inside the Shizuku-spawned process (shell identity, UID 2000).
 *
 * This is the privileged side, so ALL validation that matters happens
 * here, not in the UI. The UI checks are only there to give fast
 * feedback; even if the UI were bypassed, this class refuses anything
 * that is not a plain package name, a plain BCP-47 language tag (or
 * empty = follow system), and a plausible user id.
 *
 * The command is executed as an argument array via ProcessBuilder.
 * No shell is involved, so there is no quoting/injection surface.
 */
class LocaleUserService : ILocaleService.Stub() {

    override fun setAppLocale(pkg: String?, locale: String?, userId: Int): Int {
        val safePkg = pkg?.trim().orEmpty()
        val safeLocale = locale?.trim().orEmpty()

        if (safePkg.length > MAX_PACKAGE_LENGTH || !PACKAGE_PATTERN.matches(safePkg)) {
            return ERR_BAD_PACKAGE
        }
        if (safeLocale.isNotEmpty() &&
            (safeLocale.length > MAX_LOCALE_LENGTH || !LOCALE_PATTERN.matches(safeLocale))
        ) {
            return ERR_BAD_LOCALE
        }
        if (userId < 0 || userId > MAX_USER_ID) {
            return ERR_BAD_USER
        }

        // cmd locale set-app-locales <pkg> --user <id> --locales <tag>
        // An empty tag clears the per-app override (follow system).
        val command = listOf(
            "/system/bin/cmd", "locale", "set-app-locales",
            safePkg,
            "--user", userId.toString(),
            "--locales", safeLocale
        )

        return try {
            val process = ProcessBuilder(command)
                .redirectErrorStream(true)
                // Send output to /dev/null instead of reading it: a child
                // that fills its stdout pipe while we block in waitFor()
                // would otherwise deadlock, and a blocking read() before
                // waitFor(timeout) would defeat the timeout entirely.
                .redirectOutput(ProcessBuilder.Redirect.to(File("/dev/null")))
                .start()
            if (!process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                process.destroyForcibly()
                process.waitFor(1, TimeUnit.SECONDS)
                ERR_TIMEOUT
            } else {
                process.exitValue()
            }
        } catch (e: Exception) {
            ERR_EXCEPTION
        }
    }

    override fun destroy() {
        // Shizuku calls this (transaction 16777114) when the service is
        // unbound with remove=true. Exit so no privileged process lingers.
        System.exit(0)
    }

    companion object {
        const val ERR_BAD_PACKAGE = -2
        const val ERR_BAD_LOCALE = -3
        const val ERR_BAD_USER = -4
        const val ERR_TIMEOUT = -5
        const val ERR_EXCEPTION = -99

        private const val TIMEOUT_SECONDS = 5L
        private const val MAX_PACKAGE_LENGTH = 255
        private const val MAX_LOCALE_LENGTH = 35
        // Primary user is 0; work profiles / app clones use other ids
        // (10, 11, 999, ... depending on vendor). Allow a wide but sane
        // range; a wrong id simply makes `cmd` fail with a non-zero exit.
        private const val MAX_USER_ID = 999_999

        // e.g. com.example.app, com.android.settings
        // At least one dot, every segment starts with a letter.
        private val PACKAGE_PATTERN =
            Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$")

        // BCP-47 subset: language[-script][-region][-variant...]
        // e.g. zh, zh-CN, zh-Hans, zh-Hans-CN, en-US, es-419
        // Underscores, leading dashes and shell metacharacters never match.
        private val LOCALE_PATTERN =
            Regex("^[A-Za-z]{2,3}(-[A-Za-z]{4})?(-([A-Za-z]{2}|[0-9]{3}))?(-[A-Za-z0-9]{5,8})*$")
    }
}
