package com.oak.dms.common.exception;

import org.springframework.http.HttpStatus;

/** The result of an administrator change could not be confirmed (for example the database connection was lost while committing). */
public class AdminChangeOutcomeUnknownException extends ApiException {
    public AdminChangeOutcomeUnknownException() {
        super(HttpStatus.INTERNAL_SERVER_ERROR, "We could not confirm whether this change was made. "
                + "Check the organisation's administrators before trying again.");
    }
}
