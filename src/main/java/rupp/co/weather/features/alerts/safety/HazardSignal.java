package rupp.co.weather.features.alerts.safety;

/**
 * Result of evaluating one condition. CLEAR is only ever produced from valid evidence below the threshold;
 * anything missing or invalid is UNKNOWN, which must not be shown as an all-clear.
 */
public record HazardSignal(String metric, State state, AlertEvidence evidence, Double threshold,
                           AlertSuppressionReason reason) {

    public enum State { TRIGGERED, CLEAR, UNKNOWN }

    public static HazardSignal triggered(AlertEvidence evidence, Double threshold) {
        return new HazardSignal(evidence.metric(), State.TRIGGERED, evidence, threshold, null);
    }

    public static HazardSignal clear(AlertEvidence evidence) {
        return new HazardSignal(evidence.metric(), State.CLEAR, evidence, null, null);
    }

    public static HazardSignal unknown(String metric, AlertSuppressionReason reason) {
        return new HazardSignal(metric, State.UNKNOWN, null, null, reason);
    }
}
