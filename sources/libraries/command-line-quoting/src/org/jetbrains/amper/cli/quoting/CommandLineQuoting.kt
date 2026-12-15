/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 *
 * Ported from the IntelliJ platform (com.intellij.execution.CommandLineUtil, util-261.26222.65),
 * because the JDK ProcessBuilder doesn't escape its arguments on Windows correctly (JDK-8131908).
 * The port is verified against the original implementation's output, see `vectors.txt` in the test resources.
 */

package org.jetbrains.amper.cli.quoting

/**
 * The platform a command line is built for.
 */
enum class Platform(val fileSeparator: Char) {
    WINDOWS('\\'),
    UNIX('/');

    companion object {
        /**
         * The platform the current process runs on.
         */
        fun current(): Platform = if (System.getProperty("os.name").startsWith("Windows")) WINDOWS else UNIX
    }
}

/**
 * Quotes the command-line arguments for launching a process via the JDK [ProcessBuilder]:
 * on Windows, the JDK does not escape the arguments itself, so the escaping happens here.
 */
object CommandLineQuoting {

    /**
     * A random char, which is unlikely to be encountered in an argument.
     */
    private const val INESCAPABLE_QUOTE = '\uEFEF'

    private val WIN_BACKSLASHES_PRECEDING_QUOTE = Regex("(\\\\+)(?=\"|\$)")
    private val WIN_CARET_SPECIAL = Regex("[&<>()@^|!%]")
    private val WIN_QUOTE_SPECIAL = Regex("[ \\t\"*?\\[{}~()']")
    private val WIN_QUIET_COMMAND = Regex("((?:@\\s*)+)(.*)")

    private const val Q = '"'
    private const val QQ = "\"\""

    /**
     * Quotes the given [command] and its [parameters] for the [platform].
     *
     * The command path separators are converted to the platform ones, and the parameters
     * are quoted according to the platform rules. The returned list is what a
     * [ProcessBuilder] should receive.
     */
    fun toCommandLine(command: String, parameters: List<String>, platform: Platform): List<String> {
        val commandLine = ArrayList<String>(parameters.size + 1)

        commandLine.add(command.toSystemDependentName(platform.fileSeparator))

        if (platform != Platform.WINDOWS) {
            for (parameter in parameters) {
                commandLine.add(parameter)
            }
        } else {
            addToWindowsCommandLine(command, parameters, commandLine)
        }

        return commandLine
    }

    /*
     * Windows command line escaping rules are tricky and poorly documented, so the code below might require a bit of explanation.
     *
     * Here're the rules that define our implementation, and some peculiarities to know:
     *
     *   *** On Windows, there's no ARGV concept at the OS level; all parameters are passed as a single command line
     *       string, which is only parsed into the ARGV by CRT if needed (this is used by the most applications).
     *
     *       CRT parsing rules are relatively simple:
     *
     *        - Parameters are delimited using spaces:        [foo] [bar] [baz]  ->  [foo bar baz]
     *        - Whitespaces are escaped using double quotes:  [foo bar] [baz]    ->  ["foo bar" baz]
     *        - Double-quotes are escaped using backslashes:  [foo bar] ["baz"]  ->  ["foo bar" \"baz\"]
     *
     *        - Backslashes are treated literally unless they precede a double quote, otherwise they need to be
     *          backslash-escaped as well:
     *
     *              [C:\Program Files\] ["backslash quote\"]
     *
     *                   -> ["C:\Program Files\\" "\"backslash quote\\\""]
     *
     *
     *   *** A command (i.e. a name of / a path to an executable file) may not contain double quotes (OS limitation),
     *       so no escaping is needed.
     *
     *
     *   *** Besides the rules above, double quotes escaping is also used to prevent CRT from glob-expanding the arguments
     *       containing the [*?] special chars.
     *
     *       Cygwin note:
     *
     *           Additionally, we also use double quotes to escape POSIX glob special chars that otherwise are processed
     *           by Cygwin CRT. These chars [*?\[{}~] and [()'] enable extended POSIX globbing unless the CYGWIN=noglob
     *           variable is set, which we can't rely upon anyway because the behavior of 'noglob' doesn't conform to
     *           the standard command line quoting rules (for example, it expands [\\\"] to [\\\] instead of the expected [\"]).
     *
     *           This is enabled unconditionally on Windows, that is, no attempt is made to detect that we indeed run under
     *           Cygwin. Although it might be checked as well (yet in some clumsy way, for example, by looking up cygwin-1.dll
     *           in PATH), it doesn't make much sense since such check wouldn't be a 100% reliable solution anyway
     *           (the executable may still run without linking to Cygwin CRT, even if the latter is in PATH).
     *
     *           Anyway, escaping yet another set of special chars is harmless as long as the executable uses the standard
     *           Windows CRT parameter quoting conventions, which is almost always the case.
     *
     *
     *   *** In case a command line is wrapped using CMD.EXE call (that is, `cmd /d /c call executable args...`, which
     *       is quite common), additional escaping rules apply.
     *
     *       CMD.EXE treats few chars in a special way (piping, command chaining, etc.), these are: [&<>()@|^].
     *       The CMD.EXE command line parser has two means of escaping these special chars: quote flag and caret-escaping.
     *       The main rules in a nutshell are:
     *
     *         - A quote ["] toggles the quote flag; while the quote flag is active, the special chars are no longer
     *           special. Note that quotes themselves are NOT removed at this stage:  ["<^.^>"] => ["<^.^>"]
     *           The quotes might be removed by the CRT command line parser later on when reconstructing the ARGV,
     *           if the executable opts to.
     *
     *         - A char following a caret [^] has no special meaning, the caret itself is removed: [^<^^.^^^>] => [<^.^>]
     *
     *       These rules, in turn, have special cases that affect the implementation, see below.
     *
     *
     *   *** [CMD] As already mentioned, the CMD special chars [&<>()@|^] are sensitive to the quote flag, which is toggled
     *       whenever the command line parser encounters a quote, no matter whether backslash-escaped or regular one:
     *
     *           [foo "bar" baz]
     *
     *                -> ["foo \"bar\" baz"]               # enclosed in quotes due to whitespaces inside for CRT
     *                                                                    # quote flag:
     *                   [ ^^^^^      ^^^^ ]                              #   ON:   [&<>()@|^] lose special meaning
     *                   [       ^^^^      ]                              #   OFF:  [&<>()@|^] must be ^-escaped
     *
     *       This gets even more confusing when dealing with caret-escaping state across multiple arguments in case some
     *       of them have odd number of quotes:
     *
     *           [C:\Program Files\...]  ["]  [f o]  [b"r]
     *
     *                -> ["C:\Program Files\..."   \"   "f o"   b\"r]
     *                                                                    # quote flag:
     *                   [ ^^^^^^^^^^^^^^^^^^^^      ^^^     ^^^^^  ]     #   ON:   [&<>()@|^] lose special meaning
     *                   [                      ^^^^     ^^^       ^]     #   OFF:  [&<>()@|^] must be ^-escaped
     *
     *       However, this is a totally valid case considering that arguments are passed as a single command line string
     *       under the hood. Anyway, the point is, we need to count all the quotes in order to properly escape the special
     *       chars. In the following sections we describe our escaping approach w.r.t. the quote flag.
     *
     *
     *   *** [CMD] A caret [^] is always ^-escaped with the quote flag OFF:
     *
     *           [^]                                       # original value
     *                -> [^^]                              # escaping
     *                        -> [^]                       # execution
     *
     *       Why not just use a caret within quotes ["^"] (i.e. with the quote flag ON) here?
     *
     *       Because of the way CMD.EXE handles the CALL command. Due to the nature of the CALL command, CMD.EXE has
     *       to process the ^-escaped special chars twice. In order to preserve the number of carets, which would be
     *       halved after the second expansion otherwise, it duplicates all the carets behind the scenes beforehand:
     *
     *           [^]                                       # original value
     *                -> [^^]                              # escaping
     *                        -> [^^^^]                    # under the hood: CALL caret doubling
     *                                -> [^^]              # under the hood: CALL second expansion
     *                                        -> [^]       # execution
     *
     *       Unfortunately it blindly doubles all carets, with no regard to the quote flag. But a quoted caret is not
     *       treated as an escape, hence it's not consumed. These carets appear duplicated to a process being called:
     *
     *           [^]                                       # original value
     *                -> ["^"]                             # escaping
     *                        -> ["^^"]                    # under the hood: CALL caret doubling
     *                                -> ["^^"]            # under the hood: CALL second expansion
     *                                        -> [^^]      # execution (oops...)
     *
     *
     *   *** [CMD] The rest special chars ([&<>()@|] except the caret) are quoted instead (i.e. emitted with the quote
     *       flag ON) instead of being ^-escaped (with the only exception of ECHO command, see below):
     *
     *           [&]                                       # original value
     *               -> ["&"]                              # escaping
     *                        -> [&]                       # execution
     *
     *       Why not use ^-escaping, just like for the caret itself? Again, because of the CALL caret doubling:
     *
     *           [&]                                       # original value
     *               -> [^&]                              # escaping
     *                        -> [^^&]                     # under the hood: CALL caret doubling
     *                                -> [^]               # under the hood: CALL second expansion (stray [&] may lead to errors)
     *                                        -> []        # execution (oops...)
     *
     *   *** [CMD] [ECHO] The ECHO command doesn't use CRT for parsing the ARGV, so only the common rules for CMD parameters
     *       apply. That is, we ^-escape all the special chars [&<>()@|^].
     *
     *
     * Useful links:
     *   https://ss64.com/nt/syntax-esc.html  Syntax : Escape Characters, Delimiters and Quotes
     *   http://stackoverflow.com/a/4095133/545027  How does the Windows Command Interpreter (CMD.EXE) parse scripts?
     *   https://blogs.msdn.microsoft.com/twistylittlepassagesallalike/2011/04/23/everyone-quotes-command-line-arguments-the-wrong-way/
     */
    private fun addToWindowsCommandLine(
        command: String,
        parameters: List<String>,
        commandLine: MutableList<String>,
    ) {
        var isCmdParam = command.isWinShell()
        var cmdInvocationDepth = if (command.isWinShellScript()) 2 else if (isCmdParam) 1 else 0

        val quoteFlag = QuoteFlag(false)
        for (i in parameters.indices) {
            var parameter = parameters[i].unquoteString(INESCAPABLE_QUOTE)
            val inescapableQuoting = parameter != parameters[i]

            if (parameter.isEmpty()) {
                commandLine.add(QQ)
                continue
            }

            if (isCmdParam && parameter.startsWith("/") && parameter.length == 2) {
                commandLine.add(parameter)
                continue
            }

            var parameterPrefix = ""
            if (isCmdParam) {
                WIN_QUIET_COMMAND.matchEntire(parameter)?.let { match ->
                    parameterPrefix = match.groupValues[1] // @...
                    parameter = match.groupValues[2]
                }

                if (parameter.equals("echo", ignoreCase = true)) {
                    // no further quoting, only ^-escape and wrap the whole "echo ..." into double quotes
                    val parametersJoin = parameters.subList(i, parameters.size).joinToString(" ")
                    quoteFlag.toggle()
                    commandLine.add(escapeParameter(parametersJoin, quoteFlag, cmdInvocationDepth, escapeQuotingInside = false))
                    break
                }

                if (!parameter.equals("call", ignoreCase = true)) {
                    isCmdParam = parameter.isWinShell()
                    if (isCmdParam || parameter.isWinShellScript()) {
                        cmdInvocationDepth++
                    }
                }
            }

            parameter = if (cmdInvocationDepth > 0 && !isCmdParam || inescapableQuoting) {
                escapeParameter(parameter, quoteFlag, cmdInvocationDepth, escapeQuotingInside = !inescapableQuoting)
            } else {
                backslashEscapeQuotes(parameter)
            }

            commandLine.add(if (parameterPrefix.isEmpty()) parameter else parameterPrefix + parameter)
        }
    }

    private fun escapeParameter(s: String, quoteFlag: QuoteFlag, cmdInvocationDepth: Int, escapeQuotingInside: Boolean): String {
        val escapingCarets = "^".repeat((1 shl cmdInvocationDepth) - 1)
        return if (escapeQuotingInside) quoteEscape(s, quoteFlag, escapingCarets) else caretEscape(s, quoteFlag, escapingCarets)
    }

    /**
     * Escape a parameter for passing it to CMD.EXE, that is only ^-escape and wrap it with double quotes,
     * but do not touch any double quotes or backslashes inside.
     *
     * @param escapingCarets 2^n-1 carets for escaping the special chars
     */
    private fun caretEscape(s: String, quoteFlag: QuoteFlag, escapingCarets: String): String {
        val sb = StringBuilder().append(Q)
        quoteFlag.toggle()

        var lastPos = 0
        for (match in WIN_CARET_SPECIAL.findAll(s)) {
            quoteFlag.update(s, lastPos, match.range.first)
            sb.append(s, lastPos, match.range.first)

            if (!quoteFlag.isEnabled) sb.append(escapingCarets)
            sb.append(match.value)

            lastPos = match.range.last + 1
        }
        quoteFlag.update(s, lastPos, s.length)
        sb.append(s, lastPos, s.length)

        quoteFlag.toggle()
        return sb.append(Q).toString()
    }

    /**
     * Escape a parameter for passing it to a Windows application through CMD.EXE,
     * that is ^-escape + quote.
     *
     * @param escapingCarets 2^n-1 carets for escaping the special chars
     */
    private fun quoteEscape(s: String, quoteFlag: QuoteFlag, escapingCarets: String): String {
        val sb = StringBuilder()

        var lastPos = 0
        for (match in WIN_CARET_SPECIAL.findAll(s)) {
            quoteFlag.update(s, lastPos, match.range.first)
            appendQuoted(sb, s.substring(lastPos, match.range.first))

            var specialText = match.value
            val isCaret = specialText == "^"
            if (isCaret) specialText = escapingCarets + specialText // only a caret is escaped using carets
            if (isCaret == quoteFlag.isEnabled) {
                // a caret must be always outside quotes: close a quote temporarily, put a caret, reopen a quote
                // rest special chars are always inside: quote and append them as usual
                appendQuoted(sb, specialText)  // works for both cases
            } else {
                sb.append(specialText)
            }

            lastPos = match.range.last + 1
        }
        quoteFlag.update(s, lastPos, s.length)
        appendQuoted(sb, s.substring(lastPos))

        // JDK ProcessBuilder implementation on Windows checks each argument to contain whitespaces and encloses it in
        // double quotes unless it's already quoted. Since our escaping logic is more complicated, we may end up with
        // something like [^^"foo bar"], which is not a quoted string, strictly speaking; it would require additional
        // quotes from the JDK's point of view, which in turn ruins the quoting and caret state inside the string.
        //
        // Here, we prepend and/or append a [""] token (2 quotes to preserve the parity), if necessary, to make the result
        // look like a properly quoted string:
        //
        //     [^^"foo bar"] -> [""^^"foo bar"]  # starts and ends with quotes
        //
        if (!sb.isQuoted(Q) && sb.indexOfAny(" \t") >= 0) {
            if (sb[0] != Q) sb.insert(0, QQ)
            if (sb[sb.length - 1] != Q) sb.append(QQ)
        }

        return sb.toString()
    }

    /**
     * Appends the string to the buffer, quoting the former if necessary.
     */
    private fun appendQuoted(sb: StringBuilder, s: String) {
        if (s.isEmpty()) return

        val escaped = backslashEscapeQuotes(s)
        var quoted = if (WIN_CARET_SPECIAL.containsMatchIn(escaped)) quote(escaped, Q) else escaped

        // Can't just concatenate two quoted strings, like ["foo"] and ["bar"],
        // the two quotes inside would be treated as ["] upon unescaping, that is:
        //
        //   ["foo""bar"] -> [foo"bar]  # [""""] -> ["] (oops...)
        //
        val numTrailingBackslashes = removeClosingQuote(sb)
        if (numTrailingBackslashes < 0) {
            // sb was not quoted at its end
            sb.append(quoted)
        } else {
            quoted = quoted.unquoteString(Q)

            if (WIN_BACKSLASHES_PRECEDING_QUOTE.matches(quoted)) {
                // those trailing backslashes left in the buffer (if any) are going to precede a quote, double them
                repeat(numTrailingBackslashes) { sb.append('\\') }
            }

            sb.append(quoted).append(Q)
        }
    }

    /**
     * Backslash-escapes the double quotes in the string and wraps the result in quotes, if needed.
     *
     * An empty string yields an empty result: for example, a `@`-only cmd parameter is stripped to
     * its `@` prefix by the caller, which is then emitted alone, like in the original implementation.
     */
    private fun backslashEscapeQuotes(s: String): String {
        var result = WIN_BACKSLASHES_PRECEDING_QUOTE.replace(s) { it.groupValues[1] + it.groupValues[1] } // duplicate trailing backslashes and those preceding a double quote
            .replace("\"", "\\\"") // backslash-escape all double quotes

        if (result != s || WIN_QUOTE_SPECIAL.containsMatchIn(s)) {
            result = quote(result, Q)
        }

        return result
    }

    /**
     * If the buffer ends with a double-quoted token, "reopen" it by deleting the closing quote.
     * Returns -1 if the buffer doesn't end with a quotation (in this case it's left unmodified),
     * otherwise a number of trailing backslashes left in the buffer, if any.
     */
    private fun removeClosingQuote(sb: StringBuilder): Int {
        if (sb.length < 2 || sb[sb.length - 1] != Q) return -1

        // Strip the closing quote and halve the number of trailing backslashes (if any):
        // they no more precede a double quote, hence lose their special treatment during unescaping.
        sb.setLength(sb.length - 1)
        var numTrailingBackslashes = 0
        while (numTrailingBackslashes < sb.length && sb[sb.length - 1 - numTrailingBackslashes] == '\\') {
            numTrailingBackslashes++
        }
        sb.setLength(sb.length - numTrailingBackslashes)
        repeat(numTrailingBackslashes / 2) { sb.append('\\') }

        if (numTrailingBackslashes % 2 == 1) {
            // retreat, it was a backslash-escaped quote, restore it
            repeat(numTrailingBackslashes / 2 + 1) { sb.append('\\') }
            sb.append(Q)
            return -1
        }

        return numTrailingBackslashes / 2
    }

    private fun String.isWinShell(): Boolean = equals("cmd", ignoreCase = true) || equals("cmd.exe", ignoreCase = true)

    private fun String.isWinShellScript(): Boolean = endsWith(".cmd", ignoreCase = true) || endsWith(".bat", ignoreCase = true)

    private fun quote(s: String, ch: Char): String = if (!s.isQuoted(ch)) "$ch$s$ch" else s

    private fun CharSequence.isQuoted(ch: Char): Boolean = length >= 2 && this[0] == ch && this[length - 1] == ch

    /**
     * Counts the quote parity needed to ^-escape special chars on Windows properly.
     */
    private class QuoteFlag(private var enabled: Boolean) {
        fun toggle() {
            enabled = !enabled
        }

        val isEnabled: Boolean get() = enabled

        fun update(s: CharSequence, start: Int, end: Int) {
            // count all the quotes, no matter whether backslash-escaped or not
            enabled = enabled xor (s.subSequence(start, end).count { it == Q } % 2 != 0)
        }
    }
}

/**
 * Quotes the full [command] (the executable and its arguments) for the current platform.
 */
fun quoteForCurrentPlatform(command: List<String>): List<String> =
    CommandLineQuoting.toCommandLine(command.first(), command.drop(1), Platform.current())

/**
 * Converts the separators in the path to the platform-dependent form.
 */
private fun String.toSystemDependentName(separator: Char): String =
    if (separator == '/') replace('\\', '/') else replace('/', separator)

private fun CharSequence.indexOfAny(chars: String): Int {
    for (i in indices) {
        if (this[i] in chars) return i
    }
    return -1
}
