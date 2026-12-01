package dev.nerix.restartcm.velocity;

import org.slf4j.Logger;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Velocity требует, чтобы id плагина был в нижнем регистре, и по умолчанию даёт папку plugins/restartcm.
 * Нам нужна красивая папка plugins/RestartCM — выбираем её сами и аккуратно переносим старую.
 */
final class DataFolder {

    static final String NAME = "RestartCM";

    private DataFolder() {
    }

    static Path resolve(Path velocityDirectory, Logger logger) {
        Path plugins = velocityDirectory.toAbsolutePath().getParent();
        if (plugins == null) {
            return velocityDirectory;
        }
        Path target = plugins.resolve(NAME);
        try {
            Path exact = null;
            Path wrongCase = null;
            try (DirectoryStream<Path> stream = Files.newDirectoryStream(plugins)) {
                for (Path entry : stream) {
                    String name = entry.getFileName().toString();
                    if (!name.equalsIgnoreCase(NAME) || !Files.isDirectory(entry)) {
                        continue;
                    }
                    if (name.equals(NAME)) {
                        exact = entry;
                    } else {
                        wrongCase = entry;
                    }
                }
            }

            if (wrongCase != null && exact == null) {
                // Только старая папка (restartcm). Переименовываем через временное имя — так работает и на Windows.
                Path temp = plugins.resolve(NAME + ".rename-tmp");
                Files.move(wrongCase, temp);
                Files.move(temp, target);
                logger.info("Папка плагина переименована: {} → {}", wrongCase.getFileName(), NAME);
            } else if (wrongCase != null) {
                // Обе папки существуют (файловая система учитывает регистр): забираем конфиг и убираем пустую старую
                Path oldConfig = wrongCase.resolve("config.yml");
                Path newConfig = exact.resolve("config.yml");
                if (Files.exists(oldConfig) && Files.notExists(newConfig)) {
                    Files.move(oldConfig, newConfig);
                    logger.info("config.yml перенесён из {} в {}", wrongCase.getFileName(), NAME);
                }
                try {
                    Files.deleteIfExists(wrongCase);
                } catch (IOException ignored) {
                    // старая папка не пуста — оставляем как есть
                }
            }
        } catch (IOException e) {
            logger.warn("Не удалось переименовать папку плагина в {} ({}), использую {}",
                    NAME, e.getMessage(), velocityDirectory.getFileName());
            return velocityDirectory;
        }
        return target;
    }
}
