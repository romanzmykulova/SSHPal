package cz.netbite.sshpal

import cz.netbite.sshpal.term.CleanText
import cz.netbite.sshpal.term.Passage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CleanTextTest {
    /** Drawn after the public pictures of Claude Code, 46 cells wide. */
    private val screen = """
        ❯ The CSV import breaks on ž and ř. Find out why.

        ● I will read the importer first, because the
          error comes from the place where the lines
          are converted.

        ● Read(src/Import/CsvReader.php)
          ⎿  Read 142 lines

        ● The file was read as Latin-1. Two things
          follow:

          1. Lines are converted twice, which breaks
             every letter outside of ASCII.
          2. The test does not notice.
          3. Short.

          The change is small:

          ${'$'}row = mb_convert_encoding(${'$'}line, "UTF-8");
          return ${'$'}row;

          ┌──────┬───────┐
          │ file │ lines │
          └──────┴───────┘

        ✻ Pondering… (12s · ↑ 1.2k tokens)

        ──────────────────────────────────────────────
        ❯ half a mess
        ──────────────────────────────────────────────
          ? for shortcuts
    """.trimIndent()

    @Test fun joinsSentencesAndKeepsCode() = assertEquals(
        listOf(
            Passage("❯ The CSV import breaks on ž and ř. Find out why.", false),
            Passage("I will read the importer first, because the error comes from the place where the lines are converted.", false),
            Passage("Read(src/Import/CsvReader.php)\n     Read 142 lines", true),
            Passage("The file was read as Latin-1. Two things follow:", false),
            Passage("1. Lines are converted twice, which breaks every letter outside of ASCII.\n2. The test does not notice.\n3. Short.", false),
            Passage("The change is small:", false),
            Passage("\$row = mb_convert_encoding(\$line, \"UTF-8\");\nreturn \$row;\n\n┌──────┬───────┐\n│ file │ lines │\n└──────┴───────┘", true),
        ),
        CleanText.of(screen, 46),
    )

    @Test fun aWideWindowHasNothingToJoin() =
        assertEquals(listOf(Passage("one\ntwo\nthree", false)), CleanText.of("● one\n  two\n  three", 120))

    @Test fun losesNoWordOfUnknownOutput() {
        val odd = "total 12\ndrwxr-xr-x  2 user user 4096 a\nfoo: bar\n\n    indented a bit\n│ left │\n"
        val said = CleanText.of(odd, 60).joinToString("\n") { it.text }
        for (word in odd.split(Regex("\\s+")).filter { it.isNotBlank() && it != "│" }) assertTrue(word, word in said)
    }
}
