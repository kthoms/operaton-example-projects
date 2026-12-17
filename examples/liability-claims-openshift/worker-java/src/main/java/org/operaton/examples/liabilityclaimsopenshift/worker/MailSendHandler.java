package org.operaton.examples.liabilityclaimsopenshift.worker;

import org.operaton.bpm.client.task.ExternalTask;
import org.operaton.bpm.client.task.ExternalTaskHandler;
import org.operaton.bpm.client.task.ExternalTaskService;

import java.util.Map;

/**
 * Topic {@code mail-send}: renders the template named by the task-local variable {@code mailTemplate} with the
 * claim's variables and sends it to {@code policyholderEmail}. A missing variable fails the task (and, after the
 * retries, ends in an incident) instead of sending an incomplete mail.
 *
 * <p>Delivery is at-least-once, a conscious choice: if the mail is sent but the completion is lost (or the lock
 * expires), the retry sends it again; a duplicate mail is preferred over a lost one.
 */
public class MailSendHandler implements ExternalTaskHandler {

    public static final String TOPIC = "mail-send";

    private final SmtpMailSender mailSender;

    public MailSendHandler(SmtpMailSender mailSender) {
        this.mailSender = mailSender;
    }

    @Override
    public void execute(ExternalTask task, ExternalTaskService service) {
        send(task.getVariable("mailTemplate"), task.getAllVariables());
        service.complete(task);
    }

    /** Renders and sends; throws when the template is unknown or a variable it needs is missing. */
    public void send(String template, Map<String, Object> variables) {
        if (template == null || template.isBlank()) {
            throw new IllegalStateException("Variable 'mailTemplate' is not set");
        }
        Object recipient = variables.get("policyholderEmail");
        if (recipient == null || recipient.toString().isBlank()) {
            throw new MailTemplates.MissingVariableException(template, "policyholderEmail");
        }
        MailTemplates.Mail mail = MailTemplates.render(template, variables);
        mailSender.send(recipient.toString().strip(), mail.subject(), mail.body());
    }
}
