package cz.netbite.sshpal.ui;

import org.connectbot.terminal.PackedCells;
import org.connectbot.terminal.TerminalEmulator;
import org.connectbot.terminal.TerminalEmulatorImpl;
import org.connectbot.terminal.TerminalLine;
import org.connectbot.terminal.TerminalLinkOccurrence;
import org.connectbot.terminal.TerminalLinkRange;
import org.connectbot.terminal.TerminalSnapshot;
import org.connectbot.terminal.TerminalUrlSource;
import org.connectbot.terminal.UrlDetectionKt;

import java.util.ArrayList;
import java.util.List;

/** Reads the visible screen. Written in Java because the library keeps it internal to its own Kotlin module. */
final class ScreenText {
    private ScreenText() {}

    private static PackedCells row(TerminalEmulator emulator, int row) {
        if (!(emulator instanceof TerminalEmulatorImpl)) return null;
        List<TerminalLine> lines = ((TerminalEmulatorImpl) emulator).getSnapshot$lib().getValue().getLines();
        return row >= 0 && row < lines.size() ? lines.get(row).getCells() : null;
    }

    /** The text of the cells from..to, both included. */
    static String text(TerminalEmulator emulator, int row, int from, int to) {
        PackedCells cells = row(emulator, row);
        if (cells == null) return "";
        int start = Math.max(0, Math.min(from, cells.getSize()));
        return cells.text(start, Math.max(start, Math.min(to + 1, cells.getSize()))).replace('\0', ' ');
    }

    /** One character for every cell. */
    static String columns(TerminalEmulator emulator, int row) {
        PackedCells cells = row(emulator, row);
        return cells == null ? "" : cells.columnText();
    }

    /** Marked links and plain addresses of the visible screen, or with everything the library keeps above it. */
    static List<FoundLink> links(TerminalEmulator emulator, boolean history) {
        List<FoundLink> found = new ArrayList<>();
        if (!(emulator instanceof TerminalEmulatorImpl)) return found;
        TerminalSnapshot snapshot = ((TerminalEmulatorImpl) emulator).getSnapshot$lib().getValue();
        List<TerminalLine> lines = new ArrayList<>();
        if (history) lines.addAll(snapshot.getScrollback());
        lines.addAll(snapshot.getLines());
        for (TerminalLinkOccurrence link : UrlDetectionKt.resolveTerminalLinks(lines, true, true, false)) {
            List<Span> spans = new ArrayList<>();
            List<Integer> gaps = new ArrayList<>();
            StringBuilder text = new StringBuilder();
            String edge = "";
            for (TerminalLinkRange r : link.getRanges()) {
                PackedCells cells = lines.get(r.getRow()).getCells();
                spans.add(new Span(r.getRow(), r.getStart(), r.getEnd()));
                gaps.add(gap(cells.columnText(), r.getEnd()));
                edge = r.getEnd() == cells.getSize() - 1 ? cells.text(r.getEnd(), cells.getSize()).replace("\0", "").trim() : "";
                text.append(cells.text(r.getStart(), Math.min(r.getEnd(), cells.getSize())));
            }
            found.add(new FoundLink(link.getUrl(), link.getSource() instanceof TerminalUrlSource.Osc8, spans, text.toString().replace("\0", ""), gaps, next(lines, spans.get(spans.size() - 1)), edge));
        }
        return found;
    }

    private static final String BORDERS = "\u2502\u2503\u2551|";

    /** Empty cells between the end of an address and the edge of its pane; many when something else stands there. */
    private static int gap(String row, int from) {
        int at = from;
        while (at < row.length() && (row.charAt(at) == ' ' || row.charAt(at) == '\0')) at++;
        return at == row.length() || BORDERS.indexOf(row.charAt(at)) >= 0 ? at - from : 1000;
    }

    /** What the row below begins with, in the same pane, if it could be the rest of an address. */
    private static String next(List<TerminalLine> lines, Span last) {
        if (last.getRow() + 1 >= lines.size()) return "";
        String above = lines.get(last.getRow()).getCells().columnText();
        String row = lines.get(last.getRow() + 1).getCells().columnText();
        int at = Math.min(last.getFrom(), row.length());
        while (at > 0 && BORDERS.indexOf(row.charAt(at - 1)) < 0) at--;
        // A line of the program's own drawing is no edge of a pane.
        if (at > 0 && (at > above.length() || BORDERS.indexOf(above.charAt(at - 1)) < 0)) return "";
        while (at < row.length() && (row.charAt(at) == ' ' || row.charAt(at) == '\0')) at++;
        int end = at;
        while (end < row.length() && UrlDetectionKt.isUrlSafe(row.charAt(end))) end++;
        return row.substring(at, end);
    }
}
