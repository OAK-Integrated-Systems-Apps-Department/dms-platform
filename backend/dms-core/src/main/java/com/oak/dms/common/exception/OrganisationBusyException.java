package com.oak.dms.common.exception;

import org.springframework.http.HttpStatus;

/** Another change to the same organisation's administrators is in progress and did not finish within the allowed wait. */
public class OrganisationBusyException extends ApiException {
    public OrganisationBusyException() {
        super(HttpStatus.CONFLICT, "Another change to this organisation's administrators is in progress. "
                + "Nothing was changed - wait a moment and try again.");
    }
}
