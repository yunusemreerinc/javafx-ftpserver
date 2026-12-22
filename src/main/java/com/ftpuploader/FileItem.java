package com.ftpuploader;

import javafx.beans.property.ReadOnlyStringProperty;
import javafx.beans.property.ReadOnlyStringWrapper;

/** Listedeki bir dosya: özellikleri ve yükleme durumu. */
final class FileItem {

    static final String READY = "Hazır";

    private final BinaryInfo info;
    private final ReadOnlyStringWrapper status = new ReadOnlyStringWrapper(READY);

    FileItem(BinaryInfo info) {
        this.info = info;
    }

    BinaryInfo getInfo() {
        return info;
    }

    ReadOnlyStringProperty statusProperty() {
        return status.getReadOnlyProperty();
    }

    void setStatus(String value) {
        status.set(value);
    }
}
