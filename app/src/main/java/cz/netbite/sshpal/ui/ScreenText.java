package cz.netbite.sshpal.ui;

import org.connectbot.terminal.PackedCells;
import org.connectbot.terminal.TerminalEmulator;
import org.connectbot.terminal.TerminalEmulatorImpl;
import org.connectbot.terminal.TerminalLine;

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
}
