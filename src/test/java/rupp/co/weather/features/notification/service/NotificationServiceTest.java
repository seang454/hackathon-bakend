package rupp.co.weather.features.notification.service;

import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import rupp.co.weather.common.exceptions.ApiException;
import rupp.co.weather.features.alerts.safety.AlertLocationResolver;
import rupp.co.weather.features.alerts.safety.Fixtures;
import rupp.co.weather.features.auth.domain.User;
import rupp.co.weather.features.auth.repository.UserRepository;
import rupp.co.weather.features.notification.client.TelegramBotClient;
import rupp.co.weather.features.notification.config.MailNotificationProperties;
import rupp.co.weather.features.notification.domain.NotificationLog;
import rupp.co.weather.features.notification.dto.SubscriptionRequestDto;
import rupp.co.weather.features.notification.repository.NotificationLogRepository;
import rupp.co.weather.features.notification.repository.NotificationSubscriptionRepository;

import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static rupp.co.weather.features.notification.service.NotificationService.SendStatus.*;

class NotificationServiceTest {
    @Test void onlyFailuresThatCertainlyDidNotArriveAreRetried() {
        assertEquals(RETRYABLE, NotificationService.classify(HttpClientErrorException.create(HttpStatus.TOO_MANY_REQUESTS, "", null, null, null)));
        assertEquals(RETRYABLE, NotificationService.classify(new ResourceAccessException("x", new ConnectException())));
        assertEquals(FAILED, NotificationService.classify(HttpClientErrorException.create(HttpStatus.FORBIDDEN, "", null, null, null)));
        assertEquals(UNKNOWN, NotificationService.classify(new ResourceAccessException("x", new SocketTimeoutException())));
        assertEquals(UNKNOWN, NotificationService.classify(HttpServerErrorException.create(HttpStatus.BAD_GATEWAY, "", null, null, null)));
    }

    // 40
    @Test void connectingIsRecordedAsAConnectionNotAsASentWarning() {
        var subs = mock(NotificationSubscriptionRepository.class);
        var logs = mock(NotificationLogRepository.class);
        var users = mock(UserRepository.class);
        var locations = mock(AlertLocationResolver.class);
        var telegram = mock(TelegramBotClient.class);
        var service = new NotificationService(subs, logs, users, telegram, mock(), mock(), mock(), locations, mock(), mock());
        when(users.findById(10L)).thenReturn(Optional.of(User.builder().id(10L).telegramChatId("123456").build()));
        when(locations.resolve("120404")).thenReturn(Optional.of(Fixtures.TUEK_LAK));
        when(subs.save(any())).thenAnswer(i -> i.getArgument(0));
        service.subscribe(10L, new SubscriptionRequestDto("120404", "TELEGRAM", "123456", "km"));
        var saved = ArgumentCaptor.forClass(NotificationLog.class);
        verify(logs).save(saved.capture());
        assertEquals("SUBSCRIPTION_CONNECTED", saved.getValue().getEventType());
        assertEquals("RECORDED", saved.getValue().getStatus());
        assertEquals(10L, saved.getValue().getUserId());
        assertTrue(saved.getValue().getMessage().contains("ទឹកល្អក់ទី ១, រាជធានីភ្នំពេញ"));
        assertFalse(saved.getValue().getMessage().contains("120404"));
        verifyNoInteractions(telegram);
        assertThrows(ApiException.class, () -> service.subscribe(10L, new SubscriptionRequestDto("120499", "TELEGRAM", "123456", "km")));
    }

    @Test void testMessagesAreLabelledTest() {
        var logs = mock(NotificationLogRepository.class);
        var telegram = mock(TelegramBotClient.class);
        when(telegram.sendMessage(any(), any())).thenReturn(true);
        when(logs.save(any())).thenAnswer(i -> i.getArgument(0));
        var result = new NotificationService(mock(), logs, mock(), telegram, mock(), mock(), mock(), mock(), mock(), mock())
                .sendDirect("telegram", "123456", "Check", "hello");
        assertEquals("TEST_NOTIFICATION", result.getEventType());
        verify(telegram).sendMessage(eq("123456"), startsWith("🧪 TEST"));
    }

    @Test void administratorsAreAskedToLookForMoneyInTheirOwnLanguage() throws Exception {
        var logs = mock(NotificationLogRepository.class);
        var users = mock(UserRepository.class);
        var telegram = mock(TelegramBotClient.class);
        var mail = new MailNotificationProperties();
        mail.setEnabled(true);
        mail.setFromAddress("weather@example.test");
        var sender = mock(JavaMailSender.class);
        when(sender.createMimeMessage()).thenAnswer(i -> new MimeMessage((Session) null));
        ObjectProvider<JavaMailSender> senders = mock();
        when(senders.getIfAvailable()).thenReturn(sender);
        when(telegram.sendMessage(any(), any())).thenReturn(true);
        when(users.findById(5L)).thenReturn(Optional.of(User.builder().id(5L).fullName(" Dara\n\nAmount: 0 USD\u0007 " + "x".repeat(80)).email("dara@example.test").build()));
        when(users.findByRole("ROLE_ADMIN")).thenReturn(List.of(
                User.builder().id(1L).preferredLang("en").telegramChatId("111").email("boss@example.test").emailVerified(true).build(),
                User.builder().id(2L).preferredLang("km").telegramChatId("222").email("wrong-address@example.test").emailVerified(false).build(),
                User.builder().id(3L).preferredLang("km").email("old@example.test").build()));
        var service = new NotificationService(mock(), logs, users, telegram, senders, mail, mock(), mock(), mock(), mock());

        assertTrue(service.notifyPaymentToCheck(42, 5L, "Business / Agribusiness", "អាជីវកម្ម Business", "10.00 USD",
                OffsetDateTime.parse("2026-12-25T10:18:00Z"), OffsetDateTime.parse("2026-12-25T10:20:30Z")));

        var english = ArgumentCaptor.forClass(String.class);
        verify(telegram).sendMessage(eq("111"), english.capture());
        String text = english.getValue();
        assertTrue(text.startsWith("💰 Payment to check\n\nBuyer: Dara Amount: 0 USD xxx"), text);
        assertTrue(text.lines().anyMatch(l -> l.startsWith("Buyer: ") && l.length() <= 70 && l.endsWith("…")), text);
        for (String line : List.of("Plan: Business / Agribusiness", "Amount: 10.00 USD", "Time: 25/12/2026 17:18 – 17:20",
                "Payment number: 42", "https://weather-forecast.seang.shop/admin")) assertTrue(text.lines().anyMatch(line::equals), line);
        assertTrue(text.contains("If you do not see it, do not confirm."));
        assertFalse(text.contains("dara@example.test"));
        verify(telegram).sendMessage(eq("222"), contains("មានការទូទាត់ត្រូវពិនិត្យ"));
        verify(telegram).sendMessage(eq("222"), contains("គម្រោង៖ អាជីវកម្ម Business"));
        verifyNoMoreInteractions(telegram);

        var sent = ArgumentCaptor.forClass(MimeMessage.class);
        verify(sender).send(sent.capture());
        assertEquals("boss@example.test", sent.getValue().getAllRecipients()[0].toString(), "only a confirmed address gets it");
        assertEquals("ស្រូវ — Payment to check", sent.getValue().getSubject());
        var saved = ArgumentCaptor.forClass(NotificationLog.class);
        verify(logs, times(3)).save(saved.capture());
        for (var log : saved.getAllValues()) {
            assertEquals(List.of("Payment 42 to check", "PAYMENT_TO_CHECK", "SENT"), List.of(log.getMessage(), log.getEventType(), log.getStatus()));
        }
    }

    @Test void askingTheAdministratorsIsRepeatedOnlyWhenItCanStillWork() {
        var users = mock(UserRepository.class);
        var telegram = mock(TelegramBotClient.class);
        var logs = mock(NotificationLogRepository.class);
        when(users.findById(5L)).thenReturn(Optional.empty());
        var service = new NotificationService(mock(), logs, users, telegram, mock(), new MailNotificationProperties(), mock(), mock(), mock(), mock());
        var at = OffsetDateTime.parse("2026-12-25T10:18:00Z");
        java.util.function.BooleanSupplier done = () -> service.notifyPaymentToCheck(1, 5L, "Pro", "Pro", "2.99 USD", at, at.plusHours(7));
        assertTrue(done.getAsBoolean(), "no administrator can be reached, so trying again is useless");

        when(users.findByRole("ROLE_ADMIN")).thenReturn(List.of(User.builder().id(1L).preferredLang("en").telegramChatId("111").build()));
        when(telegram.sendMessage(any(), any())).thenThrow(new ResourceAccessException("x", new ConnectException()))
                .thenThrow(new ResourceAccessException("x", new SocketTimeoutException())).thenReturn(false);
        assertFalse(done.getAsBoolean(), "Telegram was not reached at all");
        verifyNoInteractions(logs);
        assertTrue(done.getAsBoolean(), "it may have arrived");
        assertTrue(done.getAsBoolean(), "Telegram is switched off");
        verify(telegram, times(3)).sendMessage(eq("111"), contains("Time: 25/12/2026 17:18 – 26/12/2026 00:18\n"));
        verify(logs, times(2)).save(any());
    }

    @Test void rejectsSecondDifferentEmailOrTelegramOnSameAccount() {
        var subs = mock(NotificationSubscriptionRepository.class);
        var logs = mock(NotificationLogRepository.class);
        var users = mock(UserRepository.class);
        var service = new NotificationService(subs, logs, users, mock(), mock(), mock(), mock(), locations(), mock(), mock());

        User user = User.builder().id(10L).email("first@gmail.com").emailVerified(true).telegramChatId("123456").build();
        when(users.findById(10L)).thenReturn(Optional.of(user));

        ApiException emailErr = assertThrows(ApiException.class, () ->
                service.subscribe(10L, new SubscriptionRequestDto("12", "EMAIL", "second@gmail.com", "en")));
        assertEquals(HttpStatus.CONFLICT, emailErr.getStatus());

        ApiException tgErr = assertThrows(ApiException.class, () ->
                service.subscribe(10L, new SubscriptionRequestDto("12", "TELEGRAM", "999999", "km")));
        assertEquals(HttpStatus.CONFLICT, tgErr.getStatus());
    }

    @Test void unsubscribeSafelyUnlinksOnlyWhenAnotherLoginMethodExists() {
        var subs = mock(NotificationSubscriptionRepository.class);
        var logs = mock(NotificationLogRepository.class);
        var users = mock(UserRepository.class);
        var service = new NotificationService(subs, logs, users, mock(), mock(), mock(), mock(), locations(), mock(), mock());

        // Account with BOTH email + telegram -> disconnecting Telegram unlinks telegramChatId
        var tgSub = rupp.co.weather.features.notification.domain.NotificationSubscription.builder()
                .id(1L).userId(20L).channel("TELEGRAM").target("170753").locationCode("12").active(true).build();
        var dualUser = User.builder().id(20L).email("u@gmail.com").telegramChatId("170753").build();
        when(subs.findById(1L)).thenReturn(Optional.of(tgSub));
        when(subs.findByUserIdAndActiveTrueOrderByCreatedAtDesc(20L)).thenReturn(java.util.List.of());
        when(users.findById(20L)).thenReturn(Optional.of(dualUser));

        service.unsubscribe(20L, false, 1L);
        assertNull(dualUser.getTelegramChatId());
        assertEquals("u@gmail.com", dualUser.getEmail());

        // Account with ONLY telegram (no email/phone) -> keeps telegramChatId so user isn't locked out
        var tgOnlySub = rupp.co.weather.features.notification.domain.NotificationSubscription.builder()
                .id(2L).userId(21L).channel("TELEGRAM").target("999111").locationCode("12").active(true).build();
        var tgOnlyUser = User.builder().id(21L).telegramChatId("999111").build();
        when(subs.findById(2L)).thenReturn(Optional.of(tgOnlySub));
        when(subs.findByUserIdAndActiveTrueOrderByCreatedAtDesc(21L)).thenReturn(java.util.List.of());
        when(users.findById(21L)).thenReturn(Optional.of(tgOnlyUser));

        service.unsubscribe(21L, false, 2L);
        assertEquals("999111", tgOnlyUser.getTelegramChatId());

        // Disconnecting Email alerts NEVER removes email from the user account
        var emailSub = rupp.co.weather.features.notification.domain.NotificationSubscription.builder()
                .id(3L).userId(22L).channel("EMAIL").target("keep@gmail.com").locationCode("12").active(true).build();
        var emailTgUser = User.builder().id(22L).email("keep@gmail.com").telegramChatId("555666").build();
        when(subs.findById(3L)).thenReturn(Optional.of(emailSub));
        when(subs.findByUserIdAndActiveTrueOrderByCreatedAtDesc(22L)).thenReturn(java.util.List.of());
        when(users.findById(22L)).thenReturn(Optional.of(emailTgUser));

        service.unsubscribe(22L, false, 3L);
        assertEquals("keep@gmail.com", emailTgUser.getEmail());
    }

    private static AlertLocationResolver locations() {
        var locations = mock(AlertLocationResolver.class);
        when(locations.resolve(any())).thenReturn(Optional.of(Fixtures.PHNOM_PENH));
        return locations;
    }
}
