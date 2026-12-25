package rupp.co.weather.features.notification.domain;

/** What a notification log row records. Only WEATHER_ALERT_SENT means a warning reached a provider. */
public enum NotificationEvent {
    SUBSCRIPTION_CONNECTED, SUBSCRIPTION_DISCONNECTED, PLAN_ACTIVATED,
    WEATHER_ALERT_SENT, WEATHER_ALERT_FAILED, WEATHER_ALERT_SUPPRESSED, TEST_NOTIFICATION,
    PAYMENT_TO_CHECK
}
