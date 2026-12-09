package com.vms.service;

import java.util.List;

public interface WhatsAppProvider {
    enum Name { TWILIO, META }

    Name name();
    boolean configured();
    void validate() throws Exception;
    String send(String recipient, String officeTemplate, List<String> variables, long jobId) throws Exception;

    class Rejected extends Exception {
        private final int status;

        Rejected(int status) {
            this.status = status;
        }

        boolean retryable() {
            return status == 429;
        }

        boolean ambiguous() {
            return status >= 500;
        }
    }
}
