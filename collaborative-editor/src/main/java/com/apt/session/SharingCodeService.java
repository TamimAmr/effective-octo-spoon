package com.apt.session;

import com.apt.database.DocumentStore;
import org.springframework.stereotype.Service;

import java.sql.SQLException;
import java.util.UUID;

@Service
public class SharingCodeService {

    private final DocumentStore store;

    public SharingCodeService(DocumentStore store) {
        this.store = store;
    }

    public SharingCodes generateCodes() {
        return new SharingCodes(UUID.randomUUID().toString(), UUID.randomUUID().toString());
    }

    public DocumentStore.Access resolve(String code) throws SQLException {
        return code == null || code.isBlank() ? null : store.resolve(code.trim());
    }

    public SharingCodes getCodes(String documentId) throws SQLException {
        return store.codes(documentId);
    }
}
