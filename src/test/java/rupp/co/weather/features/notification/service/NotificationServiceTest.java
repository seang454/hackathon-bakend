package rupp.co.weather.features.notification.service;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import rupp.co.weather.common.exceptions.ApiException;
import rupp.co.weather.features.alerts.safety.AlertLocationResolver;
import rupp.co.weather.features.alerts.safety.Fixtures;
import rupp.co.weather.features.auth.domain.User;
import rupp.co.weather.features.auth.repository.UserRepository;
import rupp.co.weather.features.notification.client.TelegramBotClient;
import rupp.co.weather.features.notification.domain.NotificationLog;
import rupp.co.weather.features.notification.dto.SubscriptionRequestDto;
import rupp.co.weather.features.notification.repository.NotificationLogRepository;
import rupp.co.weather.features.notification.repository.NotificationSubscriptionRepository;

import java.net.ConnectException;
import java.net.SocketTimeoutException;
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
