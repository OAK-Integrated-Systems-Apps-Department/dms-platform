package com.oak.dms.gateway;

/** The gateway's configuration is missing something or unsafe. Thrown at start-up, never later. */
public class ConfigException extends RuntimeException {
    public ConfigException(String message) {
        super(message);
    }
}
