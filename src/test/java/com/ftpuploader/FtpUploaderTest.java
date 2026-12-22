package com.ftpuploader;

import org.apache.ftpserver.FtpServer;
import org.apache.ftpserver.FtpServerFactory;
import org.apache.ftpserver.ftplet.Authority;
import org.apache.ftpserver.listener.ListenerFactory;
import org.apache.ftpserver.usermanager.impl.BaseUser;
import org.apache.ftpserver.usermanager.impl.WritePermission;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@Timeout(30)
class FtpUploaderTest {

    @TempDir
    Path temp;
    private Path device;
    private Path local;
    private FtpServer server;
    private int port;

    @BeforeEach
    void startServer() throws Exception {
        device = Files.createDirectories(temp.resolve("device"));
        Files.createDirectories(device.resolve("flash"));
        local = Files.createDirectories(temp.resolve("local"));

        ListenerFactory listenerFactory = new ListenerFactory();
        listenerFactory.setServerAddress("127.0.0.1");
        listenerFactory.setPort(0);
        FtpServerFactory factory = new FtpServerFactory();
        org.apache.ftpserver.listener.Listener listener = listenerFactory.createListener();
        factory.addListener("default", listener);
        BaseUser user = new BaseUser();
        user.setName("root");
        user.setPassword("gizli");
        user.setHomeDirectory(device.toString());
        user.setAuthorities(Collections.<Authority>singletonList(new WritePermission()));
        factory.getUserManager().save(user);
        server = factory.createServer();
        server.start();
        port = listener.getPort();
    }

    @AfterEach
    void stopServer() {
        server.stop();
    }

    private FtpSettings settings(String password, String directory, boolean passive) {
        return new FtpSettings("127.0.0.1", port, "root", password, directory, passive);
    }

    private Path localFile(String name, int size) throws IOException {
        byte[] content = new byte[size];
        new Random(size).nextBytes(content);
        return Files.write(local.resolve(name), content);
    }

    @Test
    void uploadsFilesUnchangedInPassiveMode() throws IOException {
        uploadsFilesUnchanged(true);
    }

    @Test
    void uploadsFilesUnchangedInActiveMode() throws IOException {
        uploadsFilesUnchanged(false);
    }

    private void uploadsFilesUnchanged(boolean passive) throws IOException {
        Path first = localFile("firmware.bin", 300_000);
        Path second = localFile("config.bin", 1_234);
        RecordingListener listener = new RecordingListener();
        new FtpUploader(settings("gizli", "/flash", passive), listener).upload(Arrays.asList(first, second));

        assertArrayEquals(Files.readAllBytes(first), Files.readAllBytes(device.resolve("flash/firmware.bin")));
        assertArrayEquals(Files.readAllBytes(second), Files.readAllBytes(device.resolve("flash/config.bin")));
        assertEquals(Arrays.asList(first, second), listener.finished);
        assertTrue(listener.log.stream().anyMatch(line -> line.startsWith("Boyut doğrulandı: firmware.bin")));
    }

    @Test
    void keepsTurkishCharactersInFileName() throws IOException {
        String name = "aygıt şeması.bin";
        assumeTrue(Charset.forName(System.getProperty("sun.jnu.encoding")).newEncoder().canEncode(name),
                "Bu sistemin yerel ayarı dosya adında Türkçe karakter desteklemiyor");
        Path file = localFile(name, 1_000);
        new FtpUploader(settings("gizli", "/flash", true), new RecordingListener())
                .upload(Collections.singletonList(file));
        assertTrue(Files.exists(device.resolve("flash").resolve(name)));
    }

    @Test
    void neverLogsPassword() throws IOException {
        RecordingListener listener = new RecordingListener();
        new FtpUploader(settings("gizli", "", true), listener).testConnection();
        assertTrue(listener.log.contains("> PASS ****"));
        assertFalse(listener.log.toString().contains("gizli"));
    }

    @Test
    void reportsWrongPassword() {
        IOException error = assertThrows(IOException.class,
                () -> new FtpUploader(settings("yanlış", "", true), new RecordingListener()).testConnection());
        assertTrue(error.getMessage().startsWith("Oturum açılamadı"), error.getMessage());
    }

    @Test
    void reportsMissingDirectory() {
        IOException error = assertThrows(IOException.class,
                () -> new FtpUploader(settings("gizli", "/yok", true), new RecordingListener()).testConnection());
        assertTrue(error.getMessage().startsWith("Hedef klasöre girilemedi"), error.getMessage());
    }

    @Test
    void reportsClosedPort() throws IOException {
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }
        FtpSettings settings = new FtpSettings("127.0.0.1", closedPort, "root", "", "", true);
        IOException error = assertThrows(IOException.class,
                () -> new FtpUploader(settings, new RecordingListener()).testConnection());
        assertTrue(error.getMessage().startsWith("Bağlantı kurulamadı"), error.getMessage());
    }

    @Test
    void cancellingRemovesPartialFileFromDevice() throws IOException {
        Path file = localFile("firmware.bin", 5_000_000);
        FtpUploader[] uploader = new FtpUploader[1];
        RecordingListener listener = new RecordingListener() {
            @Override
            public void progress(Path path, long sent, long total) {
                if (sent > total / 2) {
                    uploader[0].cancel();
                }
            }
        };
        uploader[0] = new FtpUploader(settings("gizli", "/flash", true), listener);

        assertThrows(CancellationException.class, () -> uploader[0].upload(Collections.singletonList(file)));
        assertFalse(Files.exists(device.resolve("flash/firmware.bin")));
        assertTrue(listener.finished.isEmpty());
    }

    /** Cihaz veri almayı bırakırsa write() süresiz bekler; iptal yine de çalışmalıdır. */
    @Test
    void cancelWorksWhenDeviceStopsReading() throws Exception {
        Path file = localFile("firmware.bin", 20_000_000);
        try (FakeDevice fake = new FakeDevice(false)) {
            FtpUploader uploader = new FtpUploader(fake.settings(), new RecordingListener());
            Thread canceller = new Thread(() -> {
                try {
                    fake.storeReceived.await();
                    Thread.sleep(1_000);
                } catch (InterruptedException e) {
                    return;
                }
                uploader.cancel();
            });
            canceller.start();
            assertThrows(CancellationException.class, () -> uploader.upload(Collections.singletonList(file)));
            canceller.join();
        }
        assertTrue(FakeDevice.lastCommands.contains("DELE firmware.bin"), FakeDevice.lastCommands.toString());
    }

    @Test
    void reportsDeviceErrorAfterTransferAndDeletesFile() throws Exception {
        Path file = localFile("firmware.bin", 100_000);
        try (FakeDevice fake = new FakeDevice(true)) {
            IOException error = assertThrows(IOException.class, () ->
                    new FtpUploader(fake.settings(), new RecordingListener()).upload(Collections.singletonList(file)));
            assertTrue(error.getMessage().contains("552 Flash dolu"), error.getMessage());
        }
        assertTrue(FakeDevice.lastCommands.contains("DELE firmware.bin"), FakeDevice.lastCommands.toString());
    }

    private static class RecordingListener implements FtpUploader.Listener {
        final List<String> log = new CopyOnWriteArrayList<>();
        final List<Path> finished = new CopyOnWriteArrayList<>();

        @Override
        public void log(String message) {
            log.add(message);
        }

        @Override
        public void fileStarted(Path file) {
        }

        @Override
        public void progress(Path file, long sent, long total) {
        }

        @Override
        public void waitingForDevice(Path file) {
        }

        @Override
        public void fileFinished(Path file) {
            finished.add(file);
        }
    }

    /** Gerçek sunucuyla üretilemeyen hataları taklit eden en küçük FTP sunucusu. */
    private static final class FakeDevice implements AutoCloseable {
        static volatile List<String> lastCommands;

        final CountDownLatch storeReceived = new CountDownLatch(1);
        private final InetAddress loopback = InetAddress.getByName("127.0.0.1");
        private final ServerSocket control = new ServerSocket(0, 1, loopback);
        private final ServerSocket data = new ServerSocket(0, 1, loopback);
        private final boolean readsData;

        /** @param readsData true: veriyi alır ama "552" döner; false: veriyi hiç okumaz */
        FakeDevice(boolean readsData) throws IOException {
            this.readsData = readsData;
            lastCommands = new CopyOnWriteArrayList<>();
            Thread thread = new Thread(this::serve, "fake-device");
            thread.setDaemon(true);
            thread.start();
        }

        FtpSettings settings() {
            return new FtpSettings("127.0.0.1", control.getLocalPort(), "root", "x", "", true);
        }

        private void serve() {
            try (Socket socket = control.accept()) {
                BufferedReader in = new BufferedReader(
                        new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
                OutputStream out = socket.getOutputStream();
                reply(out, "220 Hazir");
                String line;
                while ((line = in.readLine()) != null) {
                    lastCommands.add(line);
                    String command = line.split(" ")[0];
                    if ("USER".equals(command)) {
                        reply(out, "331 Parola");
                    } else if ("PASS".equals(command)) {
                        reply(out, "230 Tamam");
                    } else if ("PASV".equals(command)) {
                        int p = data.getLocalPort();
                        reply(out, "227 Pasif (127,0,0,1," + (p >> 8) + "," + (p & 0xFF) + ")");
                    } else if ("STOR".equals(command)) {
                        Socket dataSocket = data.accept();
                        reply(out, "150 Gonder");
                        storeReceived.countDown();
                        if (readsData) {
                            byte[] buffer = new byte[8192];
                            while (dataSocket.getInputStream().read(buffer) != -1) {
                                // Veri yok sayılır.
                            }
                            dataSocket.close();
                            reply(out, "552 Flash dolu");
                        } else {
                            reply(out, "426 Aktarim kesildi");
                        }
                    } else {
                        reply(out, "200 Tamam");
                    }
                }
            } catch (IOException ignored) {
                // Test bitti.
            }
        }

        private static void reply(OutputStream out, String text) throws IOException {
            out.write((text + "\r\n").getBytes(StandardCharsets.US_ASCII));
            out.flush();
        }

        @Override
        public void close() throws IOException {
            control.close();
            data.close();
        }
    }
}
