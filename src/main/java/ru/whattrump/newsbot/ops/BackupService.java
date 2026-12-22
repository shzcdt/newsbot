package ru.whattrump.newsbot.ops;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import ru.whattrump.newsbot.config.AppProperties;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/** Ежедневный бэкап: атомарный VACUUM INTO, хранить последние N копий */
@Service
public class BackupService {

    private static final Logger log = LoggerFactory.getLogger(BackupService.class);

    private final JdbcTemplate jdbc;
    private final AppProperties props;

    public BackupService(JdbcTemplate jdbc, AppProperties props) {
        this.jdbc = jdbc;
        this.props = props;
    }

    @Scheduled(cron = "${app.backup-cron}", zone = "${app.timezone}")
    public void backup() {
        try {
            Path dir = Path.of(props.backup().dir());
            Files.createDirectories(dir);
            String stamp = LocalDateTime.now(ZoneId.of(props.timezone()))
                    .format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmm"));
            Path target = dir.resolve("newsbot-" + stamp + ".db");
            Files.deleteIfExists(target);
            jdbc.execute("VACUUM INTO '" + target + "'");
            prune(dir);
            log.info("Бэкап создан: {}", target);
        } catch (Exception e) {
            log.warn("Бэкап не удался: {}", e.getMessage());
        }
    }

    private void prune(Path dir) throws Exception {
        List<Path> files;
        try (Stream<Path> s = Files.list(dir)) {
            files = s.filter(p -> p.getFileName().toString().endsWith(".db"))
                    .sorted(Comparator.reverseOrder())
                    .toList();
        }
        for (int i = props.backup().keep(); i < files.size(); i++) {
            Files.deleteIfExists(files.get(i));
        }
    }
}
