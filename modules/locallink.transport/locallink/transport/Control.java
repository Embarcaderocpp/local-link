package locallink.transport;

import locallink.core.Data;
import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.util.*;

/** Shared by the GUI and CLI. Only the local profile can control the running receiver. */
public final class Control {
    private final Path descriptor;

    public Control(Path profile) { descriptor = profile.resolve("control.properties"); }

    public Map<String,String> call(String command, Map<String,String> args) throws IOException {
        if (!command.matches("[a-z-]+")) throw new IllegalArgumentException("Недопустимая команда.");
        Properties p;
        try { p = Data.load(descriptor); }
        catch (NoSuchFileException e) { throw new IOException("Сначала запустите LocalLink: locallink gui или locallink serve."); }
        int port = Integer.parseInt(p.getProperty("port"));
        URI uri = URI.create("http://127.0.0.1:" + port + "/control/" + command);
        try {
            return Wire.post(uri, args, null, null, p.getProperty("token"), 8 * 1024 * 1024, 25000);
        } catch (ConnectException e) {
            throw new IOException("Приёмник остановлен. Запустите locallink gui или locallink serve.", e);
        }
    }

    public Map<String,String> call(String command) throws IOException { return call(command, Map.of()); }
}
