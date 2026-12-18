package ru.dplvv.links.infra;

import java.awt.Desktop;
import java.awt.GraphicsEnvironment;
import java.io.IOException;
import java.net.URI;
import ru.dplvv.links.core.Browser;

public final class DesktopBrowser implements Browser {
    @Override
    public void open(URI target) throws IOException {
        if (GraphicsEnvironment.isHeadless() || !Desktop.isDesktopSupported()) {
            throw new IOException("Требуется графическая среда с поддержкой Java Desktop.");
        }
        if (!Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
            throw new IOException("Открытие URL не поддерживается системой.");
        }
        Desktop.getDesktop().browse(target);
    }
}
