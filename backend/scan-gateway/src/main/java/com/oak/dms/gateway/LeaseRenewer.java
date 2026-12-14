package com.oak.dms.gateway;

/** Lets an adapter prove progress to the DMS. Never throws: a lost lease flips the {@link CancelSignal} instead. */
@FunctionalInterface
public interface LeaseRenewer {
    void renew();

    LeaseRenewer NONE = () -> {
    };
}
