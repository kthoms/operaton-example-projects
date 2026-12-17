package org.operaton.examples.liabilityclaimsopenshift.worker;

import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.Session;
import jakarta.mail.Transport;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;

import java.util.Properties;

/** Jakarta Mail over plain SMTP (no authentication, no TLS: Mailpit in the demo). */
public class SmtpMailSender implements MailSender {

    private final Session session;
    private final String from;

    public SmtpMailSender(String host, int port, String from) {
        Properties properties = new Properties();
        properties.put("mail.smtp.host", host);
        properties.put("mail.smtp.port", Integer.toString(port));
        properties.put("mail.smtp.connectiontimeout", "10000");
        properties.put("mail.smtp.timeout", "10000");
        properties.put("mail.smtp.writetimeout", "10000");
        this.session = Session.getInstance(properties);
        this.from = from;
    }

    @Override
    public void send(String to, String subject, String body) {
        try {
            MimeMessage message = new MimeMessage(session);
            message.setFrom(new InternetAddress(from, "Capitol Versicherung AG", "UTF-8"));
            message.setRecipient(Message.RecipientType.TO, new InternetAddress(to));
            message.setSubject(subject.replaceAll("[\\r\\n]+", " ").strip(), "UTF-8"); // no header injection
            message.setText(body, "UTF-8");
            Transport.send(message);
        } catch (MessagingException | java.io.UnsupportedEncodingException e) {
            throw new IllegalStateException("Sending the mail to " + to + " failed: " + e.getMessage(), e);
        }
    }
}
