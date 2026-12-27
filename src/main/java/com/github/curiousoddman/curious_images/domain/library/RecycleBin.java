package com.github.curiousoddman.curious_images.domain.library;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.awt.Desktop;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

/**
 * The OS recycle bin.
 * <p>
 * {@link #isAvailableFor} matters on Windows: {@link Desktop#moveToTrash} asks the shell to delete
 * without any confirmation, so on a drive that has no recycle bin (network share, most removable
 * drives) it destroys the file without a word. Only local fixed drives are treated as having one.
 */
@Slf4j
@Component
public class RecycleBin {
    private static final int DRIVE_FIXED = 3;

    public boolean isAvailableFor(Path file) {
        if (!Desktop.isDesktopSupported() || !Desktop.getDesktop()
                                                     .isSupported(Desktop.Action.MOVE_TO_TRASH)) {
            return false;
        }
        if (!System.getProperty("os.name")
                   .startsWith("Windows")) {
            return true;
        }
        Path root = file.toAbsolutePath()
                        .getRoot();
        if (root == null || root.toString()
                                .startsWith("\\\\")) {
            return false;
        }
        return driveType(root.toString()) == DRIVE_FIXED;
    }

    public boolean moveToBin(Path file) {
        return Desktop.getDesktop()
                      .moveToTrash(file.toFile());
    }

    private static int driveType(String root) {
        try (Arena arena = Arena.ofConfined()) {
            Linker linker = Linker.nativeLinker();
            MethodHandle getDriveType = linker.downcallHandle(
                    SymbolLookup.libraryLookup("kernel32", arena)
                                .findOrThrow("GetDriveTypeW"),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
            MemorySegment path = arena.allocateFrom(root, StandardCharsets.UTF_16LE);
            return (int) getDriveType.invokeExact(path);
        } catch (Throwable e) {
            log.warn("Could not determine the drive type of {}", root, e);
            return 0; // unknown: treated as having no recycle bin, so the user is asked
        }
    }
}
