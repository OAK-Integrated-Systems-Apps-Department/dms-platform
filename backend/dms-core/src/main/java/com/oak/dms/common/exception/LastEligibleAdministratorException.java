package com.oak.dms.common.exception;

/** Removing this administrator would leave the organisation without anyone who can sign in and administer it. */
public class LastEligibleAdministratorException extends InvalidUserStateException {
    public LastEligibleAdministratorException() {
        super("This is the organisation's only administrator who can sign in and administer it (active, activated, "
                + "not locked). Add another administrator - and have them accept the invitation - before removing this one.");
    }
}
