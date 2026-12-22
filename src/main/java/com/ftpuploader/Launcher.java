package com.ftpuploader;

import javafx.application.Application;

/**
 * Giriş noktası. {@link Application} sınıfından türemez; böylece jar, JavaFX'in ayrı
 * kütüphane olduğu Java 11+ sürümlerinde de "java -jar" ile açılabilir.
 */
public final class Launcher {

    private Launcher() {
    }

    public static void main(String[] args) {
        Application.launch(UploaderApp.class, args);
    }
}
