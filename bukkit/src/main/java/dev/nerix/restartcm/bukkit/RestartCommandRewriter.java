package dev.nerix.restartcm.bukkit;

import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.server.ServerCommandEvent;

/**
 * В автономном режиме перенаправляет «/restart» на нашу команду.
 * Без этого «/restart» выполнился бы встроенной командой Spigot/Paper (она занимает это имя раньше плагинов).
 */
final class RestartCommandRewriter implements Listener {

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onPlayerCommand(PlayerCommandPreprocessEvent event) {
        String message = event.getMessage();
        if (message.length() < 2) {
            return;
        }
        String rewritten = rewrite(message.substring(1));
        if (rewritten != null) {
            event.setMessage("/" + rewritten);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onConsoleCommand(ServerCommandEvent event) {
        String command = event.getCommand();
        boolean slash = command.startsWith("/");
        String rewritten = rewrite(slash ? command.substring(1) : command);
        if (rewritten != null) {
            event.setCommand(slash ? "/" + rewritten : rewritten);
        }
    }

    /** «restart 5m текст» → «restartcm:restart 5m текст»; для остальных команд null. */
    static String rewrite(String command) {
        String trimmed = command.trim();
        int space = trimmed.indexOf(' ');
        String label = space < 0 ? trimmed : trimmed.substring(0, space);
        if (!label.equalsIgnoreCase("restart")) {
            return null;
        }
        String rest = space < 0 ? "" : trimmed.substring(space);
        return "restartcm:restart" + rest;
    }
}
