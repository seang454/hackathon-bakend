package rupp.co.weather.features.location.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.OffsetDateTime;

@Entity
@Table(name = "location_sync_reports")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class LocationSyncReport {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "synced_at", nullable = false)
    private OffsetDateTime syncedAt;

    @Column(nullable = false, length = 30)
    private String status;

    @Column(name = "provinces_saved", nullable = false)
    private int provincesSaved;

    @Column(name = "districts_saved", nullable = false)
    private int districtsSaved;

    @Column(name = "communes_saved", nullable = false)
    private int communesSaved;

    @Column(name = "villages_saved", nullable = false)
    private int villagesSaved;

    @Column(name = "duplicates_skipped", nullable = false)
    private int duplicatesSkipped;

    @Column(name = "out_of_bounds_rejected", nullable = false)
    private int outOfBoundsRejected;

    @Column(name = "orphan_commune_villages", nullable = false)
    private int orphanCommuneVillages;

    @Column(name = "centroids_computed", nullable = false)
    private int centroidsComputed;

    @Column(name = "duration_ms", nullable = false)
    private long durationMs;

    @Column(name = "error_message")
    private String errorMessage;
}
