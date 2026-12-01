package dev.nerix.restartcm.velocity;

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import dev.nerix.restartcm.common.TimeUtil;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.TreeSet;

/** /restart, /restarting, /перезагрузка */
final class RestartCommand implements SimpleCommand {

    static final String PERMISSION = "restartcm.use";
    static final String PERMISSION_RELOAD = "restartcm.reload";

    private static final List<String> SUBCOMMANDS = List.of("help", "status", "reload", "cancel");
    private static final List<String> TIME_HINTS = List.of("10s", "30s", "1m", "2m", "5m", "10m", "30m", "1h");

    private final RestartCMVelocity plugin;

    RestartCommand(RestartCMVelocity plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean hasPermission(Invocation invocation) {
        return invocation.source().hasPermission(PERMISSION);
    }

    @Override
    public void execute(Invocation invocation) {
        CommandSource source = invocation.source();
        String[] args = invocation.arguments();

        if (args.length == 0) {
            usage(source);
            return;
        }
        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "help", "?" -> usage(source);
            case "status", "статус" -> status(source);
            case "reload" -> reload(source);
            case "cancel", "отмена" -> cancel(source, args);
            default -> start(source, args);
        }
    }

    // ------------------------------------------------------------------ /restart <цели> [время] [причина]

    private void start(CommandSource source, String[] args) {
        VelocityConfig config = plugin.config();

        // 1. Цели
        Map<String, String> backends = new LinkedHashMap<>();
        boolean wantProxy = false;
        boolean problems = false;

        for (String raw : args[0].split(",")) {
            String token = raw.trim();
            if (token.isEmpty()) {
                continue;
            }
            switch (token.toLowerCase(Locale.ROOT)) {
                case "proxy", "velocity", "прокси" -> wantProxy = true;
                case "all", "все", "*" -> {
                    wantProxy = true;
                    addAllBackends(backends);
                }
                case "backends", "бэкенды" -> addAllBackends(backends);
                default -> {
                    Optional<RegisteredServer> server = plugin.proxy().getServer(token);
                    if (server.isPresent()) {
                        String name = server.get().getServerInfo().getName();
                        backends.put(name.toLowerCase(Locale.ROOT), name);
                    } else {
                        plugin.say(source, "unknown-server", "{server}", token, "{list}", serverList());
                        problems = true;
                    }
                }
            }
        }

        // 2. Время и причина: «/restart lobby 5m Обновление» или «/restart lobby Обновление»
        int seconds = config.defaultTime();
        int reasonFrom = 1;
        if (args.length > 1) {
            OptionalInt parsed = TimeUtil.parse(args[1]);
            if (parsed.isPresent()) {
                seconds = parsed.getAsInt();
                reasonFrom = 2;
            }
        }
        if (seconds > config.maxTime()) {
            plugin.say(source, "time-too-long", "{max}", TimeUtil.format(config.maxTime()));
            return;
        }
        String reason = reasonFrom < args.length
                ? String.join(" ", Arrays.copyOfRange(args, reasonFrom, args.length))
                : config.defaultReason();
        if (reason.length() > 200) {
            reason = reason.substring(0, 200);
        }

        // 3. Проверки: плагин на бэкенде есть? сервер свободен?
        Map<String, String> ready = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : backends.entrySet()) {
            if (!plugin.link().isConnected(entry.getValue())) {
                plugin.say(source, "plugin-missing", "{server}", entry.getValue());
                problems = true;
            } else if (plugin.manager().isBusy(entry.getKey())) {
                plugin.say(source, "already-scheduled", "{server}", entry.getValue());
                problems = true;
            } else {
                ready.put(entry.getKey(), entry.getValue());
            }
        }
        if (wantProxy && plugin.manager().isBusy(RestartManager.PROXY_KEY)) {
            plugin.say(source, "already-scheduled", "{server}", config.proxyName());
            problems = true;
            wantProxy = false;
        }

        if (problems && config.strict()) {
            plugin.say(source, "strict-abort");
            return;
        }
        if (ready.isEmpty() && !wantProxy) {
            plugin.say(source, "nothing-to-restart");
            return;
        }

        // 4. Поехали
        RestartJob job = plugin.manager().start(ready, wantProxy, seconds, reason, source);
        if (job == null) {
            plugin.say(source, "already-scheduled", "{server}", String.join(", ", ready.values()));
            return;
        }
        List<String> targets = new ArrayList<>(ready.values());
        if (wantProxy) {
            targets.add(config.proxyName());
        }
        plugin.say(source, "started",
                "{targets}", String.join(", ", targets),
                "{time}", TimeUtil.format(seconds),
                "{reason}", reason);
        plugin.logger().info("Перезагрузка [{}] через {} ({}) — запустил {}",
                String.join(", ", targets), TimeUtil.format(seconds), reason, describe(source));
    }

    // ------------------------------------------------------------------ cancel / status / reload / help

    private void cancel(CommandSource source, String[] args) {
        Set<String> keys = null; // null = всё
        if (args.length >= 2) {
            Set<String> parsed = new LinkedHashSet<>();
            boolean all = false;
            for (String raw : args[1].split(",")) {
                String token = raw.trim();
                if (token.isEmpty()) {
                    continue;
                }
                switch (token.toLowerCase(Locale.ROOT)) {
                    case "all", "все", "*" -> all = true;
                    case "proxy", "velocity", "прокси" -> parsed.add(RestartManager.PROXY_KEY);
                    default -> {
                        Optional<RegisteredServer> server = plugin.proxy().getServer(token);
                        parsed.add(server.map(s -> s.getServerInfo().getName()).orElse(token).toLowerCase(Locale.ROOT));
                    }
                }
            }
            if (!all) {
                keys = parsed;
            }
        }
        int count = plugin.manager().cancel(keys);
        if (count > 0) {
            plugin.say(source, "cancel-done", "{count}", String.valueOf(count));
            plugin.logger().info("Отсчёт отменён ({} целей) — {}", count, describe(source));
        } else {
            plugin.say(source, "cancel-none");
        }
    }

    private void status(CommandSource source) {
        VelocityConfig config = plugin.config();
        source.sendMessage(Text.color(config.message("status-header")));

        List<RegisteredServer> servers = new ArrayList<>(plugin.proxy().getAllServers());
        servers.sort(Comparator.comparing((RegisteredServer s) -> s.getServerInfo().getName(), String.CASE_INSENSITIVE_ORDER));
        for (RegisteredServer server : servers) {
            String name = server.getServerInfo().getName();
            Optional<BackendInfo> backend = plugin.link().find(name);
            if (backend.isPresent()) {
                source.sendMessage(Text.color(Text.fill(config.message("status-ok"),
                        "{server}", name, "{display}", backend.get().display(),
                        "{platform}", backend.get().platform(), "{version}", backend.get().version())));
            } else {
                source.sendMessage(Text.color(Text.fill(config.message("status-missing"), "{server}", name)));
            }
        }

        List<RestartJob.Snapshot> jobs = plugin.manager().snapshots();
        if (jobs.isEmpty()) {
            source.sendMessage(Text.color(config.message("status-no-jobs")));
            return;
        }
        source.sendMessage(Text.color(config.message("status-jobs-header")));
        for (RestartJob.Snapshot job : jobs) {
            source.sendMessage(Text.color(Text.fill(config.message("status-job"),
                    "{id}", String.valueOf(job.id()),
                    "{targets}", String.join(", ", job.targets()),
                    "{time}", TimeUtil.format(job.remaining()),
                    "{reason}", job.reason())));
        }
    }

    private void reload(CommandSource source) {
        if (!source.hasPermission(PERMISSION_RELOAD)) {
            plugin.say(source, "no-permission");
            return;
        }
        try {
            plugin.reloadConfig();
            plugin.say(source, "reload-done");
        } catch (IOException | RuntimeException e) {
            plugin.say(source, "reload-failed", "{error}", String.valueOf(e.getMessage()));
        }
    }

    private void usage(CommandSource source) {
        plugin.sayLines(source, "usage", "{default}", TimeUtil.format(plugin.config().defaultTime()));
    }

    // ------------------------------------------------------------------ подсказки (Tab)

    @Override
    public List<String> suggest(Invocation invocation) {
        String[] args = invocation.arguments();

        if (args.length <= 1) {
            String current = args.length == 0 ? "" : args[0];
            List<String> out = new ArrayList<>();
            if (!current.contains(",")) {
                for (String sub : SUBCOMMANDS) {
                    if (sub.startsWith(current.toLowerCase(Locale.ROOT))) {
                        out.add(sub);
                    }
                }
            }
            out.addAll(suggestTargets(current));
            return out;
        }

        String first = args[0].toLowerCase(Locale.ROOT);
        if (first.equals("cancel") || first.equals("отмена")) {
            return args.length == 2 ? suggestTargets(args[1]) : List.of();
        }
        if (args.length == 2 && !SUBCOMMANDS.contains(first)) {
            List<String> out = new ArrayList<>();
            for (String hint : TIME_HINTS) {
                if (hint.startsWith(args[1].toLowerCase(Locale.ROOT))) {
                    out.add(hint);
                }
            }
            return out;
        }
        return List.of();
    }

    /** Подсказки для списка через запятую: «lobby,va» → «lobby,vanilla». */
    private List<String> suggestTargets(String current) {
        int comma = current.lastIndexOf(',');
        String head = comma >= 0 ? current.substring(0, comma + 1) : "";
        String tail = current.substring(comma + 1).toLowerCase(Locale.ROOT);

        Set<String> used = new HashSet<>();
        if (!head.isEmpty()) {
            for (String part : head.split(",")) {
                used.add(part.trim().toLowerCase(Locale.ROOT));
            }
        }

        Set<String> candidates = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for (RegisteredServer server : plugin.proxy().getAllServers()) {
            candidates.add(server.getServerInfo().getName());
        }
        candidates.add("proxy");
        candidates.add("all");
        candidates.add("backends");

        List<String> out = new ArrayList<>();
        for (String candidate : candidates) {
            String lower = candidate.toLowerCase(Locale.ROOT);
            if (!used.contains(lower) && lower.startsWith(tail)) {
                out.add(head + candidate);
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ helpers

    private void addAllBackends(Map<String, String> into) {
        for (RegisteredServer server : plugin.proxy().getAllServers()) {
            String name = server.getServerInfo().getName();
            into.put(name.toLowerCase(Locale.ROOT), name);
        }
    }

    private String serverList() {
        Set<String> names = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for (RegisteredServer server : plugin.proxy().getAllServers()) {
            names.add(server.getServerInfo().getName());
        }
        return names.isEmpty() ? "-" : String.join(", ", names);
    }

    private static String describe(CommandSource source) {
        return source instanceof com.velocitypowered.api.proxy.Player player ? player.getUsername() : "консоль";
    }
}
