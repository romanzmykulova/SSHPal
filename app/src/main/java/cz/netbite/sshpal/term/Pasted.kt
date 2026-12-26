package cz.netbite.sshpal.term

/**
 * Text that somebody else may have written, on its way into the terminal: tabs and line breaks stay, every other
 * control character goes. An Escape in it could end the shell's paste protection, and the rest would run at once.
 */
fun harmless(text: String): String =
    text.replace("\r\n", "\n").replace('\r', '\n').filterNot { it.isISOControl() && it != '\n' && it != '\t' }
