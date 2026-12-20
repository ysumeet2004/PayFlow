package com.payflow.shared.api;

import com.payflow.shared.error.ApiException;

public final class Versions {

    private Versions() {
    }

    public static long require(Long version) {
        if (version == null || version < 0) {
            throw ApiException.validation("version", "is required for updates; reload the record and try again");
        }
        return version;
    }
}
