package com.ftpuploader;

/** FTP bağlantı ayarları. */
public final class FtpSettings {

    final String host;
    final int port;
    final String user;
    final String password;
    final String remoteDirectory;
    final boolean passive;

    public FtpSettings(String host, int port, String user, String password, String remoteDirectory, boolean passive) {
        this.host = host;
        this.port = port;
        this.user = user;
        this.password = password;
        this.remoteDirectory = remoteDirectory;
        this.passive = passive;
    }
}
