package org.operaton.examples.liabilityclaimsopenshift.worker;

/** Sends a plain-text mail. */
public interface MailSender {

    void send(String to, String subject, String body);
}
