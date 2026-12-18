package ru.dplvv.links;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import ru.dplvv.links.cli.ConsoleApp;
import ru.dplvv.links.core.LinkService;
import ru.dplvv.links.infra.DesktopBrowser;
import ru.dplvv.links.infra.JsonLinkStore;
import ru.dplvv.links.infra.SecureCodes;
import ru.dplvv.links.infra.Settings;

public final class Main {
    private Main() {}

    public static void main(String[] args) {
        if (args.length > 1 || (args.length == 1 && args[0].equals("--help"))) {
            System.out.println("java -jar target/short-links.jar [путь-к-файлу.properties]");
            System.out.println("По умолчанию загружается config/application.properties.");
            return;
        }
        try {
            Settings settings =
                    Settings.load(
                            Path.of(args.length == 0 ? "config/application.properties" : args[0]));
            try (JsonLinkStore store = new JsonLinkStore(settings.dataFile())) {
                LinkService service =
                        new LinkService(
                                settings.policy(),
                                store,
                                new DesktopBrowser(),
                                Clock.systemUTC(),
                                new SecureCodes(settings.policy().codeLength()));
                BufferedReader in =
                        new BufferedReader(
                                new InputStreamReader(System.in, StandardCharsets.UTF_8));
                PrintWriter out = new PrintWriter(System.out, true, StandardCharsets.UTF_8);
                new ConsoleApp(service, settings.cleanupInterval(), in, out).run();
            }
        } catch (IOException | IllegalArgumentException e) {
            System.err.println("Ошибка запуска или ввода-вывода: " + e.getMessage());
            System.exit(1);
        }
    }
}
