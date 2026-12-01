package dev.nerix.restartcm.velocity;

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ServerConnection;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.api.scheduler.ScheduledTask;
import dev.nerix.restartcm.common.TimeUtil;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.title.Title;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * Один запущенный обратный отсчёт: набор серверов (и/или прокси), общий таймер, боссбар, title и чат.
 * Когда отсчёт дошёл до нуля — бэкендам уходит команда RESTART, а прокси (если выбран) выключается.
 *
 * <p>Что игрок видит в {target}:
 * <ul>
 *   <li>перезагружается всё (прокси и все серверы из velocity.toml) — «всего сервера»;</li>
 *   <li>его сервер и прокси — оба названия через запятую («Ванила, прокси»);</li>
 *   <li>только его сервер — русское название сервера;</li>
 *   <li>только прокси — «прокси».</li>
 * </ul>
 */
final class RestartJob {

    record Snapshot(int id, List<String> targets, int remaining, String reason) {
    }

    /** Игроки с одинаковым набором целей: у них один текст и один боссбар. */
    private record Group(String key, String label) {
    }

    private record Viewer(Player player, Group group, BossBar bar) {
    }

    private final RestartCMVelocity plugin;
    private final RestartManager manager;
    private final int id;
    /** ключ (имя в нижнем регистре) → имя сервера как в velocity.toml */
    private final Map<String, String> backends;
    /** ключ → русское название сервера (запомнено при запуске, чтобы не зависеть от связи в процессе) */
    private final Map<String, String> displays = new HashMap<>();
    /** ключи всех серверов из velocity.toml на момент запуска — нужны, чтобы понять, что перезагружается «всё» */
    private final Set<String> allKeys = new HashSet<>();
    private boolean proxy;
    private final String reason;
    private final int total;
    private int remaining;
    private final CommandSource initiator;

    private final Map<String, BossBar> bars = new HashMap<>();
    private final Map<String, String> barLabels = new HashMap<>();
    private final Map<UUID, Viewer> viewers = new HashMap<>();
    private ScheduledTask task;
    private boolean done;
    private boolean firstTick = true;

    RestartJob(RestartCMVelocity plugin, RestartManager manager, int id, Map<String, String> backends,
               boolean proxy, int seconds, String reason, CommandSource initiator) {
        this.plugin = plugin;
        this.manager = manager;
        this.id = id;
        this.backends = new LinkedHashMap<>(backends);
        this.proxy = proxy;
        this.reason = reason;
        this.total = Math.max(1, seconds);
        this.remaining = Math.max(0, seconds);
        this.initiator = initiator;

        for (Map.Entry<String, String> entry : this.backends.entrySet()) {
            String display = plugin.link().find(entry.getValue())
                    .map(BackendInfo::display)
                    .filter(name -> !name.isBlank())
                    .orElse(entry.getValue());
            displays.put(entry.getKey(), display);
        }
        for (RegisteredServer server : plugin.proxy().getAllServers()) {
            allKeys.add(server.getServerInfo().getName().toLowerCase(Locale.ROOT));
        }
    }

    // ------------------------------------------------------------------ жизненный цикл

    synchronized void begin() {
        task = plugin.proxy().getScheduler()
                .buildTask(plugin, this::tick)
                .repeat(1, TimeUnit.SECONDS)
                .schedule();
    }

    private synchronized void tick() {
        if (done) {
            return;
        }
        try {
            VelocityConfig config = plugin.config();
            refreshViewers(false);

            if (remaining <= 0) {
                notifyViewers(config, 0);   // отметка «0» (если есть в show-at / announce-at)
                finish();
                return;
            }

            updateBars(config);
            notifyViewers(config, remaining);
            remaining--;
        } catch (Exception e) {
            plugin.logger().error("Ошибка в обратном отсчёте #{}", id, e);
        }
    }

    private String fill(String template, String label, String time, String seconds) {
        return Text.fill(template, "{target}", label, "{time}", time, "{seconds}", seconds, "{reason}", reason);
    }

    private void updateBars(VelocityConfig config) {
        float progress = Math.max(0.0f, Math.min(1.0f, (float) remaining / (float) total));
        String time = TimeUtil.format(remaining);
        String seconds = String.valueOf(remaining);
        for (Map.Entry<String, String> entry : barLabels.entrySet()) {
            BossBar bar = bars.get(entry.getKey());
            if (bar == null) {
                continue;
            }
            bar.name(Text.color(fill(config.bossbarText(), entry.getValue(), time, seconds)));
            bar.progress(progress);
        }
    }

    private void notifyViewers(VelocityConfig config, int secondsLeft) {
        boolean first = firstTick;
        firstTick = false;
        boolean zero = secondsLeft <= 0;
        boolean finalPhase = zero || (config.titleFinalCountdown() > 0 && secondsLeft <= config.titleFinalCountdown());
        boolean titleNow = config.titleEnabled()
                && (first || config.titleShowAt().contains(secondsLeft) || (!zero && finalPhase));
        boolean chatNow = config.chatEnabled()
                && (first || config.chatAnnounceAt().contains(secondsLeft));
        if (!titleNow && !chatNow) {
            return;
        }

        String time = TimeUtil.format(secondsLeft);
        String seconds = String.valueOf(secondsLeft);
        for (Viewer viewer : viewers.values()) {
            String label = viewer.group().label();
            if (titleNow) {
                showTitle(viewer.player(), config, finalPhase, label, time, seconds);
            }
            if (chatNow) {
                String text = fill(config.chatText(), label, time, seconds);
                if (!text.isBlank()) {
                    viewer.player().sendMessage(Text.color(text));
                }
            }
        }
    }

    private void showTitle(Player player, VelocityConfig config, boolean finalPhase,
                           String label, String time, String seconds) {
        String main = fill(finalPhase ? config.titleFinalTitle() : config.titleTitle(), label, time, seconds);
        String sub = fill(finalPhase ? config.titleFinalSubtitle() : config.titleSubtitle(), label, time, seconds);
        if (main.isEmpty() && sub.isEmpty()) {
            return;
        }
        Title.Times times = finalPhase
                ? Title.Times.times(Duration.ZERO, Duration.ofMillis(950), Duration.ofMillis(50))
                : Title.Times.times(ticks(config.titleFadeIn()), ticks(config.titleStay()), ticks(config.titleFadeOut()));
        player.showTitle(Title.title(Text.color(main), Text.color(sub), times));
    }

    private static Duration ticks(int ticks) {
        return Duration.ofMillis(ticks * 50L);
    }

    /** Отсчёт дошёл до нуля: действуем. Вызывается под блокировкой из tick(). */
    private void finish() {
        done = true;
        if (task != null) {
            task.cancel();
        }
        hideViewers();

        VelocityConfig config = plugin.config();
        Component kick = Text.color(Text.fill(config.proxyKickMessage(),
                "{reason}", reason, "{target}", config.proxyName()));

        // Если выключается прокси — сперва аккуратно отключаем всех игроков
        if (proxy) {
            for (Player player : plugin.proxy().getAllPlayers()) {
                player.disconnect(kick);
            }
        }

        // Команда на каждый бэкенд
        for (Map.Entry<String, String> entry : backends.entrySet()) {
            String serverName = entry.getValue();
            boolean sent = plugin.link().sendRestart(serverName, reason);
            if (sent) {
                plugin.say(initiator, "sent", "{server}", serverName);
                plugin.logger().info("Команда перезагрузки отправлена на '{}'", serverName);
            } else {
                plugin.say(initiator, "send-failed", "{server}", serverName);
                plugin.logger().error("Не удалось отправить команду перезагрузки на '{}': нет связи", serverName);
            }
            manager.release(this, entry.getKey());
        }

        // И в самом конце — сам прокси
        if (proxy) {
            manager.release(this, RestartManager.PROXY_KEY);
            plugin.logger().info("Останавливаю прокси через {} мс", config.shutdownDelayMs());
            plugin.proxy().getScheduler()
                    .buildTask(plugin, () -> plugin.proxy().shutdown(kick))
                    .delay(config.shutdownDelayMs(), TimeUnit.MILLISECONDS)
                    .schedule();
        }
    }

    // ------------------------------------------------------------------ зрители

    /** Перераспределяет игроков по группам. При notifyDropped=true выбывшим из-за отмены пишет «отменено». */
    private void refreshViewers(boolean notifyDropped) {
        Map<UUID, Player> audience = new HashMap<>();
        Map<UUID, Group> groups = new HashMap<>();
        Map<UUID, Player> online = new HashMap<>();
        for (Player player : plugin.proxy().getAllPlayers()) {
            online.put(player.getUniqueId(), player);
            Group group = groupFor(player);
            if (group != null) {
                audience.put(player.getUniqueId(), player);
                groups.put(player.getUniqueId(), group);
            }
        }

        VelocityConfig config = plugin.config();
        Iterator<Map.Entry<UUID, Viewer>> iterator = viewers.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<UUID, Viewer> entry = iterator.next();
            Viewer viewer = entry.getValue();
            Player current = audience.get(entry.getKey());
            Group group = groups.get(entry.getKey());
            if (current == null || current != viewer.player() || !viewer.group().equals(group)) {
                if (viewer.bar() != null) {
                    viewer.player().hideBossBar(viewer.bar());
                }
                iterator.remove();
                // «Отменено» пишем только тем, кого отмена реально коснулась и кто ещё на прокси
                if (notifyDropped && group == null && online.get(entry.getKey()) == viewer.player()) {
                    viewer.player().clearTitle();
                    String message = config.chatCancelled();
                    if (!message.isBlank()) {
                        viewer.player().sendMessage(Text.color(message));
                    }
                }
            }
        }

        barLabels.clear();
        for (Map.Entry<UUID, Player> entry : audience.entrySet()) {
            Group group = groups.get(entry.getKey());
            if (!viewers.containsKey(entry.getKey())) {
                BossBar bar = config.bossbarEnabled()
                        ? bars.computeIfAbsent(group.key(), key -> BossBar.bossBar(
                                Component.empty(), 1.0f, config.bossbarColor(), config.bossbarOverlay()))
                        : null;
                if (bar != null) {
                    entry.getValue().showBossBar(bar);
                }
                viewers.put(entry.getKey(), new Viewer(entry.getValue(), group, bar));
            }
            barLabels.put(group.key(), group.label());
        }
    }

    private void hideViewers() {
        for (Viewer viewer : viewers.values()) {
            if (viewer.bar() != null) {
                viewer.player().hideBossBar(viewer.bar());
            }
        }
        viewers.clear();
    }

    /** Перезагружается ли всё: прокси и каждый сервер из velocity.toml. */
    private boolean isWhole() {
        return proxy && backends.keySet().containsAll(allKeys);
    }

    /** К какой группе относится игрок, либо null, если перезагрузка его не касается. */
    private Group groupFor(Player player) {
        String serverKey = serverKeyOf(player);
        boolean serverTargeted = serverKey != null && backends.containsKey(serverKey);
        if (!proxy && !serverTargeted) {
            return null;
        }
        VelocityConfig config = plugin.config();
        if (isWhole()) {
            return new Group("*", config.allName());
        }
        List<String> names = new ArrayList<>(2);
        StringBuilder key = new StringBuilder();
        if (serverTargeted) {
            names.add(displays.getOrDefault(serverKey, backends.get(serverKey)));
            key.append("s:").append(serverKey);
        }
        if (proxy) {
            names.add(config.proxyName());
            key.append("+proxy");
        }
        return new Group(key.toString(), String.join(", ", names));
    }

    private static String serverKeyOf(Player player) {
        Optional<ServerConnection> connection = player.getCurrentServer();
        return connection.map(c -> c.getServerInfo().getName().toLowerCase(Locale.ROOT)).orElse(null);
    }

    // ------------------------------------------------------------------ отмена и информация

    /** Убирает одну цель из отсчёта. Если целей не осталось — отсчёт завершается. */
    synchronized boolean removeTarget(String key) {
        if (done) {
            return false;
        }
        boolean removed;
        if (RestartManager.PROXY_KEY.equals(key)) {
            removed = proxy;
            proxy = false;
        } else {
            removed = backends.remove(key) != null;
        }
        if (!removed) {
            return false;
        }
        manager.release(this, key);

        refreshViewers(true);

        if (backends.isEmpty() && !proxy) {
            done = true;
            if (task != null) {
                task.cancel();
            }
        }
        return true;
    }

    synchronized int cancelAll() {
        if (done) {
            return 0;
        }
        int count = backends.size() + (proxy ? 1 : 0);
        for (String key : new ArrayList<>(backends.keySet())) {
            removeTarget(key);
        }
        if (proxy) {
            removeTarget(RestartManager.PROXY_KEY);
        }
        return count;
    }

    /** Остановка без уведомлений (выключение прокси). */
    synchronized void abort() {
        if (done) {
            return;
        }
        done = true;
        if (task != null) {
            task.cancel();
        }
        hideViewers();
        for (String key : backends.keySet()) {
            manager.release(this, key);
        }
        if (proxy) {
            manager.release(this, RestartManager.PROXY_KEY);
        }
    }

    synchronized Snapshot snapshot() {
        List<String> names = new ArrayList<>(backends.values());
        if (proxy) {
            names.add(plugin.config().proxyName());
        }
        return new Snapshot(id, names, remaining, reason);
    }
}
