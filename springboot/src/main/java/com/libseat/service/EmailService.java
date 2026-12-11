package com.libseat.service;

import com.libseat.common.Messages;

import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class EmailService {

    private final JavaMailSender mailSender;

    @Value("${app.email.from}")
    private String from;

    @Value("${app.frontend-url}")
    private String baseUrl;

    @Value("${app.email.token-expiry-hours:24}")
    private int tokenExpiryHours;

    public void sendActivation(String toEmail, String realName, String token) {
        String link = baseUrl + "/activate?token=" + token;
        send(toEmail, Messages.text("emailService.message"),
             Messages.text("mail.activation.body", realName, Integer.toString(tokenExpiryHours), link));
    }

    public void sendPasswordReset(String toEmail, String realName, String token) {
        String link = baseUrl + "/reset-password?token=" + token;
        send(toEmail, Messages.text("emailService.message5"),
             Messages.text("mail.reset.body", realName, Integer.toString(tokenExpiryHours), link));
    }

    public void sendEmailChange(String toEmail, String realName, String token) {
        String link = baseUrl + "/email/confirm?token=" + token;
        send(toEmail, Messages.text("emailService.message7"),
             Messages.text("mail.confirm.body", realName, Integer.toString(tokenExpiryHours), link));
    }

    private void send(String to, String subject, String body) {
        SimpleMailMessage msg = new SimpleMailMessage();
        msg.setFrom(from);
        msg.setTo(to);
        msg.setSubject(subject);
        msg.setText(body);
        mailSender.send(msg);
    }
}
