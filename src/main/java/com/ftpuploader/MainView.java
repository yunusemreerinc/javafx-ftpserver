package com.ftpuploader;

import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.beans.binding.BooleanBinding;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.IntegerProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.property.SimpleIntegerProperty;
import javafx.beans.property.SimpleStringProperty;
import javafx.concurrent.Task;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.PasswordField;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.SelectionMode;
import javafx.scene.control.SplitPane;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.input.TransferMode;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import javafx.stage.Stage;

import java.io.File;
import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;
import java.util.prefs.Preferences;
import java.util.stream.Collectors;

/** Ana ekran: 1) dosya seçimi, 2) dosya özellikleri, 3) FTP ile yükleme. */
final class MainView {

    private static final DateTimeFormatter DATE_FORMAT =
            DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm:ss").withZone(ZoneId.systemDefault());

    private final Stage stage;
    private final BorderPane root = new BorderPane();
    private final Preferences preferences = Preferences.userNodeForPackage(MainView.class);

    private final TableView<FileItem> table = new TableView<>();
    private final GridPane details = new GridPane();
    private final TextArea hexView = new TextArea();
    private final Label warningLabel = new Label();

    private final TextField hostField = new TextField(preferences.get("host", ""));
    private final TextField portField = new TextField(preferences.get("port", "21"));
    private final TextField userField = new TextField(preferences.get("user", ""));
    private final PasswordField passwordField = new PasswordField();
    private final TextField directoryField = new TextField(preferences.get("directory", ""));
    private final CheckBox passiveBox = new CheckBox("Pasif mod");

    private final ProgressBar progressBar = new ProgressBar(0);
    private final Label statusLabel = new Label("Başlamak için binary dosya seçin.");
    private final TextArea logArea = new TextArea();

    private final BooleanProperty transferring = new SimpleBooleanProperty(false);
    private final BooleanProperty cancelling = new SimpleBooleanProperty(false);
    private final IntegerProperty pendingInspections = new SimpleIntegerProperty(0);
    private final ExecutorService inspectionExecutor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "inspector");
        thread.setDaemon(true);
        return thread;
    });
    private FtpUploader activeUploader;
    private File lastDirectory;

    MainView(Stage stage) {
        this.stage = stage;
        SplitPane top = new SplitPane(createFilePane(), createDetailsPane());
        top.setDividerPositions(0.38);
        root.setCenter(top);
        root.setBottom(createUploadPane());
        showDetails(null);
    }

    Parent getRoot() {
        return root;
    }

    // ---------------------------------------------------------------- 1. Dosya seçimi

    private Region createFilePane() {
        table.setId("fileTable");
        table.setPlaceholder(new Label("Dosya seçin veya buraya sürükleyin"));
        table.getSelectionModel().setSelectionMode(SelectionMode.MULTIPLE);
        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY);
        table.getColumns().add(column("Dosya", 200, item -> item.getInfo().getName()));
        table.getColumns().add(column("Biçim", 120, item -> item.getInfo().getFormat()));
        TableColumn<FileItem, String> statusColumn = new TableColumn<>("Durum");
        statusColumn.setPrefWidth(120);
        statusColumn.setCellValueFactory(cell -> cell.getValue().statusProperty());
        table.getColumns().add(statusColumn);
        table.getSelectionModel().selectedItemProperty().addListener((obs, old, item) -> showDetails(item));

        table.setOnDragOver(event -> {
            if (event.getDragboard().hasFiles() && !transferring.get()) {
                event.acceptTransferModes(TransferMode.COPY);
            }
            event.consume();
        });
        table.setOnDragDropped(event -> {
            boolean hasFiles = event.getDragboard().hasFiles();
            if (hasFiles) {
                addFiles(event.getDragboard().getFiles());
            }
            event.setDropCompleted(hasFiles);
            event.consume();
        });

        Button addButton = new Button("Dosya seç…");
        addButton.setId("addButton");
        addButton.getStyleClass().add("primary");
        addButton.setOnAction(event -> chooseFiles());
        addButton.disableProperty().bind(transferring);

        Button removeButton = new Button("Seçileni kaldır");
        removeButton.setOnAction(event ->
                table.getItems().removeAll(new ArrayList<>(table.getSelectionModel().getSelectedItems())));
        removeButton.disableProperty().bind(
                transferring.or(Bindings.isEmpty(table.getSelectionModel().getSelectedItems())));

        VBox.setVgrow(table, Priority.ALWAYS);
        return section("1. Binary dosyalar", table, new HBox(8, addButton, removeButton));
    }

    private static TableColumn<FileItem, String> column(String title, double width,
                                                        Function<FileItem, String> value) {
        TableColumn<FileItem, String> column = new TableColumn<>(title);
        column.setPrefWidth(width);
        column.setCellValueFactory(cell -> new SimpleStringProperty(value.apply(cell.getValue())));
        return column;
    }

    private void chooseFiles() {
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Binary dosya seçin");
        chooser.getExtensionFilters().addAll(
                new FileChooser.ExtensionFilter("Binary dosyalar",
                        "*.bin", "*.hex", "*.elf", "*.axf", "*.out", "*.img", "*.srec", "*.s19", "*.dtb", "*.itb", "*.fw",
                        "*.gz", "*.zip"),
                new FileChooser.ExtensionFilter("Tüm dosyalar", "*"));
        if (lastDirectory != null && lastDirectory.isDirectory()) {
            chooser.setInitialDirectory(lastDirectory);
        }
        List<File> files = chooser.showOpenMultipleDialog(stage);
        if (files != null && !files.isEmpty()) {
            lastDirectory = files.get(0).getParentFile();
            addFiles(files);
        }
    }

    void addFiles(List<File> files) {
        for (File file : files) {
            inspect(file.toPath().toAbsolutePath().normalize());
        }
    }

    /** Dosyayı arka planda inceler; listede varsa bilgilerini yeniler, yoksa ekler. */
    private void inspect(Path file) {
        Task<BinaryInfo> task = new Task<BinaryInfo>() {
            @Override
            protected BinaryInfo call() throws IOException {
                return BinaryInspector.inspect(file);
            }
        };
        pendingInspections.set(pendingInspections.get() + 1);
        statusLabel.setText("İnceleniyor: " + file.getFileName());
        task.setOnSucceeded(event -> {
            pendingInspections.set(pendingInspections.get() - 1);
            addOrReplace(new FileItem(task.getValue()));
        });
        task.setOnFailed(event -> {
            pendingInspections.set(pendingInspections.get() - 1);
            showError("Dosya okunamadı: " + file, describe(task.getException()));
        });
        inspectionExecutor.submit(task);
    }

    private void addOrReplace(FileItem item) {
        List<FileItem> items = table.getItems();
        String name = item.getInfo().getName();
        int index = items.size();
        for (int i = 0; i < items.size(); i++) {
            BinaryInfo existing = items.get(i).getInfo();
            if (existing.getPath().equals(item.getInfo().getPath())) {
                index = i;
            } else if (existing.getName().equals(name)) {
                showError("Aynı adlı dosya zaten listede: " + name,
                        "İki dosya cihazda birbirinin üzerine yazılırdı. Önce listedekini kaldırın:\n" + existing.getPath());
                return;
            }
        }
        if (index < items.size()) {
            items.set(index, item);
        } else {
            items.add(item);
        }
        table.getSelectionModel().clearAndSelect(index);
        showDetails(item);
        statusLabel.setText(name + " incelendi.");
    }

    // ---------------------------------------------------------------- 2. Özellikler

    private Region createDetailsPane() {
        details.setHgap(12);
        details.setVgap(2);
        ColumnConstraints names = new ColumnConstraints();
        names.setMinWidth(Region.USE_PREF_SIZE);
        ColumnConstraints values = new ColumnConstraints();
        values.setHgrow(Priority.ALWAYS);
        details.getColumnConstraints().addAll(names, values);

        warningLabel.getStyleClass().add("warning");
        warningLabel.setWrapText(true);
        warningLabel.managedProperty().bind(warningLabel.visibleProperty());

        ScrollPane scroll = new ScrollPane(new VBox(8, warningLabel, details));
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        VBox.setVgrow(scroll, Priority.ALWAYS);

        hexView.setEditable(false);
        hexView.setPrefRowCount(7);
        hexView.setMinHeight(110);
        hexView.getStyleClass().add("mono");

        return section("2. Dosya özellikleri", scroll, new Label("İlk baytlar"), hexView);
    }

    private void showDetails(FileItem item) {
        details.getChildren().clear();
        warningLabel.setVisible(false);
        if (item == null) {
            details.add(new Label("Özelliklerini görmek için listeden bir dosya seçin."), 0, 0, 2, 1);
            hexView.clear();
            return;
        }
        BinaryInfo info = item.getInfo();
        if (info.getWarning() != null) {
            warningLabel.setText("Uyarı: " + info.getWarning());
            warningLabel.setVisible(true);
        }
        addDetail("Ad", info.getName());
        addDetail("Konum", String.valueOf(info.getPath().getParent()));
        addDetail("Boyut", Formats.size(info.getSize()));
        addDetail("Değiştirilme", DATE_FORMAT.format(info.getLastModified().toInstant()));
        addDetail("Biçim", info.getFormat());
        info.getFormatDetails().forEach(this::addDetail);
        addDetail("CRC-32", info.getCrc32());
        addDetail("MD5", info.getMd5());
        addDetail("SHA-256", info.getSha256());
        hexView.setText(Formats.hexDump(info.getHead()));
        hexView.setScrollTop(0);
    }

    private void addDetail(String name, String value) {
        Label nameLabel = new Label(name);
        nameLabel.getStyleClass().add("detail-name");
        // Değerler (ör. SHA-256) kopyalanabilsin diye salt okunur metin alanı.
        TextField valueField = new TextField(value);
        valueField.setEditable(false);
        valueField.getStyleClass().add("detail-value");
        details.addRow(details.getChildren().size() / 2, nameLabel, valueField);
    }

    // ---------------------------------------------------------------- 3. Yükleme

    private Region createUploadPane() {
        hostField.setId("hostField");
        hostField.setPromptText("192.168.1.10");
        portField.setId("portField");
        portField.setPrefColumnCount(5);
        userField.setId("userField");
        userField.setPromptText("boşsa anonymous");
        passwordField.setId("passwordField");
        directoryField.setId("directoryField");
        directoryField.setPromptText("boşsa giriş klasörü");
        passiveBox.setSelected(preferences.getBoolean("passive", true));

        HBox form = new HBox(12,
                field("Cihaz IP / adı", hostField), field("Port", portField), field("Kullanıcı", userField),
                field("Parola", passwordField), field("Hedef klasör", directoryField), passiveBox);
        form.setAlignment(Pos.BOTTOM_LEFT);
        form.disableProperty().bind(transferring);
        passiveBox.setMinWidth(Region.USE_PREF_SIZE);
        HBox.setMargin(passiveBox, new Insets(0, 0, 5, 0));

        BooleanBinding noHost = Bindings.createBooleanBinding(
                () -> hostField.getText().trim().isEmpty(), hostField.textProperty());

        Button uploadButton = new Button("Cihaza yükle");
        uploadButton.setId("uploadButton");
        uploadButton.getStyleClass().add("primary");
        uploadButton.setOnAction(event -> startUpload());
        uploadButton.disableProperty().bind(transferring.or(noHost)
                .or(Bindings.isEmpty(table.getItems())).or(pendingInspections.greaterThan(0)));

        Button testButton = new Button("Bağlantıyı test et");
        testButton.setId("testButton");
        testButton.setOnAction(event -> startConnectionTest());
        testButton.disableProperty().bind(transferring.or(noHost));

        Button cancelButton = new Button("İptal");
        cancelButton.setId("cancelButton");
        cancelButton.setOnAction(event -> cancelTransfer());
        cancelButton.disableProperty().bind(transferring.not().or(cancelling));

        progressBar.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(progressBar, Priority.ALWAYS);
        for (Button button : new Button[]{uploadButton, testButton, cancelButton}) {
            button.setMinWidth(Region.USE_PREF_SIZE);
        }
        HBox actions = new HBox(8, uploadButton, testButton, cancelButton, progressBar);
        actions.setAlignment(Pos.CENTER_LEFT);

        statusLabel.setId("statusLabel");
        statusLabel.setWrapText(true);
        logArea.setId("logArea");
        logArea.setEditable(false);
        logArea.setPrefRowCount(8);
        logArea.getStyleClass().add("mono");

        return section("3. FTP ile yükleme", form, actions, statusLabel, logArea);
    }

    private void startConnectionTest() {
        FtpSettings settings = readSettings();
        if (settings == null) {
            return;
        }
        progressBar.setProgress(0);
        run(settings, new TransferListener(new ArrayList<>()), FtpUploader::testConnection, "Bağlantı başarılı.");
    }

    private void startUpload() {
        FtpSettings settings = readSettings();
        if (settings == null || !filesReady()) {
            return;
        }
        List<FileItem> items = new ArrayList<>(table.getItems());
        List<Path> paths = items.stream().map(item -> item.getInfo().getPath()).collect(Collectors.toList());
        items.forEach(item -> item.setStatus("Bekliyor"));
        progressBar.setProgress(0);
        run(settings, new TransferListener(items), uploader -> uploader.upload(paths),
                items.size() + " dosya cihaza yüklendi.");
    }

    /** Ekranda gösterilen özelliklerin, gönderilecek dosyaya ait olduğundan emin olur. */
    private boolean filesReady() {
        for (FileItem item : table.getItems()) {
            BinaryInfo info = item.getInfo();
            if (info.getSize() == 0) {
                showError("Boş dosya yüklenemez: " + info.getName(), "Dosyayı listeden kaldırıp yeniden deneyin.");
                return false;
            }
            try {
                if (Files.size(info.getPath()) != info.getSize()
                        || !Files.getLastModifiedTime(info.getPath()).equals(info.getLastModified())) {
                    inspect(info.getPath());
                    showError("Dosya seçildikten sonra değişmiş: " + info.getName(),
                            "Özellikleri yenilendi. Kontrol edip yeniden \"Cihaza yükle\"ye basın.");
                    return false;
                }
            } catch (IOException e) {
                showError("Dosya okunamadı: " + info.getName(), describe(e));
                return false;
            }
        }
        return true;
    }

    private FtpSettings readSettings() {
        int port;
        try {
            port = Integer.parseInt(portField.getText().trim());
        } catch (NumberFormatException e) {
            port = -1;
        }
        if (port < 1 || port > 65535) {
            showError("Geçersiz port", "Port 1 ile 65535 arasında bir sayı olmalı. FTP için genellikle 21'dir.");
            return null;
        }
        String user = userField.getText().trim();
        return new FtpSettings(hostField.getText().trim(), port, user.isEmpty() ? "anonymous" : user,
                passwordField.getText(), directoryField.getText().trim(), passiveBox.isSelected());
    }

    private interface FtpAction {
        void run(FtpUploader uploader) throws IOException;
    }

    private void run(FtpSettings settings, TransferListener listener, FtpAction action, String successMessage) {
        savePreferences();
        FtpUploader uploader = new FtpUploader(settings, listener);
        activeUploader = uploader;
        cancelling.set(false);
        transferring.set(true);
        logArea.clear();
        statusLabel.setText("Cihaza bağlanılıyor…");

        // Daemon değil: pencere kapatılsa bile yarım dosyanın cihazdan silinmesi tamamlanır.
        new Thread(() -> {
            Throwable error = null;
            try {
                action.run(uploader);
            } catch (IOException | RuntimeException e) {
                error = e;
            }
            Throwable result = error;
            Platform.runLater(() -> finished(listener, result, successMessage));
        }, "ftp-upload").start();
    }

    private void finished(TransferListener listener, Throwable error, String successMessage) {
        transferring.set(false);
        activeUploader = null;
        if (error == null) {
            statusLabel.setText(successMessage);
            return;
        }
        boolean cancelled = error instanceof CancellationException;
        listener.markUnfinished(cancelled ? "İptal edildi" : "Hata");
        String message = describe(error);
        statusLabel.setText(message);
        logArea.appendText(message + "\n");
        if (!cancelled) {
            showError("İşlem tamamlanamadı", message);
        }
    }

    private void cancelTransfer() {
        if (activeUploader != null) {
            cancelling.set(true);
            statusLabel.setText("İptal ediliyor…");
            FtpUploader uploader = activeUploader;
            // Soket kapatmak kısa süre bekletebilir; arayüzü dondurmasın.
            new Thread(uploader::cancel, "ftp-cancel").start();
        }
    }

    /** FTP olaylarını arayüze taşır. */
    private final class TransferListener implements FtpUploader.Listener {

        private final Map<Path, FileItem> items = new HashMap<>();
        private final List<FileItem> order;
        private final long totalBytes;
        private long finishedBytes;
        private int lastPercent = -1;
        private FileItem current;

        TransferListener(List<FileItem> order) {
            this.order = order;
            long sum = 0;
            for (FileItem item : order) {
                items.put(item.getInfo().getPath(), item);
                sum += item.getInfo().getSize();
            }
            totalBytes = sum;
        }

        @Override
        public void log(String message) {
            Platform.runLater(() -> logArea.appendText(message + "\n"));
        }

        @Override
        public void fileStarted(Path file) {
            lastPercent = -1;
            Platform.runLater(() -> {
                current = items.get(file);
                current.setStatus("Yükleniyor");
            });
        }

        @Override
        public void progress(Path file, long sent, long total) {
            int percent = (int) (sent * 100 / total);
            if (percent == lastPercent) {
                return;
            }
            lastPercent = percent;
            double overall = (double) (finishedBytes + sent) / totalBytes;
            Platform.runLater(() -> {
                progressBar.setProgress(overall);
                items.get(file).setStatus("%" + percent);
                if (!cancelling.get()) {
                    statusLabel.setText("Yükleniyor: " + file.getFileName() + " (%" + percent + ")");
                }
            });
        }

        @Override
        public void waitingForDevice(Path file) {
            Platform.runLater(() -> {
                items.get(file).setStatus("Onay bekleniyor");
                statusLabel.setText(file.getFileName() + " gönderildi, cihazın onayı bekleniyor…");
            });
        }

        @Override
        public void fileFinished(Path file) {
            finishedBytes += items.get(file).getInfo().getSize();
            Platform.runLater(() -> {
                items.get(file).setStatus("Yüklendi");
                current = null;
            });
        }

        /** Yarıda kalan dosyayı işaretler, sıradakileri başlangıç durumuna döndürür. */
        void markUnfinished(String status) {
            for (FileItem item : order) {
                if (item == current) {
                    item.setStatus(status);
                } else if ("Bekliyor".equals(item.statusProperty().get())) {
                    item.setStatus(FileItem.READY);
                }
            }
        }
    }

    // ---------------------------------------------------------------- Ortak

    /** Parola bilinçli olarak kaydedilmez. */
    private void savePreferences() {
        preferences.put("host", hostField.getText().trim());
        preferences.put("port", portField.getText().trim());
        preferences.put("user", userField.getText().trim());
        preferences.put("directory", directoryField.getText().trim());
        preferences.putBoolean("passive", passiveBox.isSelected());
    }

    /** Aktarım sürerken pencere kapatılmak istenirse sorar. */
    boolean confirmClose() {
        if (!transferring.get()) {
            return true;
        }
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION,
                "Kapatırsanız yükleme iptal edilir.", ButtonType.CANCEL, ButtonType.OK);
        alert.initOwner(stage);
        alert.setHeaderText("Yükleme sürüyor. Yine de kapatılsın mı?");
        return alert.showAndWait().orElse(ButtonType.CANCEL) == ButtonType.OK;
    }

    void shutdown() {
        if (activeUploader != null) {
            activeUploader.cancel();
        }
        inspectionExecutor.shutdownNow();
    }

    private void showError(String header, String message) {
        statusLabel.setText(header + ". " + message.replace('\n', ' '));
        Alert alert = new Alert(Alert.AlertType.ERROR, message, ButtonType.OK);
        alert.initOwner(stage);
        alert.setTitle("Hata");
        alert.setHeaderText(header);
        alert.getDialogPane().setMinHeight(Region.USE_PREF_SIZE);
        alert.show();
    }

    private static String describe(Throwable error) {
        if (error instanceof NoSuchFileException) {
            return "Dosya bulunamadı: " + error.getMessage();
        }
        if (error instanceof AccessDeniedException) {
            return "Dosyayı okuma izni yok: " + error.getMessage();
        }
        return error.getMessage() != null ? error.getMessage() : error.toString();
    }

    private static VBox field(String title, TextField input) {
        VBox box = new VBox(3, new Label(title), input);
        HBox.setHgrow(box, input.getPrefColumnCount() > 5 ? Priority.ALWAYS : Priority.NEVER);
        return box;
    }

    private static VBox section(String title, Node... content) {
        Label heading = new Label(title);
        heading.getStyleClass().add("section-title");
        VBox box = new VBox(8, heading);
        box.getChildren().addAll(content);
        box.setPadding(new Insets(12));
        return box;
    }
}
