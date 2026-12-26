package com.heuzey.genesis.net;

import java.io.IOException;

/** What went wrong with a service, or with what it needs, such as a key. The message can be shown to the user. */
public class ServiceException extends IOException {

    private final boolean permanent;

    /** @param permanent true when trying again cannot help, such as with a wrong key */
    public ServiceException(String message, boolean permanent) {
        super(message);
        this.permanent = permanent;
    }

    /** True when trying again after this cannot help. */
    public static boolean isPermanent(Exception e) {
        return e instanceof ServiceException s && s.permanent;
    }
}
