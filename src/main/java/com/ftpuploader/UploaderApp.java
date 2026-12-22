package com.ftpuploader;

import javafx.application.Application;
import javafx.scene.Scene;
import javafx.stage.Stage;

public class UploaderApp extends Application {

    private MainView view;

    @Override
    public void start(Stage stage) {
        view = new MainView(stage);
        Scene scene = new Scene(view.getRoot(), 1100, 820);
        scene.getStylesheets().add(getClass().getResource("style.css").toExternalForm());

        stage.setTitle("Binary FTP Yükleyici");
        stage.setMinWidth(900);
        stage.setMinHeight(680);
        stage.setScene(scene);
        stage.setOnCloseRequest(event -> {
            if (!view.confirmClose()) {
                event.consume();
            }
        });
        stage.show();
    }

    @Override
    public void stop() {
        view.shutdown();
    }
}
