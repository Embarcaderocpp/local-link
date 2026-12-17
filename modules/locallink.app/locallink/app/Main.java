package locallink.app;

import locallink.core.Data;
import locallink.transport.*;
import java.awt.GraphicsEnvironment;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import javax.swing.*;

/** Запускает приёмник или подключает CLI и Swing к уже работающему профилю. */
public final class Main {
    static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("dd.MM HH:mm").withZone(ZoneId.systemDefault());
    private static final String HELP = """
            Local Link — локальный чат для ссылок и Markdown
            locallink [--profile ПАПКА] КОМАНДА [аргументы]

              gui                            Открыть чат (по умолчанию)
              serve                          Работать в терминале до Ctrl+C
              status                         Показать устройство и настройки
              invite                         Создать одноразовый код на 5 минут
              pair КОД [АДРЕС:ПОРТ]          Привязать устройство по коду
              send "сообщение"               Отправить ссылку или текст
              send --file ПУТЬ | --stdin     Прочитать UTF-8, сохранив переносы строк
              history [all|links|text]       Последние сообщения; --limit 1..100, --offset N
              read ID | path ID              Исходный текст или путь к временному .md
              open ID                        Открыть ссылку после подтверждения
              retry ID                       Повторить доставку с прежним ID
              settings [--auto-open on|off] [--ttl ЧАСЫ]
              clear | forget                 Очистить этот чат или отвязать устройство

            Параметры gui и serve: --name ИМЯ, --bind IPv4, --port ПОРТ, --no-open.
            Обычный порт 45873 (TCP и UDP). CLI работает с запущенным gui или serve
            того же профиля. Оба компьютера должны быть в одной локальной сети.
            """;

    public static void main(String[] args) {
        try {
            int code = run(args);
            if (code != 0) System.exit(code);
        } catch (Exception e) {
            System.err.println("Local Link: " + error(e));
            System.exit(1);
        }
    }

    static String error(Throwable e) { return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage(); }

    private static String next(List<String> args, String expected) {
        if (args.isEmpty()) throw new IllegalArgumentException("Ожидается " + expected + ". См. locallink help.");
        return args.removeFirst();
    }

    private static void end(List<String> args) {
        if (!args.isEmpty()) throw new IllegalArgumentException("Лишний аргумент: " + args.getFirst());
    }

    private static boolean confirm(String prompt) throws IOException {
        System.err.print(prompt + " [д/Н] ");
        System.err.flush();
        String answer = new BufferedReader(new InputStreamReader(System.in)).readLine();
        return answer != null && Set.of("д","да","y","yes").contains(answer.strip().toLowerCase(Locale.ROOT));
    }

    private static int run(String[] raw) throws Exception {
        List<String> args = new ArrayList<>(Arrays.asList(raw));
        Path profile = Data.defaultProfile();
        if (!args.isEmpty() && args.getFirst().equals("--profile")) {
            args.removeFirst();
            profile = Path.of(next(args, "путь к профилю"));
        }
        String command = args.isEmpty() ? "gui" : args.removeFirst();
        if (Set.of("help", "--help", "-h").contains(command)) { System.out.print(HELP); return 0; }
        Control control = new Control(profile);
        if (command.equals("gui") || command.equals("serve")) {
            boolean gui = command.equals("gui");
            String name = null;
            String bind = "0.0.0.0";
            int port = Node.DEFAULT_PORT;
            boolean noOpen = false;
            while (!args.isEmpty()) {
                switch (args.removeFirst()) {
                    case "--bind" -> bind = next(args, "адрес");
                    case "--port" -> port = Integer.parseInt(next(args, "порт"));
                    case "--name" -> name = next(args, "имя");
                    case "--no-open" -> noOpen = true;
                    default -> throw new IllegalArgumentException("Неизвестный параметр запуска. См. locallink help.");
                }
            }
            if (port < 0 || port > 65535) throw new IllegalArgumentException("Порт должен быть от 0 до 65535.");
            if (gui && GraphicsEnvironment.isHeadless()) throw new IOException("Нет графического сеанса. Используйте locallink serve.");
            boolean attached = false;
            if (gui) {
                try { control.call("status"); attached = true; } catch (IOException ignored) {}
            }
            if (!attached) {
                try {
                    Node node = Node.start(profile, name, bind, port, noOpen);
                    Runtime.getRuntime().addShutdownHook(new Thread(node::close, "locallink-stop"));
                } catch (Exception e) {
                    if (gui) SwingUtilities.invokeAndWait(() -> JOptionPane.showMessageDialog(null,
                            error(e),"Не удалось запустить Local Link",JOptionPane.ERROR_MESSAGE));
                    throw e;
                }
            }
            if (gui) SwingUtilities.invokeLater(() -> {
                UIManager.put("OptionPane.yesButtonText","Да");
                UIManager.put("OptionPane.noButtonText","Нет");
                UIManager.put("OptionPane.cancelButtonText","Отмена");
                new ChatWindow(control).show();
            });
            else {
                printStatus(control.call("status"));
                System.out.println("Приёмник запущен. Для выхода нажмите Ctrl+C.");
                System.out.flush();
                new CountDownLatch(1).await();
            }
            return 0;
        }
        switch (command) {
            case "status" -> { end(args); printStatus(control.call("status")); }
            case "invite" -> {
                end(args);
                var result = control.call("invite");
                System.out.println("Код: " + result.get("code") + "\nАдрес: " + result.get("addresses")
                        + "\nДействует до " + TIME.format(Instant.ofEpochMilli(Long.parseLong(result.get("until")))));
            }
            case "pair" -> {
                String code = next(args, "код");
                String address = args.isEmpty() ? "" : args.removeFirst();
                end(args);
                System.out.println("Связано: " + control.call("pair", Map.of("code", code, "address", address)).get("peer"));
            }
            case "send", "retry" -> {
                Map<String,String> result;
                if (command.equals("retry")) {
                    String id = next(args, "ID");
                    end(args);
                    result = control.call("retry", Map.of("id", id));
                } else {
                    String first = next(args, "текст, --stdin или --file");
                    String body;
                    if (first.equals("--stdin")) { end(args); body = Data.read(System.in, Data.MAX_TEXT); }
                    else if (first.equals("--file")) {
                        Path path = Path.of(next(args, "путь к файлу"));
                        end(args);
                        try (InputStream in = Files.newInputStream(path)) { body = Data.read(in, Data.MAX_TEXT); }
                    } else {
                        if (!first.equals("--")) args.addFirst(first);
                        body = String.join(" ", args);
                    }
                    result = control.call("send", Map.of("body", body));
                }
                System.out.println(result.get("id") + "  " + result.get("note"));
                return "failed".equals(result.get("state")) ? 2 : 0;
            }
            case "history" -> {
                Map<String,String> request = new HashMap<>();
                if (!args.isEmpty() && !args.getFirst().startsWith("--")) {
                    String filter = args.removeFirst();
                    request.put("filter", filter.equals("links") ? "link" : filter);
                }
                while (!args.isEmpty()) {
                    String key = args.removeFirst();
                    if (!Set.of("--limit", "--offset").contains(key)) throw new IllegalArgumentException("Неизвестный параметр " + key);
                    request.put(key.substring(2), next(args, "число"));
                }
                String rows = control.call("history", request).get("rows");
                if (rows.isEmpty()) System.out.println("История пуста.");
                for (String line : rows.lines().toList()) {
                    var r = Data.parse(line);
                    String summary = r.get("body").replaceAll("[\\p{Cc}\\p{Cf}\\s]+", " ").strip();
                    if (summary.length() > 160) summary = summary.substring(0, 159) + "…";
                    System.out.printf("%s  %s  %s  %s  %s  %s%n", r.get("id"),
                            TIME.format(Instant.ofEpochMilli(Long.parseLong(r.get("created")))),
                            r.get("direction").equals("in") ? "←" : "→", r.get("kind"), r.get("state"), summary);
                }
            }
            case "read", "path", "open" -> {
                Map<String,String> id = Map.of("id", next(args, "ID"));
                end(args);
                var result = control.call("read", id);
                if (command.equals("read")) {
                    System.out.write(result.get("body").getBytes(StandardCharsets.UTF_8));
                    System.out.flush();
                } else if (command.equals("path")) {
                    if (result.get("path").isEmpty()) throw new IOException("Для ссылки нет Markdown-файла.");
                    System.out.println(result.get("path"));
                } else {
                    if (!result.get("kind").equals("link")) throw new IOException("Выбрано текстовое сообщение.");
                    if (confirm("Открыть в браузере " + result.get("body") + "?")) control.call("open", id);
                }
            }
            case "settings" -> {
                Map<String,String> request = new HashMap<>();
                while (!args.isEmpty()) {
                    switch (args.removeFirst()) {
                        case "--auto-open" -> {
                            String value = next(args, "on или off");
                            if (!Set.of("on", "off").contains(value)) throw new IllegalArgumentException("Укажите on или off.");
                            request.put("autoOpen", "" + value.equals("on"));
                        }
                        case "--ttl" -> request.put("hours", next(args, "срок в часах"));
                        default -> throw new IllegalArgumentException("Неизвестная настройка.");
                    }
                }
                printStatus(request.isEmpty() ? control.call("status") : control.call("settings", request));
            }
            case "clear", "forget" -> {
                end(args);
                if (confirm(command.equals("clear") ? "Очистить историю этого чата на данном устройстве?"
                        : "Отвязать устройство на этом компьютере?")) {
                    control.call(command);
                    System.out.println("Готово.");
                }
            }
            default -> throw new IllegalArgumentException("Неизвестная команда «" + command + "». См. locallink help.");
        }
        return 0;
    }

    private static void printStatus(Map<String,String> s) {
        System.out.println("Устройство: " + s.get("name") + "\nПорт: " + s.get("port")
                + "\nСобеседник: " + (s.get("peer").isEmpty() ? "не привязан" : s.get("peer") + " (" + s.get("peerAddress") + ")")
                + ("true".equals(s.get("pending")) ? " — ожидает подтверждения" : "")
                + "\nВходящие ссылки: " + (s.get("autoOpen").equals("true") ? "открывать" : "только в историю")
                + "\nХранение текста: " + s.get("hours") + " ч");
    }
}
