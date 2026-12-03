package dev.grach.lumafind;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

final class LocalFiles {
    private LocalFiles() {}

    static boolean write(Path path, String data) {
        try {
            Files.createDirectories(path.getParent());
            Path file = path.resolveSibling(path.getFileName() + ".tmp");
            Files.writeString(file, data);
            try {
                Files.move(file, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(file, path, StandardCopyOption.REPLACE_EXISTING);
            }
            return true;
        } catch (IOException e) {
            LumaFind.LOG.warn("Could not save {}", path.getFileName(), e);
            return false;
        }
    }
}
