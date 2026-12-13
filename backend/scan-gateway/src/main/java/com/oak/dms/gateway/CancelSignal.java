package com.oak.dms.gateway;

/** Tells an adapter to stop: the user cancelled, or the lease was lost. */
@FunctionalInterface
public interface CancelSignal {
    boolean isCancelled();

    CancelSignal NEVER = () -> false;
}
