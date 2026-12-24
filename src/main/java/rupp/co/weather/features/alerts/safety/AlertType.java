package rupp.co.weather.features.alerts.safety;

/** Who an alert is for. Only PUBLIC_HAZARD can ever be considered for an emergency exception. */
public enum AlertType {
    PUBLIC_HAZARD, PERSONAL_REMINDER, PERSONAL_ADVISORY, BRIEFING
}
