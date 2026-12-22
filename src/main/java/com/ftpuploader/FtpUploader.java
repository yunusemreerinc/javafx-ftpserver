package com.ftpuploader;

import org.apache.commons.net.ProtocolCommandEvent;
import org.apache.commons.net.ProtocolCommandListener;
import org.apache.commons.net.ftp.FTP;
import org.apache.commons.net.ftp.FTPClient;
import org.apache.commons.net.ftp.FTPReply;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CancellationException;

/**
 * Tek bir FTP işlemini (bağlantı testi veya yükleme) yürütür. Her işlem için yeni bir nesne
 * oluşturulur. {@link #cancel()} dışındaki metotlar engelleyicidir, arayüz iş parçacığından çağrılmamalıdır.
 */
public final class FtpUploader {

    private static final int CONNECT_TIMEOUT_MS = 10_000;
    /** Cihaz, dosyayı flash belleğe yazarken geç yanıt verebilir; bu yüzden uzun tutulur. */
    private static final int REPLY_TIMEOUT_MS = 60_000;
    private static final int CLEANUP_TIMEOUT_MS = 5_000;
    /** Küçük gönderim tamponu, ilerlemenin cihaza gerçekten ulaşan veriyi yansıtmasını sağlar. */
    private static final int SEND_BUFFER_SIZE = 32 * 1024;

    /** Olaylar, işlemi yürüten iş parçacığında bildirilir. */
    public interface Listener {
        void log(String message);

        void fileStarted(Path file);

        void progress(Path file, long sent, long total);

        /** Tüm veri gönderildi, cihazın onayı bekleniyor. */
        void waitingForDevice(Path file);

        void fileFinished(Path file);
    }

    private final FtpSettings settings;
    private final Listener listener;
    private volatile boolean cancelled;
    private volatile OutputStream dataStream;

    public FtpUploader(FtpSettings settings, Listener listener) {
        this.settings = settings;
        this.listener = listener;
    }

    /** Bağlanır, oturum açar ve hedef klasöre girebildiğini doğrular. */
    public void testConnection() throws IOException {
        withConnection(client -> { });
    }

    /** Dosyaları sırayla yükler; ilk hatada durur. */
    public void upload(List<Path> files) throws IOException {
        withConnection(client -> {
            for (Path file : files) {
                checkCancelled();
                listener.fileStarted(file);
                send(client, file);
                listener.fileFinished(file);
            }
        });
    }

    /** İşlemi durdurur. Yarım kalan dosya cihazdan silinmeye çalışılır. Her iş parçacığından çağrılabilir. */
    public void cancel() {
        cancelled = true;
        // Cihaz veri almayı bıraktıysa write() sonsuza dek bekler; akışı kapatmak onu uyandırır.
        closeQuietly(dataStream);
    }

    private interface Action {
        void run(FTPClient client) throws IOException;
    }

    private void withConnection(Action action) throws IOException {
        FTPClient client = new FTPClient();
        client.setControlEncoding("UTF-8");
        client.setConnectTimeout(CONNECT_TIMEOUT_MS);
        client.setDefaultTimeout(CONNECT_TIMEOUT_MS);
        client.setDataTimeout(REPLY_TIMEOUT_MS);
        client.setSendDataSocketBufferSize(SEND_BUFFER_SIZE);
        client.addProtocolCommandListener(new CommandLogger());
        try {
            login(client);
            action.run(client);
            quit(client);
        } finally {
            if (client.isConnected()) {
                try {
                    client.disconnect();
                } catch (IOException ignored) {
                    // Bağlantı zaten kopmuş.
                }
            }
        }
    }

    private void login(FTPClient client) throws IOException {
        checkCancelled();
        String address = settings.host + ":" + settings.port;
        listener.log("Bağlanılıyor: " + address);
        try {
            client.connect(settings.host, settings.port);
        } catch (UnknownHostException e) {
            throw new IOException("Adres bulunamadı: " + settings.host, e);
        } catch (SocketTimeoutException e) {
            throw new IOException("Cihaz yanıt vermiyor (" + address + "). IP adresini ve ağ kablosunu kontrol edin.", e);
        } catch (NoRouteToHostException e) {
            throw new IOException("Cihaza ulaşılamıyor (" + address + "). Ağ ayarlarını kontrol edin.", e);
        } catch (ConnectException e) {
            throw new IOException("Bağlantı kurulamadı (" + address + "). Cihazda FTP sunucusu çalışıyor mu?", e);
        }
        if (!FTPReply.isPositiveCompletion(client.getReplyCode())) {
            throw new IOException("Cihaz bağlantıyı reddetti: " + reply(client));
        }
        client.setSoTimeout(REPLY_TIMEOUT_MS);

        checkCancelled();
        if (!client.login(settings.user, settings.password)) {
            throw new IOException("Oturum açılamadı, kullanıcı adı veya parola hatalı: " + reply(client));
        }
        if (!client.setFileType(FTP.BINARY_FILE_TYPE)) {
            throw new IOException("Cihaz binary aktarım modunu desteklemiyor: " + reply(client));
        }
        if (settings.passive) {
            client.enterLocalPassiveMode();
        } else {
            client.enterLocalActiveMode();
        }
        if (!settings.remoteDirectory.isEmpty() && !client.changeWorkingDirectory(settings.remoteDirectory)) {
            throw new IOException("Hedef klasöre girilemedi (" + settings.remoteDirectory + "): " + reply(client));
        }
    }

    private void send(FTPClient client, Path file) throws IOException {
        String name = file.getFileName().toString();
        long total = Files.size(file);

        try (InputStream in = Files.newInputStream(file)) {
            OutputStream out = openDataStream(client, name);
            dataStream = out;
            long sent = 0;
            try {
                byte[] buffer = new byte[8 * 1024];
                int read;
                while ((read = in.read(buffer)) != -1) {
                    checkCancelled();
                    out.write(buffer, 0, read);
                    sent += read;
                    listener.progress(file, sent, total);
                }
                checkCancelled();
                if (sent != total) {
                    throw new IOException("Dosya yükleme sırasında değişti: " + name);
                }
                out.close();
            } catch (IOException | CancellationException e) {
                dataStream = null;
                closeQuietly(out);
                String reason = discardPartialFile(client, name);
                checkCancelled();
                throw new IOException(name + " gönderilemedi: " + (reason != null ? reason : e.getMessage()), e);
            }
            dataStream = null;

            listener.waitingForDevice(file);
            boolean accepted;
            try {
                accepted = client.completePendingCommand();
            } catch (SocketTimeoutException e) {
                throw new IOException(name + " gönderildi ancak cihaz aktarımı onaylamadı (zaman aşımı).", e);
            }
            if (!accepted) {
                String reason = reply(client);
                deleteRemote(client, name);
                throw new IOException("Cihaz " + name + " dosyasını kaydedemedi: " + reason);
            }
            verifySize(client, name, total);
        }
    }

    private OutputStream openDataStream(FTPClient client, String name) throws IOException {
        OutputStream out;
        try {
            out = client.storeFileStream(name);
        } catch (ConnectException | SocketTimeoutException e) {
            throw new IOException("Veri bağlantısı kurulamadı. \"Pasif mod\" seçeneğini değiştirip yeniden deneyin.", e);
        }
        if (out == null) {
            throw new IOException("Cihaz " + name + " dosyasını kabul etmedi: " + reply(client));
        }
        return out;
    }

    /**
     * Veri bağlantısı erken kapanınca sunucu dosyayı tamamlanmış sayar; bozuk firmware kalmaması için silinir.
     *
     * @return sunucunun bildirdiği hata, bildirmediyse {@code null}
     */
    private String discardPartialFile(FTPClient client, String name) {
        try {
            client.setSoTimeout(CLEANUP_TIMEOUT_MS);
            String reason = client.completePendingCommand() ? null : reply(client);
            deleteRemote(client, name);
            return reason;
        } catch (IOException e) {
            listener.log("UYARI: Yarım kalan " + name + " cihazdan silinemedi: " + e.getMessage());
            return null;
        }
    }

    private void deleteRemote(FTPClient client, String name) throws IOException {
        if (client.deleteFile(name)) {
            listener.log("Yarım kalan " + name + " cihazdan silindi.");
        } else {
            listener.log("UYARI: Yarım kalan " + name + " cihazdan silinemedi: " + reply(client));
        }
    }

    private void verifySize(FTPClient client, String name, long expected) throws IOException {
        String answer = client.getSize(name);
        long actual;
        try {
            actual = answer == null ? -1 : Long.parseLong(answer.trim());
        } catch (NumberFormatException e) {
            actual = -1;
        }
        if (actual < 0) {
            listener.log("Cihaz dosya boyutunu bildirmedi; " + name + " için boyut doğrulaması yapılamadı.");
        } else if (actual != expected) {
            throw new IOException("Boyut uyuşmuyor: " + name + " " + expected + " bayt olmalı, cihazda " + actual + " bayt.");
        } else {
            listener.log("Boyut doğrulandı: " + name + ", " + actual + " bayt.");
        }
    }

    private static void quit(FTPClient client) {
        try {
            client.setSoTimeout(CLEANUP_TIMEOUT_MS);
            client.logout();
        } catch (IOException ignored) {
            // İş bitti; bazı cihazlar QUIT yanıtı vermeden bağlantıyı kapatır.
        }
    }

    private void checkCancelled() {
        if (cancelled) {
            throw new CancellationException("İşlem iptal edildi.");
        }
    }

    private static String reply(FTPClient client) {
        String text = client.getReplyString();
        return text == null ? "yanıt yok" : text.trim();
    }

    private static void closeQuietly(OutputStream stream) {
        if (stream != null) {
            try {
                stream.close();
            } catch (IOException ignored) {
                // Akış zaten kapanmış.
            }
        }
    }

    private final class CommandLogger implements ProtocolCommandListener {
        @Override
        public void protocolCommandSent(ProtocolCommandEvent event) {
            boolean password = "PASS".equals(event.getCommand());
            listener.log("> " + (password ? "PASS ****" : event.getMessage().trim()));
        }

        @Override
        public void protocolReplyReceived(ProtocolCommandEvent event) {
            listener.log("< " + event.getMessage().trim());
        }
    }
}
