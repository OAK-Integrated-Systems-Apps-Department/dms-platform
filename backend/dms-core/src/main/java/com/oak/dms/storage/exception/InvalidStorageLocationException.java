package com.oak.dms.storage.exception;

import com.oak.dms.common.exception.ApiException;
import org.springframework.http.HttpStatus;

/** A storage location's configuration was refused (unsafe or unusable). 422, with a stable code. */
public class InvalidStorageLocationException extends ApiException {
    public InvalidStorageLocationException(String code, String message) {
        super(HttpStatus.UNPROCESSABLE_ENTITY, code, message);
    }
}
