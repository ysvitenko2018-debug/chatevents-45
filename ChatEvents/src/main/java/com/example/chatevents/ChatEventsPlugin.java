package com.example.chatevents;

import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.*;

/** Автоматичні івенти в чаті: приклади та загадки. Нагорода видається командами від консолі. */
public class ChatEventsPlugin extends JavaPlugin implements Listener, CommandExecutor {

    private static class Active {
        final Set<String> answers = new HashSet<>();
        String display;
        double reward;
        BukkitTask timeout;
    }

    private record Riddle(String question, List<String> answers) {}

    private final Random random = new Random();
    private BukkitTask loopTask;
    private volatile Active active;

    private boolean enabled;
    private int answerSeconds;
    private int minPlayers;
    private double rewardMin;
    private double rewardMax;
    private String rewardText;
    private List<String> rewardCommands;
    private List<String> types;
    private final List<Riddle> riddles = new ArrayList<>();

    @Override
    public void onEnable() {
        saveDefaultConfig();
        Bukkit.getPluginManager().registerEvents(this, this);
        Objects.requireNonNull(getCommand("chatevent")).setExecutor(this);
        load();
    }

    // ---------- Налаштування та запуск ----------

    private void load() {
        if (loopTask != null) loopTask.cancel();
        loopTask = null;

        var cfg = getConfig();
        enabled = cfg.getBoolean("enabled", true);
        int interval = Math.max(10, cfg.getInt("interval-seconds", 600));
        answerSeconds = Math.max(5, cfg.getInt("answer-time-seconds", 30));
        minPlayers = Math.max(1, cfg.getInt("min-players", 1));
        rewardMin = cfg.getDouble("reward-min", 20.0);
        rewardMax = Math.max(rewardMin, cfg.getDouble("reward-max", 50.0));
        rewardText = cfg.getString("reward-text", "$%amount%");
        rewardCommands = cfg.getStringList("reward-commands");
        types = cfg.getStringList("types");
        if (types.isEmpty()) types = List.of("math", "riddle");

        riddles.clear();
        for (Map<?, ?> m : cfg.getMapList("riddles")) {
            Object q = m.get("q");
            Object a = m.get("a");
            if (q == null || a == null) continue;
            List<String> answers = new ArrayList<>();
            if (a instanceof List<?> list) {
                for (Object o : list) answers.add(String.valueOf(o));
            } else {
                answers.add(String.valueOf(a));
            }
            if (!answers.isEmpty()) riddles.add(new Riddle(String.valueOf(q), answers));
        }

        if (enabled) {
            long ticks = interval * 20L;
            loopTask = Bukkit.getScheduler().runTaskTimer(this, this::tick, ticks, ticks);
        }
    }

    private void tick() {
        if (active != null) return;
        if (Bukkit.getOnlinePlayers().size() < minPlayers) return;
        startEvent(null);
    }

    // ---------- Івент ----------

    private void startEvent(String forcedType) {
        String type = forcedType != null ? forcedType : types.get(random.nextInt(types.size()));
        if (type.equals("riddle") && riddles.isEmpty()) type = "math";

        Active a = new Active();
        String question;
        String title;

        if (type.equals("riddle")) {
            Riddle r = riddles.get(random.nextInt(riddles.size()));
            question = r.question();
            title = "ЗАГАДКА";
            for (String ans : r.answers()) a.answers.add(normalize(ans));
            a.display = r.answers().get(0);
        } else {
            int[] res = new int[1];
            question = generateMath(res);
            title = "ПРИКЛАД";
            a.answers.add(String.valueOf(res[0]));
            a.display = String.valueOf(res[0]);
        }

        a.reward = Math.round((rewardMin + random.nextDouble() * (rewardMax - rewardMin)) * 100.0) / 100.0;

        synchronized (this) {
            if (active != null) return;
            active = a;
        }

        a.timeout = Bukkit.getScheduler().runTaskLater(this, () -> {
            synchronized (this) {
                if (active != a) return;
                active = null;
            }
            broadcast(Component.text("Ніхто не встиг! Правильна відповідь: ", NamedTextColor.RED)
                    .append(Component.text(a.display, NamedTextColor.YELLOW)));
        }, answerSeconds * 20L);

        broadcast(Component.empty());
        broadcast(Component.text("★ ІВЕНТ: " + title + " ★", NamedTextColor.GOLD, TextDecoration.BOLD));
        broadcast(Component.text(question, NamedTextColor.AQUA));
        broadcast(Component.text("Перший, хто напише відповідь у чат, отримає "
                + rewardText.replace("%amount%", formatAmount(a.reward)) + "! У тебе " + answerSeconds + " с.",
                NamedTextColor.YELLOW));
        broadcast(Component.empty());
    }

    private String generateMath(int[] result) {
        int a, b, c;
        switch (random.nextInt(4)) {
            case 0 -> {
                a = 10 + random.nextInt(90);
                b = 10 + random.nextInt(90);
                result[0] = a + b;
                return a + " + " + b + " = ?";
            }
            case 1 -> {
                a = 30 + random.nextInt(70);
                b = 10 + random.nextInt(a - 10);
                result[0] = a - b;
                return a + " - " + b + " = ?";
            }
            case 2 -> {
                a = 2 + random.nextInt(11);
                b = 2 + random.nextInt(11);
                result[0] = a * b;
                return a + " × " + b + " = ?";
            }
            default -> {
                a = 2 + random.nextInt(11);
                b = 2 + random.nextInt(8);
                c = 1 + random.nextInt(50);
                result[0] = a * b + c;
                return a + " × " + b + " + " + c + " = ?";
            }
        }
    }

    // ---------- Відповіді гравців ----------

    @EventHandler
    public void onChat(AsyncChatEvent e) {
        Active a = active;
        if (a == null) return;

        String text = normalize(PlainTextComponentSerializer.plainText().serialize(e.message()));
        if (!a.answers.contains(text)) return;

        synchronized (this) {
            if (active != a) return; // хтось вже відповів
            active = null;
        }

        Player p = e.getPlayer();
        Bukkit.getScheduler().runTask(this, () -> {
            if (a.timeout != null) a.timeout.cancel();
            String amount = formatAmount(a.reward);
            for (String cmd : rewardCommands) {
                Bukkit.dispatchCommand(Bukkit.getConsoleSender(),
                        cmd.replace("%player%", p.getName()).replace("%amount%", amount));
            }
            broadcast(Component.text("✔ " + p.getName() + " відповів(ла) правильно і отримує "
                    + rewardText.replace("%amount%", amount) + "! Відповідь: " + a.display, NamedTextColor.GREEN));
        });
    }

    private static String formatAmount(double v) {
        return v == Math.floor(v) ? String.valueOf((long) v) : String.format(Locale.US, "%.2f", v);
    }

    private static String normalize(String s) {
        return s.toLowerCase(Locale.ROOT)
                .replace('’', '\'')
                .trim()
                .replaceAll("[\\p{Punct}\\s]+$", "")
                .replaceAll("\\s+", " ");
    }

    private void broadcast(Component c) {
        Bukkit.broadcast(c);
    }

    // ---------- Команда /chatevent ----------

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (!sender.hasPermission("chatevents.admin")) {
            sender.sendMessage(Component.text("Немає прав.", NamedTextColor.RED));
            return true;
        }
        if (args.length >= 1 && args[0].equalsIgnoreCase("start")) {
            if (active != null) {
                sender.sendMessage(Component.text("Івент уже йде.", NamedTextColor.RED));
                return true;
            }
            String type = args.length >= 2 ? args[1].toLowerCase() : null;
            if (type != null && !type.equals("math") && !type.equals("riddle")) {
                sender.sendMessage(Component.text("Тип: math або riddle.", NamedTextColor.RED));
                return true;
            }
            startEvent(type);
            return true;
        }
        if (args.length >= 1 && args[0].equalsIgnoreCase("stop")) {
            Active a;
            synchronized (this) {
                a = active;
                active = null;
            }
            if (a != null && a.timeout != null) a.timeout.cancel();
            sender.sendMessage(Component.text(a != null ? "Івент зупинено." : "Івент не йде.", NamedTextColor.YELLOW));
            return true;
        }
        if (args.length >= 1 && args[0].equalsIgnoreCase("reload")) {
            reloadConfig();
            load();
            sender.sendMessage(Component.text("Конфіг перезавантажено. Загадок: " + riddles.size(), NamedTextColor.GREEN));
            return true;
        }
        sender.sendMessage(Component.text("Використання: /chatevent <start [math|riddle]|stop|reload>", NamedTextColor.RED));
        return true;
    }
}
