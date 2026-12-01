package dev.nerix.restartcm.velocity;

import com.velocitypowered.api.command.CommandSource;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/** Учёт активных отсчётов. Каждая цель (сервер или прокси) может быть только в одном отсчёте. */
final class RestartManager {

    /** Внутренний ключ прокси (не пересекается с именами серверов — '#' в них недопустим). */
    static final String PROXY_KEY = "#proxy";

    private final RestartCMVelocity plugin;
    private final Map<String, RestartJob> byTarget = new ConcurrentHashMap<>();
    private final AtomicInteger ids = new AtomicInteger();

    RestartManager(RestartCMVelocity plugin) {
        this.plugin = plugin;
    }

    boolean isBusy(String key) {
        return byTarget.containsKey(key);
    }

    /**
     * @param backends ключ (имя в нижнем регистре) → имя сервера как в velocity.toml
     * @return запущенный отсчёт, либо null, если какая-то цель уже занята
     */
    synchronized RestartJob start(Map<String, String> backends, boolean proxy, int seconds,
                                  String reason, CommandSource initiator) {
        List<String> keys = new ArrayList<>(backends.keySet());
        if (proxy) {
            keys.add(PROXY_KEY);
        }
        for (String key : keys) {
            if (byTarget.containsKey(key)) {
                return null;
            }
        }
        RestartJob job = new RestartJob(plugin, this, ids.incrementAndGet(), backends, proxy, seconds, reason, initiator);
        for (String key : keys) {
            byTarget.put(key, job);
        }
        job.begin();
        return job;
    }

    void release(RestartJob job, String key) {
        byTarget.remove(key, job);
    }

    /** @param keys цели для отмены, либо null — отменить всё */
    int cancel(Set<String> keys) {
        int count = 0;
        if (keys == null) {
            for (RestartJob job : jobs()) {
                count += job.cancelAll();
            }
        } else {
            for (String key : keys) {
                RestartJob job = byTarget.get(key);
                if (job != null && job.removeTarget(key)) {
                    count++;
                }
            }
        }
        return count;
    }

    List<RestartJob.Snapshot> snapshots() {
        List<RestartJob.Snapshot> out = new ArrayList<>();
        for (RestartJob job : jobs()) {
            out.add(job.snapshot());
        }
        out.sort(Comparator.comparingInt(RestartJob.Snapshot::id));
        return out;
    }

    boolean hasJobs() {
        return !byTarget.isEmpty();
    }

    /** Тихо останавливает всё (выключение прокси). */
    void shutdown() {
        for (RestartJob job : jobs()) {
            job.abort();
        }
    }

    private Set<RestartJob> jobs() {
        return new LinkedHashSet<>(byTarget.values());
    }
}
