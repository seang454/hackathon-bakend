package rupp.co.weather.features.admin.dto;

import java.util.List;

/** One page of a list, and how many rows there are in all. */
public record PageDto<T>(long total, int page, int size, List<T> items) {
}
